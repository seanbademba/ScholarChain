package io.scholarchain.spark

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scala.collection.immutable.SortedMap
import scala.collection.mutable

import org.apache.spark.rdd.RDD
import org.apache.spark.sql.{Row, SparkSession}
import org.apache.spark.storage.StorageLevel

import io.scholarchain.core.*

/** Parameters of one analytics run. `windows` empty means one window over all years of the input.
  *
  * @param repWorks
  *   representative work IDs kept per edge (smallest in [[PairOrder]])
  * @param maxPathPairs
  *   sampled researcher pairs for which path evidence is materialized per window
  */
final case class Params(
    windows: List[GraphWindow],
    policyVersion: String,
    communityMaxIterations: Int,
    maxHops: Int = 6,
    maxPathPairs: Int = 5,
    partitions: Int = 8,
    repWorks: Int = 5,
    maxTeamWorks: Int = 10
)

final case class InputRuns(hadoopRoot: Path, hadoopToken: String, erRoot: Path, erToken: String)

/** What a run reports: counters, per-window summaries, failed invariants and written paths. */
final case class RunResult(
    runId: String,
    token: String,
    counters: Map[String, Long],
    windows: Vector[ujson.Obj],
    temporal: Vector[ujson.Obj],
    invariantFailures: List[String],
    topBridges: Vector[ujson.Obj],
    outputs: List[String]
)

/** The Spark stage: persisted Hadoop and entity-resolution datasets in, temporal coauthorship
  * graph, researcher metrics, graph nodes and edges, and path and temporal summaries out.
  *
  * Definitions (all per window; `W = [start, end]` inclusive years, a work counts when its year
  * lies in `W`; works without a year are excluded and counted):
  *   - A researcher pair edge exists when two resolved researchers share at least one work in W.
  *     Mention pairs of the Hadoop run are mapped to researchers through the authorships, a pair of
  *     one researcher with themself is dropped, the pair is put in [[PairOrder]] order, and
  *     duplicates of one (pair, work) collapse to one.
  *   - `jointPublicationCount` is the number of distinct works the pair share in W; the weight.
  *   - `publicationCount`: distinct works of the researcher in W. Team size on a work is the number
  *     of distinct researchers on it; "coauthors on a paper" is that number minus one.
  *     `totalCoauthorOccurrences` sums it over works, `averageCoauthorsPerPaper` divides by
  *     `publicationCount`, `maximumCoauthorsOnOnePaper` is the largest, `maxTeamWorkIds` lists (at
  *     most `maxTeamWorks`) works that reach it.
  *   - `distinctCoauthorCount` is the graph degree and `weightedDegree` the sum of
  *     `jointPublicationCount` over incident edges.
  *   - `componentId`: connected component, `cc:` plus the smallest researcher ID of the component.
  *     `communityId`: label propagation, `community:` plus the label's researcher ID.
  *   - `coreness`: k-core number.
  *   - `bridgeScore` (method `participation-coefficient`): `1 - sum_c (w_vc / W_v)^2` over the
  *     communities c of v's neighbors. 0 for a researcher whose neighbors share one community (or
  *     with no neighbor). It is exact for the computed communities and NOT betweenness: it does not
  *     see structure beyond the first neighborhood, and it depends on the community result.
  *     `distinctCommunitiesConnected` is the number of distinct communities among the neighbors.
  *
  * Partitioning: all keyed joins use hash partitioning on the vertex or key with
  * `Params.partitions`; each algorithm iteration is one shuffle of the label messages (see
  * [[GraphAlgos]]). Counts, bounded top-N lists and one sampled path per pair are the only values
  * collected to the driver; output files are streamed sorted, one partition at a time.
  */
