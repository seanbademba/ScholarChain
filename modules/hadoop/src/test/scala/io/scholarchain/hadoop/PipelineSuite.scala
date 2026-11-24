package io.scholarchain.hadoop

import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import io.scholarchain.core.*

import TestSupport.*

/** End-to-end bounded run: the real DBLP sample, Crossref, OpenAlex works and authors, and the
  * ORCID iD list, through three real MapReduce jobs on Hadoop's LocalJobRunner.
  */
class PipelineSuite extends munit.FunSuite:

  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(10, "min")

  private val tmp = tempDir("pipeline-e2e")
  private val root = tmp.resolve("data")
  private val Snapshot = "2026-11-24"

  private def args(nonce: String) = PipelineArgs(
    dblp = Some(DblpSample.toString),
    crossref = Some(CrossrefSample.toString),
    openAlexWorks = Some(OpenAlexWorks.toString),
    openAlexAuthors = Some(OpenAlexAuthors.toString),
    orcidIds = Some(OrcidIds.toString),
    snapshot = Snapshot,
    nonce = nonce,
    createdAt = Some("2026-11-24T00:00:00Z")
  )

  private lazy val cfg: LoadedConfig =
    ConfigLoader
      .load(
        Map.empty,
        Map(
          "scholarchain.pipeline.data-root" -> root.toString,
          "scholarchain.pipeline.parallelism" -> "2"
        )
      )
      .fold(e => fail(e.toString), identity)

  private def go(nonce: String): PipelineResult =
    Pipeline.run(localConf(tmp), cfg, args(nonce)).fold(m => fail(m), identity)

  private lazy val runA: PipelineResult = go("nonce-A")
  private lazy val runB: PipelineResult = go("nonce-B")

  private def family(ds: String): String =
    DeterminismContract.forRecordType(DatasetContracts.byName(ds).get.recordType).get.family

  /** All lines of a dataset, over every part file of a run. */
  private def datasetLines(r: PipelineResult, ds: String): Vector[String] =
    r.files.getOrElse(ds, Nil).flatMap(f => lines(Path.of(r.root, f))).toVector

  private def parsed[A](r: PipelineResult, ds: String)(using c: RecordContract[A]): Vector[A] =
    datasetLines(r, ds).map(l => Codec.parse[A](l).fold(e => fail(s"$ds: $e"), identity))

  test("three real MapReduce jobs ran and wrote their outputs under the contract layout") {
    assertEquals(runA.jobs.map(_._1), List("normalize", "pairs", "blocking"))
    val expected = Set(
      "normalized-works",
      "author-mentions",
      "publication-teams",
      "coauthor-pairs",
      "venues",
      "institutions",
      "topics",
      "match-candidates"
    )
    assertEquals(runA.files.keySet, expected ++ runA.files.keySet.intersect(Set("rejects")))
    val token = runA.runToken
    assertEquals(token, DatasetContracts.runToken(runA.manifest.runId).toOption.get)
    for (ds, fs) <- runA.files; f <- fs do
      val c = DatasetContracts.byName(ds).get
      val Pattern =
        s"curated/$ds/v${c.schemaVersion}/source=[a-z_-]+/snapshot=$Snapshot/run=$token/part-j[123]-r-\\d{5}\\.jsonl".r
      assert(Pattern.matches(f), s"path off contract: $f")
      assert(
        java.nio.file.FileSystems.getDefault
          .getPathMatcher("glob:" + c.fileGlob)
          .matches(Path.of(f).getFileName)
      )
    assert(
      !Files.exists(root.resolve("_staging")) || Files.list(root.resolve("_staging")).count() == 0
    )
  }

  test("every output line validates with the core validators and carries provenance") {
    def check[A: RecordContract](ds: String, prov: A => Provenance): Unit =
      val rs = parsed[A](runA, ds)
      assert(rs.nonEmpty, s"$ds is empty")
      rs.foreach { r =>
        val p = prov(r)
        assertEquals(p.runId, runA.manifest.runId)
        assertEquals(p.sourceSnapshot, Snapshot)
        assertEquals(p.codeVersion, HadoopVersion.Code)
        assert(p.sourceRecordId.nonEmpty)
      }
    check[WorkRecord]("normalized-works", _.provenance)
    check[AuthorMention]("author-mentions", _.provenance)
    check[PublicationTeam]("publication-teams", _.provenance)
    check[CoauthorPairCandidate]("coauthor-pairs", _.provenance)
    check[Venue]("venues", _.provenance)
    check[Institution]("institutions", _.provenance)
    check[Topic]("topics", _.provenance)
    check[MatchCandidate]("match-candidates", _.provenance)
    parsed[RejectRecord](runA, "rejects").foreach(r =>
      assertEquals(r.provenance.runId, runA.manifest.runId)
    )
  }

  test("record counts: 402 DBLP works read, accepted, no reject; Crossref and OpenAlex 150 each") {
    val t = runA.totals
    assertEquals(t("input.dblp"), 402L)
    assertEquals(t("normalized.dblp"), 402L)
    assertEquals(t("accepted.dblp"), 402L)
    assertEquals(t("accepted.crossref"), 150L)
    assertEquals(t("accepted.openalex"), 150L)
    assertEquals(t.getOrElse("duplicate.normalized-works", 0L), 0L)
    assertEquals(t.getOrElse("conflict.normalized-works", 0L), 0L)
    assertEquals(t.getOrElse(Ctr.MissingKey, 0L), 0L)
    assertEquals(t.getOrElse(Ctr.SchemaFailure, 0L), 0L)
    assertEquals(t.getOrElse(Ctr.OversizeTeam, 0L), 0L)
    assertEquals(t.getOrElse(Ctr.OversizeBlock, 0L), 0L)
    assertEquals(t.getOrElse(Ctr.Rejected, 0L), 0L)
    val works = parsed[WorkRecord](runA, "normalized-works")
    assertEquals(
      works.groupBy(_.source.wire).view.mapValues(_.size).toMap,
      Map("dblp" -> 402, "crossref" -> 150, "openalex" -> 150)
    )
    assertEquals(works.map(_.workId).distinct.size, 702)
    assertEquals(t(Ctr.Works), 702L)
    val mentions = parsed[AuthorMention](runA, "author-mentions")
    assertEquals(mentions.size, works.map(_.authors.size).sum)
    assertEquals(t(Ctr.Mentions), mentions.size.toLong)
    assertEquals(mentions.map(_.mentionId).distinct.size, mentions.size)
  }

  test("pair total equals the sum of n(n-1)/2 over the teams, and the largest team is 33") {
    val teams = parsed[PublicationTeam](runA, "publication-teams")
    val expected = teams.map(t => Pairs.expansionCount(t.teamSize)).sum
    val pairs = parsed[CoauthorPairCandidate](runA, "coauthor-pairs")
    assertEquals(pairs.size.toLong, expected)
    assertEquals(runA.totals(Ctr.Pairs), expected)
    assertEquals(pairs.map(p => (p.mentionA, p.mentionB)).distinct.size, pairs.size)
    val byWork = pairs.groupBy(_.workId).view.mapValues(_.size).toMap
    teams
      .filter(_.teamSize > 1)
      .foreach(t =>
        assertEquals(byWork(t.workId).toLong, Pairs.expansionCount(t.teamSize), t.workId)
      )
    assertEquals(runA.stats.maxTeamSize, teams.map(_.teamSize).max)
    assertEquals(teams.filter(_.provenance.sourceDataset == "dblp").map(_.teamSize).max, 33)
    assertEquals(runA.stats.largestPairExpansion, Pairs.expansionCount(runA.stats.maxTeamSize))
    assertEquals(teams.size, runA.totals(Ctr.Teams).toInt)
  }

  test("match candidates equal an independent recount of the three blocking rules") {
    val works = parsed[WorkRecord](runA, "normalized-works")
    val mentions = parsed[AuthorMention](runA, "author-mentions")
    val cands = parsed[MatchCandidate](runA, "match-candidates")
    val byType = cands.groupBy(_.blockingKeyType).view.mapValues(_.size).toMap

    val doiPairs = works
      .flatMap(w => w.doi.map(_ -> w.workId))
      .groupBy(_._1)
      .values
      .map(_.size)
      .map(n => n * (n - 1) / 2)
      .sum
    assertEquals(byType.getOrElse("exact-doi", 0), doiPairs)
    assert(doiPairs >= 150, "150 DOIs are shared between DBLP, Crossref and OpenAlex")

    val orcidMentions = mentions.count(_.orcid.isDefined)
    assertEquals(byType.getOrElse("exact-orcid", 0), orcidMentions)
    val registry = lines(OrcidIds).toSet
    val reg = cands.filter(_.blockingKeyType == "exact-orcid")
    assertEquals(
      reg.count(_.exactIdentifierEvidence("orcid_registry") == "true"),
      mentions.count(m => m.orcid.exists(registry.contains))
    )

    val nameBlocks = mentions
      .flatMap(m => TextNorm.nameBlockKey(m.normalizedName).map(_ -> m))
      .groupBy(_._1)
      .values
      .map(_.map(_._2))
    val namePairs = nameBlocks.map { ms =>
      (for i <- ms.indices; j <- (i + 1) until ms.size if ms(i).workId != ms(j).workId yield 1).size
    }.sum
    assertEquals(byType.getOrElse("name-block", 0), namePairs)
    assertEquals(cands.map(_.candidateId).distinct.size, cands.size)
    assertEquals(runA.totals(Ctr.Candidates), cands.size.toLong)
    assertEquals(runA.stats.largestBlock("name-block"), nameBlocks.map(_.size).filter(_ >= 2).max)
  }

  test("run manifest is at its contract path, valid, and the run ID is derived from it") {
    val dir = DatasetContracts.runManifests
      .directory(root.toString, Map("run" -> runA.runToken))
      .toOption
      .get
    val m = Codec
      .parse[RunManifest](Files.readString(Path.of(dir, "manifest.json")))
      .fold(e => fail(e.toString), identity)
    assertEquals(m, runA.manifest)
    assertEquals(RunId.of(m.codeVersion, m.configHash, m.nonce, m.inputs), Right(m.runId))
    assertEquals(
      m.inputs.map(_.dataset).toSet,
      Set("dblp", "crossref", "openalex", "openalex-authors", "orcid")
    )
    assertEquals(m.configHash, cfg.configHash)
    assert(Files.exists(Path.of(dir, "counters.json")))
    val counters = ujson.read(Files.readString(Path.of(dir, "counters.json")))
    assertEquals(counters("runId").str, m.runId)
    assertEquals(counters("jobs")("normalize")("input.dblp").num.toLong, 402L)
  }

  test("rerun with the same manifest rewrites the same paths with the same bytes") {
    val before = runA.files.view
      .mapValues(fs => fs.map(f => f -> Files.readString(Path.of(runA.root, f))))
      .toMap
    val again = go("nonce-A")
    assertEquals(again.manifest.runId, runA.manifest.runId)
    assertEquals(again.files, runA.files)
    val after = again.files.view
      .mapValues(fs => fs.map(f => f -> Files.readString(Path.of(again.root, f))))
      .toMap
    assertEquals(after, before)
  }

  test(
    "rerun equivalence (N1): a different nonce gives a new run ID and logically equivalent output"
  ) {
    assertNotEquals(runB.manifest.runId, runA.manifest.runId)
    assertEquals(runB.files.keySet, runA.files.keySet)
    for ds <- runA.files.keys.toList.sorted do
      val fam = family(ds)
      def logical(r: PipelineResult) =
        datasetLines(r, ds)
          .map(l =>
            DeterminismContract.logicalFormOfLine(fam, l).fold(e => fail(e.toString), identity)
          )
          .sorted
      assertEquals(logical(runB), logical(runA), ds)
      // the raw lines do differ, by the run ID in provenance
      assertNotEquals(datasetLines(runB, ds).sorted, datasetLines(runA, ds).sorted, ds)
    val wa = parsed[WorkRecord](runA, "normalized-works").sortBy(_.workId)
    val wb = parsed[WorkRecord](runB, "normalized-works").sortBy(_.workId)
    assertEquals(wa.map(_.workId), wb.map(_.workId))
    assert(wa.zip(wb).forall((x, y) => DeterminismContract.logicallyEquivalent(x, y)))
    assertEquals(runB.totals - Ctr.Accepted, runA.totals - Ctr.Accepted)
  }

  test("a tiny max-team-size and max-block-size turn into counters and rejects, not lost records") {
    val tinyRoot = tmp.resolve("tiny")
    val c = ConfigLoader
      .load(
        Map.empty,
        Map(
          "scholarchain.pipeline.data-root" -> tinyRoot.toString,
          "scholarchain.pipeline.max-team-size" -> "10",
          "scholarchain.pipeline.max-block-size" -> "6"
        )
      )
      .fold(e => fail(e.toString), identity)
    val r = Pipeline
      .run(
        localConf(tmp),
        c,
        args("tiny").copy(crossref = None, openAlexWorks = None, openAlexAuthors = None)
      )
      .fold(m => fail(m), identity)
    val t = r.totals
    val teams = parsed[PublicationTeam](r, "publication-teams")
    val over = teams.filter(_.teamSize > 10)
    assert(over.nonEmpty)
    assertEquals(t(Ctr.OversizeTeam), over.size.toLong)
    assertEquals(t(Ctr.PairsSuppressed), over.map(x => Pairs.expansionCount(x.teamSize)).sum)
    assertEquals(
      parsed[CoauthorPairCandidate](r, "coauthor-pairs").size.toLong,
      teams.filter(_.teamSize <= 10).map(x => Pairs.expansionCount(x.teamSize)).sum
    )
    val rj = parsed[RejectRecord](r, "rejects")
    assertEquals(rj.count(_.reasonCode == Reason.OversizeTeam), over.size)
    assertEquals(rj.count(_.reasonCode == Reason.OversizeBlock).toLong, t(Ctr.OversizeBlock))
    assertEquals(t(Ctr.Rejected), rj.size.toLong)
    assert(t(Ctr.OversizeBlock) > 0, "6 is below some name blocks of the sample")
    assert(parsed[MatchCandidate](r, "match-candidates").forall(_.candidateBlockSize <= 6))
  }
end PipelineSuite
