package io.scholarchain.spark

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import io.scholarchain.core.*
import io.scholarchain.spark.TestSupport.*

class PipelineSuite extends munit.FunSuite:

  private val W2020 = GraphWindow(2020, 2020)
  private def y(n: Int): Option[Int] = Some(n)
  private def r(k: String) = researcher(k)
  private def tok(res: RunResult) = res.token

  private def edges(out: Path, res: RunResult, w: GraphWindow): Vector[CoauthorEdge] =
    readAll[CoauthorEdge](windowDir(out, DatasetContracts.coauthorEdges, res.token, w))

  test("triangle plus tail: edges, distinct coauthors, weights, coreness, one component") {
    val (res, out) = runWorld(
      Seq(
        W("1", y(2020), Seq("A", "B")),
        W("2", y(2020), Seq("B", "C")),
        W("3", y(2020), Seq("A", "C")),
        W("4", y(2020), Seq("C", "D"))
      ),
      List(W2020)
    )
    assertEquals(res.invariantFailures, Nil)
    val m = metrics(out, tok(res), W2020)
    assertEquals(m(r("A")).distinctCoauthorCount, 2L)
    assertEquals(m(r("C")).distinctCoauthorCount, 3L)
    assertEquals(m(r("D")).distinctCoauthorCount, 1L)
    assertEquals(m(r("C")).weightedDegree, 3.0)
    assertEquals(m(r("C")).publicationCount, 3L)
    assertEquals(m(r("C")).totalCoauthorOccurrences, 3L)
    assertEquals(m(r("C")).averageCoauthorsPerPaper, 1.0)
    assertEquals(m(r("C")).maximumCoauthorsOnOnePaper, 1L)
    assertEquals(m.values.flatMap(_.coreness).toList.sorted, List(1, 2, 2, 2))
    assertEquals(m.values.map(_.componentId).toSet.size, 1)
    assertEquals(edges(out, res, W2020).size, 4)
  }

  test("two components, a star, and joint counts with first/last year and representatives") {
    val (res, out) = runWorld(
      Seq(
        W("1", y(2018), Seq("A", "B")),
        W("2", y(2020), Seq("A", "B")),
        W("3", y(2019), Seq("A", "B")),
        W("4", y(2019), Seq("S", "L1")),
        W("5", y(2019), Seq("S", "L2")),
        W("6", y(2019), Seq("S", "L3"))
      ),
      List(GraphWindow(2018, 2020))
    )
    val w = GraphWindow(2018, 2020)
    val m = metrics(out, tok(res), w)
    val ab =
      edges(out, res, w).find(e => Set(e.researcherA, e.researcherB) == Set(r("A"), r("B"))).get
    assertEquals(ab.jointPublicationCount, 3L)
    assertEquals((ab.firstCollaborationYear, ab.lastCollaborationYear), (2018, 2020))
    assertEquals(ab.representativeWorkIds, Vector("1", "2", "3").map(workId))
    assertEquals(m(r("A")).weightedDegree, 3.0)
    assertEquals(m(r("A")).distinctCoauthorCount, 1L)
    assertEquals(m(r("S")).distinctCoauthorCount, 3L)
    assertEquals(m(r("S")).coreness, Some(1))
    assertEquals(m.values.map(_.componentId).toSet.size, 2)
    assertEquals(res.windows.head("components").num.toLong, 2L)
    assertEquals(res.windows.head("largestComponent").num.toLong, 4L)
  }

  test("self-pairs are dropped and duplicate pairs of one work collapse") {
    // A has two mentions on the work: pairs (A1,A2) is a self-pair; (A1,B) and (A2,B) are one pair
    val (res, out) = runWorld(Seq(W("1", y(2020), Seq("A", "A", "B"))), List(W2020))
    assertEquals(res.counters("selfPairsDropped"), 1L)
    assertEquals(res.counters("duplicatePairsCollapsed"), 1L)
    val es = edges(out, res, W2020)
    assertEquals(es.size, 1)
    assertEquals(es.head.jointPublicationCount, 1L)
    val m = metrics(out, tok(res), W2020)
    assertEquals(m(r("A")).publicationCount, 1L)
    assertEquals(m(r("A")).maximumCoauthorsOnOnePaper, 1L) // team of two distinct researchers
    assert(PairOrder.lt(es.head.researcherA, es.head.researcherB))
  }

  test("team size statistics and the works behind the maximum") {
    val (res, out) = runWorld(
      Seq(
        W("1", y(2020), Seq("A", "B")),
        W("2", y(2020), Seq("A", "B", "C", "D")),
        W("3", y(2020), Seq("A", "C", "E", "F"))
      ),
      List(W2020)
    )
    val a = metrics(out, tok(res), W2020)(r("A"))
    assertEquals(a.publicationCount, 3L)
    assertEquals(a.totalCoauthorOccurrences, 1L + 3L + 3L)
    assertEqualsDouble(a.averageCoauthorsPerPaper, 7.0 / 3.0, 1e-12)
    assertEquals(a.maximumCoauthorsOnOnePaper, 3L)
    assertEquals(a.maxTeamWorkIds, Vector("2", "3").map(workId))
    assertEquals(a.distinctCoauthorCount, 5L)
  }

  test("window filtering: each window sees only its years; works without a year are excluded") {
    val w1 = GraphWindow(2018, 2019)
    val w2 = GraphWindow(2020, 2021)
    val (res, out) = runWorld(
      Seq(
        W("1", y(2018), Seq("A", "B")),
        W("2", y(2020), Seq("B", "C")),
        W("3", None, Seq("C", "D"))
      ),
      List(w1, w2)
    )
    assertEquals(
      edges(out, res, w1).map(e => (e.researcherA, e.researcherB)),
      Vector(PairOrderTest.ordered(r("A"), r("B")))
    )
    assertEquals(
      edges(out, res, w2).map(e => (e.researcherA, e.researcherB)),
      Vector(PairOrderTest.ordered(r("B"), r("C")))
    )
    assertEquals(metrics(out, tok(res), w1).keySet, Set(r("A"), r("B")))
    assertEquals(metrics(out, tok(res), w2).keySet, Set(r("B"), r("C")))
    assertEquals(res.counters("mentionPairsWithoutYear"), 1L)
    assertEquals(res.temporal.size, 1)
    assertEquals(res.temporal.head("continuing").num.toLong, 1L) // B is in both windows
    assertEquals(
      edges(out, res, w1).map(e => (e.windowStartYear, e.windowEndYear)).distinct,
      Vector((2018, 2019))
    )
  }

  test("two cliques joined by one work: two communities, bridge on the joining researchers") {
    val a = Seq("A1", "A2", "A3", "A4")
    val b = Seq("B1", "B2", "B3", "B4")
    val (res, out) = runWorld(
      Seq(W("a", y(2020), a), W("b", y(2020), b), W("x", y(2020), Seq("A4", "B1"))),
      List(W2020)
    )
    assertEquals(res.invariantFailures, Nil)
    val m = metrics(out, tok(res), W2020)
    assertEquals(a.map(k => m(r(k)).communityId).toSet.size, 1)
    assertEquals(b.map(k => m(r(k)).communityId).toSet.size, 1)
    assertNotEquals(m(r("A1")).communityId, m(r("B1")).communityId)
    val ranked = m.values.toList.sortBy(x => (-x.bridgeScore.get, x.researcherId))
    assertEquals(ranked.take(2).map(_.researcherId).toSet, Set(r("A4"), r("B1")))
    assertEqualsDouble(m(r("A4")).bridgeScore.get, 0.375, 1e-12)
    assertEquals(m(r("A4")).distinctCommunitiesConnected, Some(2L))
    assertEquals(m(r("A1")).bridgeScore, Some(0.0))
    assertEquals(m(r("A1")).coreness, Some(3))
    assertEquals(m(r("A4")).bridgeMethod, Some(Pipeline.BridgeMethod))
    assertEquals(
      res.topBridges.head("researcherId").str,
      List(r("A4"), r("B1")).min(using PairOrder.ordering)
    )
  }

  test("path evidence carries work IDs per hop and the files carry _SUCCESS markers") {
    val (res, out) = runWorld(
      Seq(
        W("1", y(2020), Seq("A", "B")),
        W("2", y(2020), Seq("B", "C")),
        W("3", y(2020), Seq("C", "D")),
        W("4", y(2020), Seq("D", "E"))
      ),
      List(W2020)
    )
    val paths =
      Paths.get(Pipeline.extraDir(out, "graph-paths", tok(res), Some("2020-2020")).toString)
    val objs = new String(
      Files.readAllBytes(paths.resolve("part-00000.jsonl")),
      StandardCharsets.UTF_8
    ).linesIterator.map(ujson.read(_)).toList
    assert(objs.nonEmpty)
    assert(objs.forall(_("found").bool))
    val longest = objs.maxBy(o => o("hops").num)
    assertEquals(longest("workIdsPerHop").arr.size, longest("hops").num.toInt)
    assert(Files.exists(paths.resolve("_SUCCESS")))
    // dataset markers, run-level marker, and the Parquet twin
    List(
      DatasetContracts.researcherMetrics,
      DatasetContracts.coauthorEdges,
      DatasetContracts.researcherMetricsAnalytics,
      DatasetContracts.coauthorEdgesAnalytics
    )
      .foreach(c =>
        assert(
          Files.exists(windowDir(out, c, tok(res), W2020).resolve("_SUCCESS")),
          c.zone + c.name
        )
      )
    assert(Files.exists(SparkIo.manifestDir(out, tok(res)).resolve("_SUCCESS")))
    val pq = spark.read.parquet(
      windowDir(out, DatasetContracts.researcherMetricsAnalytics, tok(res), W2020).toString
    )
    assertEquals(pq.count(), 5L)
    assertEquals(pq.columns.toList, DatasetContracts.researcherMetricsAnalytics.fieldNames)
    val pe = spark.read.parquet(
      windowDir(out, DatasetContracts.coauthorEdgesAnalytics, tok(res), W2020).toString
    )
    assertEquals(pe.count(), 4L)
    assertEquals(pe.columns.toList, DatasetContracts.coauthorEdgesAnalytics.fieldNames)
  }

  private def graphDir(out: Path, c: DatasetContract, res: RunResult): Path =
    SparkIo.outputDir(out, c, res.token, None).toOption.get

  test("graph exports resolve evidence and typed enrichment endpoints") {
    val root = tmp()
    val paperId = "1|appendix"
    val in = writeWorld(
      root,
      Seq(W(paperId, y(2020), Seq("A", "B")), W("2", y(2020), Seq("B", "C"))),
      enriched = true
    )
    val out = root.resolve("out")
    val res = Pipeline.run(spark, in, out, params(List(W2020)), "n1", "cfg").toOption.get
    val nodes = readAll[GraphNode](graphDir(out, DatasetContracts.graphNodes, res))
    val gedges = readAll[GraphEdge](graphDir(out, DatasetContracts.graphEdges, res))
    val nodeById = nodes.map(n => n.nodeId -> n).toMap
    val byType = gedges.groupBy(_.edgeType).withDefaultValue(Vector.empty)
    def endpoints(c: EdgeClass) = byType(c).map(e => (e.fromId, e.toId)).toSet

    assertEquals(nodeById.size, nodes.size)
    assertEquals(
      nodes.filter(_.nodeType == NodeClass.Researcher).map(_.nodeId).toSet,
      Set("A", "B", "C").map(r)
    )
    assertEquals(nodeById(r("A")).label, "Person A")
    assertEquals(nodeById(workId(paperId)).label, s"Paper $paperId")
    assertEquals(nodeById(workId(paperId)).properties("publicationYear"), "2020")
    assertEquals(nodeById(venueId).nodeType, NodeClass.Venue)
    assertEquals(nodeById(institutionId).nodeType, NodeClass.Institution)
    assertEquals(nodeById(topicId).nodeType, NodeClass.Topic)
    assertEquals(
      endpoints(EdgeClass.PublishedIn),
      Set(workId(paperId) -> venueId, workId("2") -> venueId)
    )
    assertEquals(
      endpoints(EdgeClass.HasTopic),
      Set(workId(paperId) -> topicId, workId("2") -> topicId)
    )
    assertEquals(
      endpoints(EdgeClass.AffiliatedWith),
      Set("A", "B", "C").map(k => r(k) -> institutionId)
    )
    val authored = endpoints(EdgeClass.Authored)
    assertEquals(authored.size, 4)
    val evidenceByCoauthorId = edges(out, res, W2020)
      .map(e => e.edgeId -> e.representativeWorkIds)
      .toMap
    assertEquals(byType(EdgeClass.CoauthoredWith).size, 2)
    byType(EdgeClass.CoauthoredWith).foreach { e =>
      assertEquals(e.windowStartYear, Some(2020))
      val works = ujson.read(e.properties("representativeWorkIdsJson")).arr.map(_.str).toVector
      assertEquals(works, evidenceByCoauthorId(e.properties("coauthorEdgeId")))
      assertEquals(e.properties("representativeWorkIds"), works.mkString("|"))
      works.foreach { wid =>
        assertEquals(nodeById(wid).nodeType, NodeClass.Work)
        assert(authored((e.fromId, wid)) && authored((e.toId, wid)))
      }
    }
    assertEquals(byType(EdgeClass.ResolvesTo).size, 4)
    assertEquals(byType(EdgeClass.DerivedFrom).size, 2)
    assertEquals(byType(EdgeClass.SupportedBy).size, 4)
    assert(gedges.forall(e => nodeById.contains(e.fromId) && nodeById.contains(e.toId)))
    assert(
      (nodes.map(_.provenance) ++ gedges.map(_.provenance)).forall(p =>
        p.runId == res.runId && p.codeVersion == Pipeline.CodeVersion
      )
    )
    assert(
      metrics(out, tok(res), W2020).values.forall(m =>
        m.maxTeamWorkIds.forall(w => authored((m.researcherId, w)))
      )
    )
  }

  test(
    "determinism: a rerun with another nonce is logically equivalent; same nonce clears stale files"
  ) {
    val works = Seq(
      W("1", y(2020), Seq("A", "B", "C")),
      W("2", y(2020), Seq("C", "D")),
      W("3", y(2021), Seq("D", "E"))
    )
    val root = tmp()
    val in = writeWorld(root, works)
    val ws = List(GraphWindow(2020, 2021))
    val out1 = root.resolve("o1")
    val out2 = root.resolve("o2")
    val r1 = Pipeline.run(spark, in, out1, params(ws), "n1", "cfg").toOption.get
    val r2 = Pipeline.run(spark, in, out2, params(ws), "n2", "cfg").toOption.get
    assertNotEquals(r1.runId, r2.runId)
    def logical[A](dir: Path, family: SchemaFamily): Vector[String] =
      new String(
        Files.readAllBytes(dir.resolve("part-00000.jsonl")),
        StandardCharsets.UTF_8
      ).linesIterator
        .map(l => DeterminismContract.logicalFormOfLine(family.name, l).toOption.get)
        .toVector
    val w = ws.head
    List(
      (DatasetContracts.researcherMetrics, SchemaVersions.ResearcherMetrics),
      (DatasetContracts.coauthorEdges, SchemaVersions.CoauthorEdge)
    ).foreach { (c, fam) =>
      val a = logical(windowDir(out1, c, r1.token, w), fam)
      val b = logical(windowDir(out2, c, r2.token, w), fam)
      assert(a.nonEmpty)
      assertEquals(a, b, c.name)
    }
    List(
      (DatasetContracts.graphNodes, SchemaVersions.GraphNode),
      (DatasetContracts.graphEdges, SchemaVersions.GraphEdge)
    ).foreach { (c, fam) =>
      assertEquals(logical(graphDir(out1, c, r1), fam), logical(graphDir(out2, c, r2), fam), c.name)
    }
    val legacyWorks = readAll[GraphNode](graphDir(out1, DatasetContracts.graphNodes, r1))
      .filter(_.nodeType == NodeClass.Work)
    assertEquals(legacyWorks.map(_.nodeId).toSet, works.map(w => workId(w.id)).toSet)
    assert(legacyWorks.forall(_.provenance.sourceDataset == DatasetContracts.publicationTeams.name))
    // the raw files differ (run IDs are in the provenance), the logical forms do not
    val raw1 = Files
      .readAllBytes(
        windowDir(out1, DatasetContracts.researcherMetrics, r1.token, w).resolve("part-00000.jsonl")
      )
      .toList
    val raw2 = Files
      .readAllBytes(
        windowDir(out2, DatasetContracts.researcherMetrics, r2.token, w).resolve("part-00000.jsonl")
      )
      .toList
    assertNotEquals(raw1, raw2)
    // same nonce, same output root: a stray file of an earlier attempt is removed
    val stray =
      windowDir(out1, DatasetContracts.researcherMetrics, r1.token, w).resolve("part-00007.jsonl")
    Files.write(stray, Array[Byte](1))
    Pipeline.run(spark, in, out1, params(ws), "n1", "cfg").toOption.get
    assert(!Files.exists(stray))
  }

  test("an input run without its run-level _SUCCESS is refused") {
    val root = tmp()
    val in = writeWorld(root, Seq(W("1", y(2020), Seq("A", "B"))))
    Files.delete(SparkIo.manifestDir(in.hadoopRoot, in.hadoopToken).resolve("_SUCCESS"))
    val res = Pipeline.run(spark, in, root.resolve("out"), params(List(W2020)), "n1", "cfg")
    assert(res.left.exists(_.contains("_SUCCESS")), res.toString)
  }

  test("end to end over the real-derived fixture") {
    val fx = Paths.get(getClass.getResource("/fixture").toURI)
    val in = InputRuns(
      fx.resolve("hadoop"),
      "v1-0fd85e212ba7e5583fb130def36704be3e6828ed7672b43059ed2651b8d2b891",
      fx.resolve("er"),
      "v1-01fb9c01b7eb06e8eebba701bc3b153b61e0d85d47301e4c6d9b3ea104923287"
    )
    val out = tmp().resolve("out")
    val ws = List(GraphWindow(2019, 2020), GraphWindow(2021, 2022))
    val res = Pipeline
      .run(spark, in, out, params(ws), "fx", "cfg")
      .fold(e => throw new AssertionError(e), identity)
    assertEquals(res.invariantFailures, Nil)
    assert(res.counters("selfPairsDropped") >= 0L)
    assertEquals(res.windows.size, 2)
    assert(res.windows.head("edges").num > 0)
    assertEquals(res.temporal.size, 1)
    ws.foreach { w =>
      val ms = metrics(out, res.token, w)
      assert(ms.nonEmpty)
      assert(ms.values.forall(m => ResearcherMetrics.validate(m).isEmpty))
      assert(edges(out, res, w).forall(e => CoauthorEdge.validate(e).isEmpty))
      assert(
        Files.exists(
          windowDir(out, DatasetContracts.researcherMetrics, res.token, w).resolve("_SUCCESS")
        )
      )
    }
    val mDir = SparkIo.manifestDir(out, res.token)
    assert(Files.exists(mDir.resolve("_SUCCESS")))
    assert(Files.exists(mDir.resolve("manifest.json")))
    assert(
      Codec
        .read[RunManifest](
          new String(Files.readAllBytes(mDir.resolve("manifest.json")), StandardCharsets.UTF_8)
        )
        .isRight
    )
  }

private object PairOrderTest:
  def ordered(x: String, y: String): (String, String) =
    if PairOrder.lt(x, y) then (x, y) else (y, x)
