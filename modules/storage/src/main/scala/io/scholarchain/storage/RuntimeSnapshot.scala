package io.scholarchain.storage

import io.scholarchain.core.{
  CanonicalResearcher,
  CoauthorEdge,
  Codec,
  DatasetContract,
  DatasetContracts,
  GraphWindow,
  Provenance,
  RecordContract,
  ResearcherMetrics,
  RunId,
  RunManifest,
  SchemaVersions
}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** Loads completed local Phase 5/6 JSONL exports for the requested exact windows. */
object RuntimeSnapshotLoader:
  private val C = DatasetContracts
  private val operation = "load-runtime-snapshot"
  private val maxParts = 64
  private val maxPartitionBytes = 32L * 1024 * 1024
  private val maxRowChars = 256 * 1024
  private val maxManifest = 1024 * 1024
  private val maxResearchers = 20000
  private val maxMetrics = 100000
  private val maxCommunities = 20000
  private val maxNeighbors = 8
  private val maxCoauthorEdges = 100000

  def load(
      sparkRoot: Path,
      sparkRunId: String,
      entityRoot: Path,
      entityRunId: String,
      window: GraphWindow,
      comparisonWindows: Vector[GraphWindow] = Vector.empty
  ): StorageResult[RuntimeSnapshot] =
    val windows = window +: comparisonWindows
    if windows.size > 8 || windows.distinct != windows ||
      windows.exists(w => GraphWindow.validate("window", w).nonEmpty)
    then invalid("invalid, duplicate or unbounded metric windows")
    else
      for
        sparkToken <- valid(RunId.pathToken(sparkRunId), "invalid Spark run ID")
        entityToken <- valid(RunId.pathToken(entityRunId), "invalid entity-resolution run ID")
        spark <- checkedIo("unavailable Spark root")(sparkRoot.toRealPath())
        entity <- checkedIo("unavailable entity-resolution root")(entityRoot.toRealPath())
        sparkManifest <- loadManifest(spark, sparkToken, sparkRunId, "spark-analytics")
        entityManifest <- loadManifest(entity, entityToken, entityRunId, "entity-resolution")
        snapshot <- linkManifests(sparkManifest._1, entityManifest._2)
        researcherDir <- partition(entity, C.canonicalResearchers, "run" -> entityToken)
        researchers <- jsonRows[CanonicalResearcher](researcherDir, maxResearchers)
        ids = researchers.map(_.researcherId).toSet
        _ <- ensure(
          ids.size == researchers.size && researchers.forall(r =>
            sameRun(r.provenance, entityManifest._1)
          ),
          "duplicate or wrong-run researchers"
        )
        data <- Storage.fold(
          windows,
          (Vector.empty[ResearcherMetrics], Vector.empty[RuntimeCommunity])
        ) { case ((allMetrics, allCommunities), selected) =>
          loadWindow(
            spark,
            sparkToken,
            sparkManifest._1,
            snapshot,
            ids,
            selected,
            maxMetrics - allMetrics.size,
            maxCommunities - allCommunities.size
          )
            .map((metrics, communities) => (allMetrics ++ metrics, allCommunities ++ communities))
        }
      yield RuntimeSnapshot(
        sparkRunId,
        window,
        researchers.sortBy(_.researcherId),
        data._1,
        data._2
      )

  private def loadWindow(
      root: Path,
      token: String,
      manifest: RunManifest,
      snapshot: String,
      people: Set[String],
      window: GraphWindow,
      remainingMetrics: Int,
      remainingCommunities: Int
  ): StorageResult[(Vector[ResearcherMetrics], Vector[RuntimeCommunity])] =
    for
      windowToken <- valid(C.windowToken(window), "invalid window partition")
      metricsDir <- partition(root, C.researcherMetrics, "run" -> token, "window" -> windowToken)
      edgeDir <- partition(root, C.coauthorEdges, "run" -> token, "window" -> windowToken)
      metrics <- jsonRows[ResearcherMetrics](metricsDir, remainingMetrics)
      edges <- jsonRows[CoauthorEdge](edgeDir, maxCoauthorEdges)
      byId = metrics.map(m => m.researcherId -> m.communityId).toMap
      _ <- ensure(
        byId.size == metrics.size && metrics.forall(m =>
          people(m.researcherId) && sameRun(m.provenance, manifest) &&
            m.provenance.sourceSnapshot == snapshot && m.windowStartYear == window.startYear &&
            m.windowEndYear == window.endYear && m.communityId.nonEmpty
        ),
        "duplicate or wrong-window metrics, unknown researchers, or missing community membership"
      )
      _ <- ensure(
        edges.map(_.edgeId).distinct.size == edges.size && edges.forall(e =>
          sameRun(e.provenance, manifest) && e.provenance.sourceSnapshot == snapshot &&
            e.windowStartYear == window.startYear && e.windowEndYear == window.endYear &&
            byId.contains(e.researcherA) && byId.contains(e.researcherB)
        ),
        "duplicate or wrong-window edges or unknown endpoints"
      )
      summaries = root
        .resolve("curated")
        .resolve("graph-communities")
        .resolve("v1")
        .resolve(s"run=$token")
        .resolve(s"window=$windowToken")
      communities <- rows(summaries, remainingCommunities)(
        readCommunity(_, manifest, snapshot, window)
      )
      linked <- linkCommunities(metrics, edges, communities)
    yield (metrics.sortBy(_.researcherId), linked.sortBy(_.communityId))

  private def linkCommunities(
      metrics: Vector[ResearcherMetrics],
      edges: Vector[CoauthorEdge],
      communities: Vector[RuntimeCommunity]
  ): StorageResult[Vector[RuntimeCommunity]] =
    val labels = metrics.map(m => m.researcherId -> m.communityId.get).toMap
    val sizes = labels.valuesIterator.toVector.groupMapReduce(identity)(_ => 1L)(_ + _)
    val crossCounts = mutable.Map.empty[String, Long].withDefaultValue(0L)
    val neighbors = mutable.Map.empty[String, mutable.Map[String, Long]]
    def cross(from: String, to: String): Unit =
      crossCounts(from) += 1L
      val links = neighbors.getOrElseUpdate(from, mutable.Map.empty.withDefaultValue(0L))
      links(to) += 1L
    edges.foreach { e =>
      val from = labels(e.researcherA)
      val to = labels(e.researcherB)
      if from != to then
        cross(from, to)
        cross(to, from)
    }
    val ids = communities.map(_.communityId)
    if ids.distinct.size != ids.size || ids.toSet != sizes.keySet || communities.exists(c =>
        sizes(c.communityId) != c.size || crossCounts(c.communityId) != c.crossCommunityEdges
      )
    then invalid("community summaries disagree with stored membership or edges")
    else
      Right(communities.map { c =>
        val ranked = neighbors
          .get(c.communityId)
          .toVector
          .flatMap(_.toVector)
          .sortBy((id, count) => (-count, id))
          .take(maxNeighbors)
          .map(_._1)
        c.copy(neighborIds = ranked)
      })

  private def readCommunity(
      line: String,
      manifest: RunManifest,
      snapshot: String,
      window: GraphWindow
  ): StorageResult[RuntimeCommunity] = checkedIo("invalid community summary") {
    val raw = ujson.read(line)
    val id = raw("communityId").str
    val size = raw("size").num
    val cross = raw("crossCommunityEdges").num
    require(
      id.nonEmpty && id.length <= 256 && raw("windowStartYear").num == window.startYear &&
        raw("windowEndYear").num == window.endYear && size.isValidInt && size >= 1 &&
        cross.isValidInt && cross >= 0
    )
    RuntimeCommunity(
      id,
      size.toLong,
      cross.toLong,
      Vector.empty,
      window,
      Provenance("graph-communities", id, snapshot, manifest.runId, manifest.codeVersion, 1)
    )
  }

  private def loadManifest(
      root: Path,
      token: String,
      runId: String,
      stage: String
  ): StorageResult[(RunManifest, String)] =
    for
      directory <- partition(root, C.runManifests, "run" -> token)
      file = directory.resolve("manifest.json")
      bytes <- checkedIo("missing or oversized run manifest") {
        require(completed(directory) && localRegular(file))
        Using.resource(Files.newInputStream(file))(_.readNBytes(maxManifest + 1))
      }
      _ <- ensure(bytes.length <= maxManifest, "oversized run manifest")
      text <- checkedIo("invalid run manifest encoding") {
        UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString
      }
      manifest <- valid(Codec.read[RunManifest](text), "invalid run manifest")
      _ <- ensure(manifest.runId == runId && manifest.stage == stage, "unexpected run manifest")
    yield (manifest, Storage.sha256(bytes))

  private def linkManifests(spark: RunManifest, entityHash: String): StorageResult[String] =
    val hadoop = spark.inputs.filter(_.dataset == "hadoop-run-manifest")
    val entity = spark.inputs.filter(_.dataset == "er-run-manifest")
    if hadoop.size == 1 && entity.size == 1 && entity.head.checksumSha256 == entityHash &&
      hadoop.head.snapshot == entity.head.snapshot
    then Right(entity.head.snapshot)
    else invalid("entity-resolution manifest is not the source of the selected Spark run")

  private def jsonRows[A: RecordContract](directory: Path, limit: Int): StorageResult[Vector[A]] =
    rows(directory, limit)(text => valid(Codec.read[A](text), "invalid persisted JSONL record"))

  private def rows[A](directory: Path, limit: Int)(
      parse: String => StorageResult[A]
  ): StorageResult[Vector[A]] =
    for
      files <- checkedIo("missing, incomplete or oversized data partition") {
        require(completed(directory))
        val paths = Using.resource(Files.list(directory)) { stream =>
          stream
            .iterator()
            .asScala
            .filter(p => p.getFileName.toString.matches("part-[^/]+\\.jsonl"))
            .take(maxParts + 1)
            .toVector
            .sortBy(_.getFileName.toString)
        }
        require(paths.nonEmpty && paths.size <= maxParts && paths.forall(localRegular))
        val sizes = paths.map(Files.size(_))
        require(sizes.forall(_ <= maxPartitionBytes) && sizes.sum <= maxPartitionBytes)
        paths
      }
      data <- Storage.fold(files, Vector.empty[A]) { (previous, file) =>
        checkedIo("unreadable JSONL partition") {
          Using.resource(Files.newBufferedReader(file, UTF_8)) { reader =>
            val lines = reader.lines().iterator()
            var result: StorageResult[Vector[A]] = Right(previous)
            var count = previous.size
            while result.isRight && lines.hasNext do
              val line = lines.next()
              result = result.flatMap { entries =>
                if count >= limit || line.length > maxRowChars then
                  invalid("JSONL exceeds row bound")
                else parse(line).map(entries :+ _)
              }
              count += 1
            result
          }
        }.flatten
      }
    yield data

  private def partition(
      root: Path,
      contract: DatasetContract,
      params: (String, String)*
  ): StorageResult[Path] =
    valid(contract.directory(root.toString, params.toMap), "invalid data partition").map(Path.of(_))

  private def completed(dir: Path): Boolean = Files.isDirectory(dir) && dir.toRealPath() == dir &&
    localRegular(dir.resolve("_SUCCESS"))

  private def localRegular(path: Path): Boolean =
    Files.isRegularFile(path) && path.toRealPath() == path

  private def sameRun(provenance: Provenance, manifest: RunManifest): Boolean =
    provenance.runId == manifest.runId && provenance.codeVersion == manifest.codeVersion

  private def checkedIo[A](detail: String)(body: => A): StorageResult[A] =
    Try(body).toOption.toRight(StorageFailure(FailureKind.Invalid, operation, detail))

  private def valid[A](result: Either[?, A], detail: String): StorageResult[A] =
    result.left.map(_ => StorageFailure(FailureKind.Invalid, operation, detail))

  private def ensure(value: Boolean, detail: String): StorageResult[Unit] =
    if value then Right(()) else invalid(detail)

  private def invalid[A](detail: String): StorageResult[A] = Storage.invalid(operation, detail)