object Pipeline:

  val CodeVersion = "scholarchain-spark/1.1.0-phase7"
  val BridgeMethod = "participation-coefficient"
  val Stage = "spark-analytics"

  private final case class PairRec(a: String, b: String, workId: String, year: Int, conf: Double)

  private final case class TeamStat(pubs: Long, total: Long, max: Long, works: Vector[String])

  private final case class EdgeAgg(
      count: Long,
      first: Int,
      last: Int,
      works: Vector[String],
      conf: Double
  )

  private final case class Slim(
      researcherId: String,
      distinct: Long,
      avgTeam: Double,
      bridge: Double,
      compSize: Long
  )

  private def orThrow[A](line: String, r: Validated[A]): A = r match
    case Right(a) => a
    case Left(es) =>
      throw new IllegalStateException(s"malformed input record: ${es.take(2)} in ${line.take(120)}")

  private def N(x: Double): ujson.Value = ujson.Num(x)
  private def N(x: Long): ujson.Value = ujson.Num(x.toDouble)

  private def n(o: Option[?]): Any = o.getOrElse(null)

  def newSession(master: String, shufflePartitions: Int): SparkSession =
    val b = SparkSession
      .builder()
      .appName("scholarchain-spark-analytics")
      .config("spark.ui.enabled", "false")
      .config("spark.sql.shuffle.partitions", shufflePartitions.toString)
      .config("spark.default.parallelism", shufflePartitions.toString)
    val withMaster = if master.nonEmpty then b.master(master) else b
    val s = withMaster.getOrCreate()
    s.sparkContext.setLogLevel("ERROR")
    s

  private def tokenOf(w: GraphWindow): String =
    DatasetContracts
      .windowToken(w)
      .fold(es => throw new IllegalArgumentException(es.toString), identity)

  private def mergeWorks(x: Vector[String], y: Vector[String], cap: Int): Vector[String] =
    (x ++ y).distinct.sorted(using PairOrder.ordering).take(cap)

  private def inWindow(year: Int, w: GraphWindow): Boolean =
    year >= w.startYear && year <= w.endYear

  /** Run the whole stage. `createdAt` defaults to the createdAt of the entity-resolution run. */
  def run(
      spark: SparkSession,
      in: InputRuns,
      out: Path,
      params: Params,
      nonce: String,
      configHash: String,
      createdAt: Option[String] = None,
      codeVersion: String = CodeVersion
  ): Either[String, RunResult] =
    val C = DatasetContracts
    for
      hm <- SparkIo.readRunManifest(in.hadoopRoot, in.hadoopToken)
      em <- SparkIo.readRunManifest(in.erRoot, in.erToken)
      teamsIn <- SparkIo.inputFiles(in.hadoopRoot, C.publicationTeams, in.hadoopToken)
      pairsIn <- SparkIo.inputFiles(in.hadoopRoot, C.coauthorPairs, in.hadoopToken)
      authIn <- SparkIo.inputFiles(in.erRoot, C.authorships, in.erToken)
      researchersIn <- SparkIo.inputFiles(in.erRoot, C.canonicalResearchers, in.erToken)
      graphInputs <- GraphExport.inputs(in)
      snapshot = teamsIn._2.toList.sorted.mkString("+") match
        case "" => "unknown"
        case s => s
      manifest <- RunManifest
        .create(
          Stage,
          codeVersion,
          configHash,
          nonce,
          Vector(
            InputSnapshot("hadoop-run-manifest", snapshot, hm._2),
            InputSnapshot("er-run-manifest", snapshot, em._2)
          ),
          createdAt.getOrElse(em._1.createdAt)
        )
        .left
        .map(_.mkString("; "))
      token <- RunId.pathToken(manifest.runId).left.map(_.mkString("; "))
    yield execute(
      spark,
      out,
      params,
      manifest,
      token,
      snapshot,
      teamsIn._1,
      pairsIn._1,
      authIn._1,
      researchersIn._1,
      graphInputs
    )

  private def execute(
      spark: SparkSession,
      out: Path,
      params: Params,
      manifest: RunManifest,
      token: String,
      snapshot: String,
      teamFiles: Vector[Path],
      pairFiles: Vector[Path],
      authFiles: Vector[Path],
      researcherFiles: Vector[Path],
      graphInputs: GraphExport.Inputs
  ): RunResult =
    val sc = spark.sparkContext
    val runId = manifest.runId
    val codeVersion = manifest.codeVersion
    val parts = params.partitions
    val policy = params.policyVersion
    val C = DatasetContracts
    val counters = mutable.LinkedHashMap.empty[String, Long]
    val failures = mutable.ListBuffer.empty[String]
    val outputs = mutable.ListBuffer.empty[String]

    // A driver-local directory works only when every executor runs in the driver JVM's host; under
    // YARN executors on other nodes would write checkpoints the driver cannot read (Main requires
    // --checkpoint-dir hdfs://... there).
    if sc.getCheckpointDir.isEmpty && Main.isYarnMaster(sc.master) then
      throw new IllegalStateException("no checkpoint directory set for a yarn master")
    if sc.getCheckpointDir.isEmpty then
      sc.setCheckpointDir(Files.createTempDirectory("scholarchain-spark-ckpt").toString)

    // stale cleanup: a rerun of the same run token leaves no file of an earlier attempt
    val extraNames = List("graph-components", "graph-communities", "graph-paths", "graph-temporal")
    List(
      C.coauthorEdges,
      C.researcherMetrics,
      C.coauthorEdgesAnalytics,
      C.researcherMetricsAnalytics,
      C.graphNodes,
      C.graphEdges,
      C.runManifests
    )
      .foreach(c => SparkIo.clearRunDir(SparkIo.runDir(out, c, token)))
    extraNames.foreach(nm => SparkIo.clearRunDir(extraRunDir(out, nm, token)))

    // ---------------------------------------------------------------- inputs
    val teams = SparkIo.readRecords(sc, teamFiles, l => orThrow(l, Codec.read[PublicationTeam](l)))
    val pairs =
      SparkIo.readRecords(sc, pairFiles, l => orThrow(l, Codec.read[CoauthorPairCandidate](l)))
    val authorships = SparkIo
      .readRecords(sc, authFiles, l => orThrow(l, Codec.read[AuthorshipRecord](l)))
      .persist(StorageLevel.MEMORY_AND_DISK)
    val researchers =
      SparkIo.readRecords(sc, researcherFiles, l => orThrow(l, Codec.read[CanonicalResearcher](l)))

    val workYear = teams
      .flatMap(t => t.year.map(y => (t.workId, y)))
      .reduceByKey(math.min)
      .persist(StorageLevel.MEMORY_AND_DISK)
    counters("teamsRead") = teams.count()
    counters("worksWithYear") = workYear.count()
    counters("authorshipsRead") = authorships.count()

    // one (work, researcher) membership, however many mentions the researcher has on the work
    val members: RDD[(String, (String, Int))] = authorships
      .map(a => ((a.workId, a.researcherId), ()))
      .reduceByKey((x, _) => x)
      .map { case ((w, r), _) => (w, r) }
      .join(workYear)
      .map { case (w, (r, y)) => (w, (r, y)) }
      .persist(StorageLevel.MEMORY_AND_DISK)
    counters("membershipsWithYear") = members.count()

    // mention pairs -> researcher pairs
    val m2r: RDD[(String, (String, Double))] = authorships
      .map(a => (a.mentionId, (a.researcherId, a.matchConfidence)))
      .reduceByKey((x, y) => if PairOrder.lt(y._1, x._1) then y else x)
    val pairsRead = pairs.persist(StorageLevel.MEMORY_AND_DISK)
    counters("mentionPairsRead") = pairsRead.count()
    val withYear = pairsRead.filter(_.year.isDefined)
    val withYearCount = withYear.count()
    counters("mentionPairsWithoutYear") = counters("mentionPairsRead") - withYearCount
    val mapped = withYear
      .map(p => (p.mentionA, (p.mentionB, p.workId, p.year.get)))
      .join(m2r)
      .map { case (_, ((mb, w, y), (ra, ca))) => (mb, (ra, ca, w, y)) }
      .join(m2r)
      .map { case (_, ((ra, ca, w, y), (rb, cb))) => (ra, rb, w, y, math.min(ca, cb)) }
      .persist(StorageLevel.MEMORY_AND_DISK)
    val mappedCount = mapped.count()
    counters("mentionPairsMapped") = mappedCount
    counters("mentionPairsUnmapped") = withYearCount - mappedCount
    val selfPairs = mapped.filter((ra, rb, _, _, _) => ra == rb).count()
    counters("selfPairsDropped") = selfPairs
    val canonical = mapped
      .filter((ra, rb, _, _, _) => ra != rb)
      .map { (ra, rb, w, y, c) =>
        if PairOrder.lt(ra, rb) then ((ra, rb, w), (y, c)) else ((rb, ra, w), (y, c))
      }
    val deduped: RDD[PairRec] = canonical
      .reduceByKey((x, y) => (x._1, math.min(x._2, y._2)))
      .map { case ((a, b, w), (y, c)) => PairRec(a, b, w, y, c) }
      .persist(StorageLevel.MEMORY_AND_DISK)
    val dedupedCount = deduped.count()
    counters("duplicatePairsCollapsed") = mappedCount - selfPairs - dedupedCount
    counters("researcherPairsPerWork") = dedupedCount

    // ---------------------------------------------------------------- windows
    val windows: List[GraphWindow] =
      if params.windows.nonEmpty then params.windows
      else
        val ys = workYear.map(_._2)
        if workYear.isEmpty() then Nil else List(GraphWindow(ys.min(), ys.max()))
    counters("windows") = windows.size.toLong

    val windowSummaries = Vector.newBuilder[ujson.Obj]
    val slims = Vector.newBuilder[(GraphWindow, RDD[(String, Slim)])]
    val graphEdgeParts = Vector.newBuilder[RDD[(String, String)]]
    val nodeIds = Vector.newBuilder[RDD[String]]
    val topBridge = mutable.ListBuffer.empty[(Double, String, String)]

    windows.foreach { w =>
      val wt = tokenOf(w)
      val pw = deduped.filter(p => inWindow(p.year, w))
      val rep = params.repWorks

      // ---- edges
      val agg: RDD[((String, String), EdgeAgg)] = pw
        .map(p => ((p.a, p.b), EdgeAgg(1L, p.year, p.year, Vector(p.workId), p.conf)))
        .reduceByKey((x, y) =>
          EdgeAgg(
            x.count + y.count,
            math.min(x.first, y.first),
            math.max(x.last, y.last),
            mergeWorks(x.works, y.works, rep),
            math.min(x.conf, y.conf)
          )
        )
        .persist(StorageLevel.MEMORY_AND_DISK)
      val edgeRecs: RDD[CoauthorEdge] = agg
        .flatMap { case ((a, b), g) =>
          CoauthorEdgeId.of(a, b, w.startYear, w.endYear, policy).toOption.map { id =>
            CoauthorEdge(
              id,
              a,
              b,
              g.count,
              g.first,
              g.last,
              g.works,
              w.startYear,
              w.endYear,
              policy,
              Some(g.conf),
              Provenance(
                "coauthor-pairs",
                g.works.head,
                snapshot,
                runId,
                codeVersion,
                SchemaVersions.CoauthorEdge.current
              )
            )
          }
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val aggCount = agg.count()
      val edgeCount = edgeRecs.count()
      if aggCount != edgeCount then
        failures += s"$wt: ${aggCount - edgeCount} edges without a valid edge ID"
      val badEdges = edgeRecs.filter(e => CoauthorEdge.validate(e).nonEmpty).count()
      if badEdges > 0 then failures += s"$wt: $badEdges coauthor edges fail core validation"

      // ---- vertices and long IDs (ordered by PairOrder, so id order = researcher order)
      val vertexRes = members.filter(m => inWindow(m._2._2, w)).map(_._2._1).distinct()
      val idx: RDD[(String, Long)] = vertexRes
        .sortBy(identity, true, parts)(PairOrder.ordering, scala.reflect.ClassTag(classOf[String]))
        .zipWithIndex()
        .persist(StorageLevel.MEMORY_AND_DISK)
      val inv: RDD[(Long, String)] = idx.map(_.swap).persist(StorageLevel.MEMORY_AND_DISK)
      val vertices: RDD[Long] = inv.map(_._1)
      val vertexCount = idx.count()

      val longEdgesWithWorks: RDD[((Long, Long), (Long, Vector[String]))] = agg
        .map { case ((a, b), g) => (a, (b, g)) }
        .join(idx)
        .map { case (_, ((b, g), ia)) => (b, (ia, g)) }
        .join(idx)
        .map { case (_, ((ia, g), ib)) => ((ia, ib), (g.count, g.works)) }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val edges: RDD[GraphAlgos.WEdge] =
        longEdgesWithWorks
          .map { case ((u, v), (c, _)) => (u, v, c) }
          .persist(StorageLevel.MEMORY_AND_DISK)

      // ---- graph analytics
      val comp = GraphAlgos.components(vertices, edges, parts)
      val core = GraphAlgos.coreness(vertices, edges, parts)
      val comm = GraphAlgos.communities(vertices, edges, params.communityMaxIterations, parts)
      val bridge = GraphAlgos.participation(edges, comm, parts)
      val deg = GraphAlgos.degrees(edges)
      val compSizes =
        comp.map { case (_, l) => (l, 1L) }.reduceByKey(_ + _).persist(StorageLevel.MEMORY_AND_DISK)
      val commSizes =
        comm.map { case (_, l) => (l, 1L) }.reduceByKey(_ + _).persist(StorageLevel.MEMORY_AND_DISK)

      // ---- team statistics
      val mw = members.filter(m => inWindow(m._2._2, w)).map { case (work, (r, _)) => (work, r) }
      val teamSize = mw.map { case (work, _) => (work, 1L) }.reduceByKey(_ + _)
      val maxW = params.maxTeamWorks
      val teamStats: RDD[(String, TeamStat)] = mw
        .join(teamSize)
        .map { case (work, (r, size)) => (r, TeamStat(1L, size - 1, size - 1, Vector(work))) }
        .reduceByKey { (x, y) =>
          val works =
            if x.max > y.max then x.works
            else if y.max > x.max then y.works
            else mergeWorks(x.works, y.works, maxW)
          TeamStat(x.pubs + y.pubs, x.total + y.total, math.max(x.max, y.max), works)
        }

      // ---- assemble metrics: all per-vertex facts keyed by vertex ID, then label -> researcher
      val perVertex = inv
        .join(comp)
        .join(core)
        .join(comm)
        .leftOuterJoin(deg)
        .leftOuterJoin(bridge)
        .map { case (id, (((((res, cl), k), cm), d), b)) => (res, (id, cl, k, cm, d, b)) }
      val withTeams = perVertex.join(teamStats)
      val labelRes = inv
      val withComp = withTeams
        .map { case (res, ((_, cl, k, cm, d, b), ts)) => (cl, (res, cm, k, d, b, ts)) }
        .join(labelRes)
        .map { case (_, ((res, cm, k, d, b, ts), cc)) => (cm, (res, cc, k, d, b, ts)) }
        .join(labelRes)
        .map { case (_, ((res, cc, k, d, b, ts), cmRes)) => (res, cc, cmRes, k, d, b, ts) }
      val metrics: RDD[ResearcherMetrics] = withComp
        .map { case (res, cc, cmRes, k, d, b, ts) =>
          ResearcherMetrics(
            researcherId = res,
            publicationCount = ts.pubs,
            distinctCoauthorCount = d.map(_._1).getOrElse(0L),
            totalCoauthorOccurrences = ts.total,
            averageCoauthorsPerPaper = if ts.pubs > 0 then ts.total.toDouble / ts.pubs else 0.0,
            maximumCoauthorsOnOnePaper = ts.max,
            maxTeamWorkIds = ts.works,
            weightedDegree = d.map(_._2).getOrElse(0L).toDouble,
            componentId = "cc:" + cc,
            communityId = Some("community:" + cmRes),
            distinctCommunitiesConnected = Some(b.map(_._2).getOrElse(0L)),
            bridgeScore = Some(b.map(_._1).getOrElse(0.0)),
            bridgeMethod = Some(BridgeMethod),
            coreness = Some(k),
            windowStartYear = w.startYear,
            windowEndYear = w.endYear,
            policyVersion = policy,
            provenance = Provenance(
              "authorships",
              res,
              snapshot,
              runId,
              codeVersion,
              SchemaVersions.ResearcherMetrics.current
            )
          )
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      val metricCount = metrics.count()

      // ---- invariants
      val bad = metrics.filter(m => ResearcherMetrics.validate(m).nonEmpty).count()
      if bad > 0 then failures += s"$wt: $bad researcher metrics fail core validation"
      if metricCount != vertexCount then
        failures += s"$wt: metrics $metricCount != researchers $vertexCount"
      val sumDistinct = metrics.map(_.distinctCoauthorCount).fold(0L)(_ + _)
      if sumDistinct != 2 * edgeCount then
        failures += s"$wt: degree sum $sumDistinct != 2 * edges ${2 * edgeCount}"
      val sumJoint = edgeRecs.map(_.jointPublicationCount).fold(0L)(_ + _)
      val sumW = metrics.map(_.weightedDegree).fold(0.0)(_ + _)
      if sumW != 2.0 * sumJoint then
        failures += s"$wt: weighted degree sum $sumW != 2 * joint $sumJoint"
      val compTotal = compSizes.map(_._2).fold(0L)(_ + _)
      if compTotal != vertexCount then
        failures += s"$wt: component sizes sum $compTotal != researchers $vertexCount"
      val coreTooHigh = metrics.filter(m => m.coreness.exists(_ > m.distinctCoauthorCount)).count()
      if coreTooHigh > 0 then
        failures += s"$wt: $coreTooHigh researchers with coreness above degree"
      val coauthorTooMany =
        metrics.filter(m => m.distinctCoauthorCount > m.totalCoauthorOccurrences).count()
      if coauthorTooMany > 0 then
        failures += s"$wt: $coauthorTooMany researchers with more distinct than total coauthors"

      // ---- component and community summaries
      val compLines: RDD[(String, String)] = compSizes
        .join(labelRes)
        .map { case (_, (size, rep)) =>
          val id = "cc:" + rep
          (
            id,
            ujson.write(
              ujson.Obj(
                "windowStartYear" -> N(w.startYear),
                "windowEndYear" -> N(w.endYear),
                "componentId" -> id,
                "size" -> N(size)
              )
            )
          )
        }
      val crossByComm = edges
        .map { case (u, v, _) => (u, v) }
        .join(comm)
        .map { case (_, (v, cu)) => (v, cu) }
        .join(comm)
        .flatMap { case (_, (cu, cv)) => if cu != cv then Seq((cu, 1L), (cv, 1L)) else Nil }
        .reduceByKey(_ + _)
      val commLines: RDD[(String, String)] = commSizes
        .leftOuterJoin(crossByComm)
        .join(labelRes)
        .map { case (_, ((size, cross), rep)) =>
          val id = "community:" + rep
          (
            id,
            ujson.write(
              ujson.Obj(
                "windowStartYear" -> N(w.startYear),
                "windowEndYear" -> N(w.endYear),
                "communityId" -> id,
                "size" -> N(size),
                "crossCommunityEdges" -> N(cross.getOrElse(0L))
              )
            )
          )
        }

      // ---- path evidence between sampled high-degree researchers
      val adj = GraphAlgos.directed(edges, parts)
      val pivots = deg
        .takeOrdered(params.maxPathPairs + 1)(
          Ordering.by[(Long, (Long, Long)), (Long, Long)](x => (-x._2._2, x._1))
        )
        .map(_._1)
        .toVector
      val pathObjs = mutable.ListBuffer.empty[(String, String)]
      val resName = scala.collection.mutable.Map.empty[Long, String]
      def nameOf(id: Long): String =
        resName.getOrElseUpdate(id, inv.filter(_._1 == id).map(_._2).collect().head)
      pivots.sliding(2).filter(_.size == 2).foreach { pr =>
        val (s, t) = (pr(0), pr(1))
        val path = GraphAlgos.shortestPath(adj, s, t, params.maxHops)
        val obj = ujson.Obj(
          "windowStartYear" -> N(w.startYear),
          "windowEndYear" -> N(w.endYear),
          "from" -> nameOf(s),
          "to" -> nameOf(t),
          "maxHops" -> N(params.maxHops),
          "found" -> ujson.Bool(path.isDefined)
        )
        path.foreach { p =>
          obj("hops") = N(p.size - 1)
          obj("researchers") = ujson.Arr.from(p.map(nameOf))
          obj("workIdsPerHop") = ujson.Arr.from(p.sliding(2).filter(_.size == 2).map { e =>
            val key = (math.min(e(0), e(1)), math.max(e(0), e(1)))
            val ws = longEdgesWithWorks.filter(_._1 == key).map(_._2._2).collect().head
            ujson.Arr.from(ws)
          })
        }
        pathObjs += ((nameOf(s) + "|" + nameOf(t), ujson.write(obj)))
      }
      // sampled distance statistics from up to 3 pivots (bounded BFS)
      var dSum = 0L
      var dCnt = 0L
      var dMax = 0
      pivots.take(3).foreach { s =>
        val dist = GraphAlgos.bfs(adj, s, params.maxHops).map(_._2._1).filter(_ > 0)
        val (c, sm, mx) = dist
          .map(d => (1L, d.toLong, d))
          .fold((0L, 0L, 0))((a, b) => (a._1 + b._1, a._2 + b._2, math.max(a._3, b._3)))
        dCnt += c; dSum += sm; dMax = math.max(dMax, mx)
      }

      // ---- summary of the window
      val largest = if compSizes.isEmpty() then 0L else compSizes.map(_._2).max()
      val summary = ujson.Obj(
        "window" -> wt,
        "researchers" -> N(vertexCount),
        "edges" -> N(edgeCount),
        "jointPublicationTotal" -> N(sumJoint),
        "components" -> N(compSizes.count()),
        "largestComponent" -> N(largest),
        "largestComponentFraction" -> N((if vertexCount == 0 then 0.0
                                         else largest.toDouble / vertexCount)),
        "singletonResearchers" -> N(compSizes.filter(_._2 == 1L).count()),
        "communities" -> N(commSizes.count()),
        "maxCoreness" -> N((if core.isEmpty() then 0 else core.map(_._2).max())),
        "pathSampleMeanDistance" -> N((if dCnt == 0 then 0.0 else dSum.toDouble / dCnt)),
        "pathSampleMaxDistance" -> N(dMax),
        "pathSamplePivots" -> N(math.min(3, pivots.size)),
        "pathPairsMaterialized" -> N(pathObjs.size)
      )
      windowSummaries += summary
      topBridge ++= metrics
        .filter(_.bridgeScore.exists(_ > 0.0))
        .map(m => (m.bridgeScore.get, m.researcherId, wt))
        .takeOrdered(5)(Ordering.by[(Double, String, String), (Double, String)](x => (-x._1, x._2)))

      // ---- write window outputs
      def dirFor(c: DatasetContract): Path =
        SparkIo
          .outputDir(out, c, token, Some(wt))
          .fold(e => throw new IllegalStateException(e), identity)
      val dMetrics = dirFor(C.researcherMetrics)
      val dEdges = dirFor(C.coauthorEdges)
      outputs += SparkIo
        .writeJsonl(dMetrics, metrics.map(m => (m.researcherId, Codec.write(m))))
        .toString + " researcher-metrics " + dMetrics
      outputs += SparkIo
        .writeJsonl(dEdges, edgeRecs.map(e => (e.edgeId, Codec.write(e))))
        .toString + " coauthor-edges " + dEdges
      val pM = dirFor(C.researcherMetricsAnalytics)
      val pE = dirFor(C.coauthorEdgesAnalytics)
      SparkIo.writeParquet(spark, pM, C.researcherMetricsAnalytics, metrics.map(metricsRow))
      SparkIo.writeParquet(spark, pE, C.coauthorEdgesAnalytics, edgeRecs.map(edgeRow))
      outputs += s"parquet researcher-metrics $pM"
      outputs += s"parquet coauthor-edges $pE"
      val extra = (nm: String) => extraDir(out, nm, token, Some(wt))
      SparkIo.writeJsonl(extra("graph-components"), compLines)
      SparkIo.writeJsonl(extra("graph-communities"), commLines)
      SparkIo.writeJsonl(extra("graph-paths"), sc.parallelize(pathObjs.toSeq, 1))

      // ---- keep what the run level outputs need
      val ge: RDD[(String, String)] = edgeRecs
        .flatMap { e =>
          val props = SortedMap(
            "jointPublicationCount" -> e.jointPublicationCount.toString,
            "firstCollaborationYear" -> e.firstCollaborationYear.toString,
            "lastCollaborationYear" -> e.lastCollaborationYear.toString,
            "coauthorEdgeId" -> e.edgeId,
            "representativeWorkIds" -> e.representativeWorkIds.mkString("|"),
            "representativeWorkIdsJson" -> ujson.write(
              ujson.Arr.from(e.representativeWorkIds.map(ujson.Str(_)))
            )
          )
          GraphEdge
            .create(
              EdgeClass.CoauthoredWith,
              e.researcherA,
              e.researcherB,
              props,
              Some(GraphWindow(e.windowStartYear, e.windowEndYear)),
              policy,
              Seq(e.edgeId),
              Provenance(
                "coauthor-pairs",
                e.edgeId,
                snapshot,
                runId,
                codeVersion,
                SchemaVersions.GraphEdge.current
              )
            )
            .toOption
            .map(g => (g.edgeId, Codec.write(g)))
        }
        .persist(StorageLevel.MEMORY_AND_DISK)
      graphEdgeParts += ge
      nodeIds += inv.map(_._2)
      slims += ((
        w,
        withComp
          .map { case (res, _, _, _, d, b, ts) =>
            (
              res,
              Slim(
                res,
                d.map(_._1).getOrElse(0L),
                if ts.pubs > 0 then ts.total.toDouble / ts.pubs else 0.0,
                b.map(_._1).getOrElse(0.0),
                0L
              )
            )
          }
          .persist(StorageLevel.MEMORY_AND_DISK)
      ))
      counters(s"edges[$wt]") = edgeCount
      counters(s"researchers[$wt]") = vertexCount
    }

    // ---------------------------------------------------------------- run-level outputs
    val allEdges = graphEdgeParts.result()
    val allNodes = nodeIds.result()
    val coauthorGraphEdges =
      if allEdges.isEmpty then sc.emptyRDD[(String, String)] else sc.union(allEdges)
    val analyticsResearchers = if allNodes.isEmpty then sc.emptyRDD[String] else sc.union(allNodes)
    val graph = GraphExport.build(
      sc,
      graphInputs,
      teams,
      authorships,
      researchers,
      analyticsResearchers,
      snapshot,
      manifest,
      policy
    )
    val geRdd = coauthorGraphEdges.union(graph.edges.map(e => (e.edgeId, Codec.write(e))))
    val dGE = SparkIo
      .outputDir(out, C.graphEdges, token, None)
      .fold(e => throw new IllegalStateException(e), identity)
    val graphEdgeCount = SparkIo.writeJsonl(dGE, geRdd)
    outputs += graphEdgeCount.toString + " graph-edges " + dGE
    val nodeRdd =
      graph.nodes.map(n => (n.nodeId, Codec.write(n))).persist(StorageLevel.MEMORY_AND_DISK)
    val badNodes = nodeRdd.map(_._2).filter(l => Codec.parse[GraphNode](l).isLeft).count()
    if badNodes > 0 then failures += s"$badNodes graph nodes fail core validation"
    val dGN = SparkIo
      .outputDir(out, C.graphNodes, token, None)
      .fold(e => throw new IllegalStateException(e), identity)
    val nodeCount = SparkIo.writeJsonl(dGN, nodeRdd)
    outputs += nodeCount.toString + " graph-nodes " + dGN
    counters("graphNodes") = nodeCount
    counters("graphEdges") = graphEdgeCount
    graph.release()

    // ---- temporal change summary between consecutive windows
    val slimList = slims.result()
    val temporal = Vector.newBuilder[ujson.Obj]
    slimList.sliding(2).filter(_.size == 2).foreach { pr =>
      val (w0, s0) = pr(0)
      val (w1, s1) = pr(1)
      val both = s0.join(s1).persist(StorageLevel.MEMORY_AND_DISK)
      val continuing = both.count()
      val c0 = s0.count()
      val c1 = s1.count()
      def mean(f: ((Slim, Slim)) => Double): Double =
        if continuing == 0 then 0.0 else both.map(x => f(x._2)).sum() / continuing
      temporal += ujson.Obj(
        "fromWindow" -> tokenOf(w0),
        "toWindow" -> tokenOf(w1),
        "researchersFrom" -> N(c0),
        "researchersTo" -> N(c1),
        "continuing" -> N(continuing),
        "newInTo" -> N((c1 - continuing)),
        "absentInTo" -> N((c0 - continuing)),
        "meanDeltaDistinctCoauthors" -> N(mean(x => (x._2.distinct - x._1.distinct).toDouble)),
        "meanDeltaAverageTeamSize" -> N(mean(x => x._2.avgTeam - x._1.avgTeam)),
        "meanDeltaBridgeScore" -> N(mean(x => x._2.bridge - x._1.bridge)),
        "note" -> ("Windows may differ in length or overlap; counts are per window and not rescaled. Community and component IDs are labels of one window and are not compared across windows.")
      )
      both.unpersist()
    }
    val temporalV = temporal.result()
    val dTemp = extraDir(out, "graph-temporal", token, None)
    SparkIo.writeJsonl(
      dTemp,
      sc.parallelize(
        temporalV.map(o => (o("fromWindow").str + ">" + o("toWindow").str, ujson.write(o))),
        1
      )
    )

    // ---- run manifest, run-level marker last
    val mDir = SparkIo.manifestDir(out, token)
    Files.createDirectories(mDir)
    val top = topBridge.toList
      .sortBy(x => (-x._1, x._2))
      .take(5)
      .map { (s, r, w) =>
        ujson.Obj(
          "researcherId" -> r,
          "window" -> w,
          "bridgeScore" -> N(s),
          "method" -> BridgeMethod
        )
      }
      .toVector
    val windowsV = windowSummaries.result()
    val result = RunResult(
      runId,
      token,
      counters.toMap,
      windowsV,
      temporalV,
      failures.toList,
      top,
      outputs.toList
    )
    val countersJson = ujson.Obj(
      "runId" -> runId,
      "counters" -> ujson.Obj.from(counters.toList.map((k, v) => k -> ujson.Num(v.toDouble))),
      "windows" -> ujson.Arr.from(windowsV),
      "temporal" -> ujson.Arr.from(temporalV),
      "topBridges" -> ujson.Arr.from(top),
      "invariantFailures" -> ujson.Arr.from(failures.toList.map(ujson.Str(_))),
      "bridgeMethod" -> BridgeMethod,
      "communityMethod" -> "label-propagation(semi-synchronous, deterministic tie-break)"
    )
    Files.write(
      mDir.resolve("manifest.json"),
      Codec.write(manifest).getBytes(StandardCharsets.UTF_8)
    )
    Files.write(
      mDir.resolve("counters.json"),
      ujson.write(countersJson, indent = 2).getBytes(StandardCharsets.UTF_8)
    )
    if failures.nonEmpty then
      throw new IllegalStateException("invariant failures: " + failures.mkString("; "))
    Files.write(mDir.resolve(SparkIo.Success), Array.emptyByteArray)
    result

  def extraRunDir(out: Path, name: String, token: String): Path =
    out.resolve("curated").resolve(name).resolve("v1").resolve(s"run=$token")

  /** Module-local, unregistered summary datasets:
    * `<out>/curated/<name>/v1/run=<token>[/window=<w>]`.
    */
  def extraDir(out: Path, name: String, token: String, window: Option[String] = None): Path =
    val r = extraRunDir(out, name, token)
    window.fold(r)(w => r.resolve(s"window=$w"))

  def metricsRow(m: ResearcherMetrics): Row =
    Row(
      m.researcherId,
      m.publicationCount,
      m.distinctCoauthorCount,
      m.totalCoauthorOccurrences,
      m.averageCoauthorsPerPaper,
      m.maximumCoauthorsOnOnePaper,
      m.maxTeamWorkIds.toSeq,
      m.weightedDegree,
      m.componentId,
      n(m.communityId),
      n(m.distinctCommunitiesConnected),
      n(m.bridgeScore),
      n(m.bridgeMethod),
      n(m.coreness),
      m.windowStartYear,
      m.windowEndYear,
      m.policyVersion,
      SparkIo.provenanceRow(m.provenance)
    )

  def edgeRow(e: CoauthorEdge): Row =
    Row(
      e.edgeId,
      e.researcherA,
      e.researcherB,
      e.jointPublicationCount,
      e.firstCollaborationYear,
      e.lastCollaborationYear,
      e.representativeWorkIds.toSeq,
      e.windowStartYear,
      e.windowEndYear,
      e.policyVersion,
      n(e.minMatchConfidence),
      SparkIo.provenanceRow(e.provenance)
    )
