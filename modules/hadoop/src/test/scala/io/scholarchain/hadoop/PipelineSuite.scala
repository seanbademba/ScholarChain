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

  test("counters.json stats from reducer aggregates equal the previous driver-side values") {
    val s = runA.stats
    val t = runA.totals
    assertEquals(t(Ctr.Works), 702L)
    assertEquals(t(Ctr.Mentions), 3624L)
    assertEquals(s.recordCounts("publication-teams"), 702L)
    assertEquals(s.recordCounts("coauthor-pairs"), 11488L)
    assertEquals(s.recordCounts("match-candidates"), 64039L)
    assertEquals(t("candidates.exact-doi"), 450L)
    assertEquals(t("candidates.exact-orcid"), 2013L)
    assertEquals(t("candidates.name-block"), 61576L)
    assertEquals(s.maxTeamSize, 33)
    assertEquals(s.largestPairExpansion, 528L)
    assertEquals(s.largestBlock, Map("exact-doi" -> 3, "exact-orcid" -> 179, "name-block" -> 236))
    assertEquals(s.recordCounts.getOrElse("rejects", 0L), 0L)
    // independent recount from the files: the stats equal the line counts of every dataset
    assertEquals(
      s.recordCounts,
      runA.files.map((ds, fs) => ds -> fs.map(f => lines(Path.of(runA.root, f)).size.toLong).sum)
    )
    // the driver wrote the same numbers to counters.json
    val dir = DatasetContracts.runManifests
      .directory(root.toString, Map("run" -> runA.runToken))
      .toOption
      .get
    val j = ujson.read(Files.readString(Path.of(dir, "counters.json")))("stats")
    assertEquals(j("maxTeamSize").num.toInt, 33)
    assertEquals(j("largestPairExpansion").num.toLong, 528L)
    assertEquals(j("recordCounts")("match-candidates").num.toLong, 64039L)
    assertEquals(j("largestBlock")("name-block").num.toInt, 236)
  }

  private def partFilesUnder(dir: Path): Set[String] =
    val s = Files.walk(dir)
    try
      s.iterator.asScala
        .filter(f => Files.isRegularFile(f) && f.getFileName.toString.startsWith("part-"))
        .map(f => dir.relativize(f).toString)
        .toSet
    finally s.close()

  private def runDirs(r: PipelineResult): Set[Path] =
    r.files.values.flatten.map(f => Path.of(r.root, f).getParent).toSet

  test("rerun with the same nonce and a different reducer count leaves no stale parts (M2)") {
    val rr = tmp.resolve("rerun")
    val c = ConfigLoader
      .load(Map.empty, Map("scholarchain.pipeline.data-root" -> rr.toString))
      .fold(e => fail(e.toString), identity)
    def runWith(n: Int) =
      Pipeline
        .run(localConf(tmp), c, args("nonce-R").copy(reducers = Some(n)))
        .fold(m => fail(m), identity)
    val first = runWith(3)
    val partsAfter3 = partFilesUnder(rr)
    val second = runWith(1)
    val partsAfter1 = partFilesUnder(rr)
    // no stale part: every part on disk is a file of the second run, and fewer files exist
    assertEquals(partsAfter1, second.files.values.flatten.toSet)
    assert(partsAfter1.size < partsAfter3.size)
    assertEquals(partsAfter3, first.files.values.flatten.toSet)
    for d <- runDirs(second) do assert(Files.exists(d.resolve("_SUCCESS")), s"no marker in $d")
    val glob = java.nio.file.FileSystems.getDefault.getPathMatcher("glob:part-*.jsonl")
    assert(!glob.matches(Path.of("_SUCCESS")))
    val reran = second.files.keys.map(ds => ds -> datasetLines(second, ds).sorted).toMap
    // a fresh run in an emptied root equals the rerun
    val del = Files.walk(rr)
    try del.sorted(java.util.Comparator.reverseOrder[Path]()).forEach(p => Files.delete(p))
    finally del.close()
    val fresh = runWith(1)
    assertEquals(fresh.manifest.runId, second.manifest.runId)
    assertEquals(fresh.files.keys.map(ds => ds -> datasetLines(fresh, ds).sorted).toMap, reran)
    assertEquals(fresh.stats, second.stats)
  }

  private def successFiles(dir: Path): Set[String] =
    val s = Files.walk(dir)
    try
      s.iterator.asScala
        .filter(f => Files.isRegularFile(f) && f.getFileName.toString == "_SUCCESS")
        .map(f => dir.relativize(f).toString)
        .toSet
    finally s.close()

  private def cfgAt(r: Path): LoadedConfig =
    ConfigLoader
      .load(Map.empty, Map("scholarchain.pipeline.data-root" -> r.toString))
      .fold(e => fail(e.toString), identity)

  test("the raw record cap counts rejected occurrences and separately read ORCID lines") {
    val source = tmp.resolve("phase11-duplicate-rejects")
    Files.createDirectories(source)
    val invalid = "<article key=\"conf/fixture/same\"><author>Fixture</author></article>"
    Files.writeString(source.resolve("a.xml"), "<dblp>" + invalid + "</dblp>")
    Files.writeString(source.resolve("b.xml"), "<dblp>" + invalid + "</dblp>")
    val orcid = tmp.resolve("phase11-invalid-orcid.txt")
    Files.writeString(orcid, "invalid\n")

    def run(limit: Int, output: Path): Either[String, PipelineResult] =
      val config = ConfigLoader
        .load(
          Map.empty,
          Map(
            "scholarchain.pipeline.data-root" -> output.toString,
            "scholarchain.pipeline.max-input-records" -> limit.toString
          )
        )
        .fold(e => fail(e.toString), identity)
      Pipeline.run(
        localConf(tmp),
        config,
        PipelineArgs(
          dblp = Some(source.toString),
          orcidIds = Some(orcid.toString),
          snapshot = Snapshot,
          reducers = Some(1),
          createdAt = Some("2026-11-24T00:00:00Z")
        )
      )

    val atLimit = run(3, tmp.resolve("phase11-limit-ok")).fold(m => fail(m), identity)
    val rejects = parsed[RejectRecord](atLimit, "rejects")
    assertEquals(rejects.count(_.reasonCode == Reason.MissingTitle), 2)
    assertEquals(rejects.count(_.reasonCode == Reason.InvalidOrcid), 1)
    assertEquals(atLimit.totals(Ctr.Rejected), rejects.size.toLong)
    assertEquals(atLimit.stats.recordCounts("rejects"), rejects.size.toLong)
    val output = tmp.resolve("phase11-limit-failed")
    assert(run(2, output).left.toOption.exists(_.contains("pipeline.max-input-records")))
    assertEquals(successFiles(output), Set.empty[String])
  }

  test("R1: markers appear only after the last job; a failure after job 1 leaves none") {
    val rr = tmp.resolve("r1")
    val c = cfgAt(rr)
    val run = () => Pipeline.run(localConf(tmp), c, args("nonce-R1"))
    val failed = Pipeline.run(
      localConf(tmp),
      c,
      args("nonce-R1"),
      name => if name == "normalize" then Some("injected failure") else None
    )
    assertEquals(failed, Left("injected failure"))
    assert(Files.exists(rr), "job 1 parts were promoted")
    // job committers' own _SUCCESS inside _staging is not a dataset marker
    assertEquals(successFiles(rr).filterNot(_.startsWith("_staging")), Set.empty[String])
    val ok = run().fold(m => fail(m), identity)
    val manifestMarker = Path.of(
      DatasetContracts.runManifests.directory(rr.toString, Map("run" -> ok.runToken)).toOption.get,
      "_SUCCESS"
    )
    assert(Files.exists(manifestMarker), "run-level marker")
    for d <- runDirs(ok) do assert(Files.exists(d.resolve("_SUCCESS")), s"no marker in $d")
    assertEquals(successFiles(rr).filterNot(_.startsWith("_staging")).size, runDirs(ok).size + 1)
    // the shared rejects directory, if written, is marked too (runDirs covers every dataset)
  }

  test(
    "R2: a rerun of the same token removes stale outputs in dirs outside the plan; others stay"
  ) {
    val rr = tmp.resolve("r2")
    val c = cfgAt(rr)
    val first = Pipeline.run(localConf(tmp), c, args("nonce-R2")).fold(m => fail(m), identity)
    val tok = first.runToken
    val before = first.files.keys.map(ds => ds -> datasetLines(first, ds).sorted).toMap
    val partsBefore = partFilesUnder(rr)
    def planted(ds: DatasetContract, source: String, snap: String, run: String): Path =
      rr.resolve(
        s"${ds.zone}/${ds.name}/v${ds.schemaVersion}/source=$source/snapshot=$snap/run=$run"
      )
    val staleA = planted(DatasetContracts.venues, "extra-src", "2020-01-01", tok)
    val staleB = planted(DatasetContracts.matchCandidates, "dblp", "2019-05-05", tok)
    val otherRun = planted(DatasetContracts.venues, "extra-src", "2020-01-01", "run-other")
    for d <- List(staleA, staleB, otherRun) do
      Files.createDirectories(d)
      Files.writeString(d.resolve("part-j1-r-00009.jsonl"), "stale\n")
      Files.writeString(d.resolve("_SUCCESS"), "")
    val second = Pipeline.run(localConf(tmp), c, args("nonce-R2")).fold(m => fail(m), identity)
    assertEquals(second.runToken, tok)
    for d <- List(staleA, staleB) do
      assert(!Files.exists(d.resolve("part-j1-r-00009.jsonl")), s"stale part left in $d")
      assert(!Files.exists(d.resolve("_SUCCESS")), s"stale marker left in $d")
    assert(Files.exists(otherRun.resolve("part-j1-r-00009.jsonl")), "other run untouched")
    assert(Files.exists(otherRun.resolve("_SUCCESS")), "other run marker untouched")
    // every remaining output equals a fresh run
    val reran = second.files.keys.map(ds => ds -> datasetLines(second, ds).sorted).toMap
    assertEquals(reran, before)
    assertEquals(
      partFilesUnder(rr).filterNot(f => f.contains("run=run-other") || f.contains("extra-src")),
      partsBefore
    )
  }

  test("a promote interrupted before the marker leaves no _SUCCESS (M2)") {
    val work = tempDir("promote")
    val fs = org.apache.hadoop.fs.FileSystem.getLocal(localConf(tmp))
    val staging = new org.apache.hadoop.fs.Path(work.resolve("_staging/t/j1").toUri)
    val root = new org.apache.hadoop.fs.Path(work.resolve("root").toUri)
    val rel = "curated/rejects/v1/source=dblp/snapshot=s/run=t"
    val staged = work.resolve(s"_staging/t/j1/$rel")
    Files.createDirectories(staged)
    Files.writeString(staged.resolve("part-j1-r-00000.jsonl"), "{}\n")
    val dest = work.resolve(s"root/$rel")
    Files.createDirectories(dest)
    Files.writeString(dest.resolve("_SUCCESS"), "")
    Files.writeString(dest.resolve("part-j1-r-00007.jsonl"), "stale\n")
    Files.writeString(dest.resolve("part-j2-r-00000.jsonl"), "other job\n")
    val plan = Pipeline.planPromotion(fs, staging, root)
    Pipeline.clearRunDirs(fs, "j1", plan)
    // interrupted here: the marker of the earlier run is gone, the other job's part stays
    assert(!Files.exists(dest.resolve("_SUCCESS")))
    assert(!Files.exists(dest.resolve("part-j1-r-00007.jsonl")))
    assert(Files.exists(dest.resolve("part-j2-r-00000.jsonl")))
    Pipeline.movePromotion(fs, plan)
    assert(Files.exists(dest.resolve("part-j1-r-00000.jsonl")))
    assert(!Files.exists(dest.resolve("_SUCCESS")), "no marker until all parts are in place")
    Pipeline.markSuccess(fs, plan)
    assert(Files.exists(dest.resolve("_SUCCESS")))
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

  test("R6: every dataset the pipeline writes is in the stale-output cleanup list") {
    val rr = tmp.resolve("r6")
    val res = Pipeline
      .run(localConf(tmp), cfgAt(rr), args("nonce-R6"))
      .fold(m => fail(m), identity)
    val produced = Pipeline.Produced.map(_.name).toSet
    val known = DatasetContracts.all.map(_.name).toSet
    // dataset directories of every promoted part file under curated/ and manifests/
    val written = runDirs(res).map(_.getParent.getParent.getParent.getParent.getFileName.toString)
    assert(written.nonEmpty)
    assertEquals(written, res.files.keySet)
    assert(written.subsetOf(produced), s"not in cleanup list: ${written -- produced}")
    assert(produced.subsetOf(known), s"unknown to DatasetContracts: ${produced -- known}")
    // the run manifest dataset is cleaned by its own marker removal
    assert(Files.exists(Path.of(res.root, "manifests")), "manifests written")
  }
end PipelineSuite
