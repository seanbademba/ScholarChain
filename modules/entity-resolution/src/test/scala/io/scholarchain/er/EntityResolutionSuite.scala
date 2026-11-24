package io.scholarchain.er

import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*

import io.scholarchain.core.*
import TestSupport.*

/** End-to-end runs over the committed fixture: a small, contract-valid subset of the real Phase 4
  * Hadoop sample output (see FIXTURE.md in the test resources).
  */
class EntityResolutionSuite extends munit.FunSuite:

  private def run(
      out: Path,
      nonce: String = "t1",
      at: Option[String] = None,
      cfg: LoadedConfig = loadedConfig
  ) =
    EntityResolution.run(args(out, nonce, at), cfg)

  private def dirOf(out: Path, c: DatasetContract, r: ErRunResult) =
    ErIo.outputDir(out, c, r.outputToken).toOption.get

  private lazy val out1 = tempDir("er-t1-")
  private lazy val first = run(out1).fold(e => fail(e), identity)

  test("the fixture run succeeds and decides every candidate exactly once") {
    assertEquals(first.decisions.size, first.inputs.candidates.size)
    assertEquals(
      first.decisions.map(d => (d.sourceId, d.targetId)).distinct.size,
      first.decisions.size
    )
    val outcomes = first.decisions.map(_.decision).toSet
    assert(outcomes.contains(MatchOutcome.Accepted))
    assert(
      outcomes.contains(MatchOutcome.Conflict),
      "homonym blocks with different ORCIDs give conflicts"
    )
    assert(outcomes.contains(MatchOutcome.Unresolved))
  }

  test("the fixture covers exact-orcid, exact-doi, homonym and oversized blocks") {
    val c = first.inputs.candidates
    assert(c.exists(_.blockingKeyType == BlockingKeyTypes.ExactOrcid))
    assert(c.exists(_.blockingKeyType == BlockingKeyTypes.ExactDoi))
    assert(c.exists(_.candidateBlockSize == 236), "oversized-looking block")
    val homonyms =
      Evaluation.silverPairs(first.inputs).filter(_.category == "orcid-differ-same-name")
    assert(homonyms.nonEmpty)
  }

  test("every emitted decision passes validateAgainst the persisted ER manifest") {
    first.decisions.foreach(d =>
      assertEquals(MatchDecision.validateAgainst(d, first.manifest), Nil)
    )
    assertEquals(first.decisions.map(_.runId).toSet, Set(first.manifest.runId))
    assertEquals(first.decisions.map(_.decidedAt).toSet, Set(first.manifest.createdAt))
    assertEquals(first.manifest.stage, "entity-resolution")
  }

  test("createdAt defaults to the input Hadoop manifest's createdAt and is never the wall clock") {
    assertEquals(first.manifest.createdAt, "2026-11-24T00:00:00Z")
    val explicit =
      run(tempDir("er-at-"), "t-at", Some("2027-02-03T04:05:06Z")).fold(e => fail(e), identity)
    assertEquals(explicit.manifest.createdAt, "2027-02-03T04:05:06Z")
    assertEquals(explicit.decisions.map(_.decidedAt).toSet, Set("2027-02-03T04:05:06Z"))
  }

  test("a wall-clock decidedAt is rejected by validateAgainst") {
    val d = first.decisions.head
    val bad = d.copy(decidedAt = "2030-01-01T12:34:56Z")
    assert(MatchDecision.validateAgainst(bad, first.manifest).exists(_.code == "decided.at"))
    val wrongRun = d.copy(runId = RunId0)
    assert(MatchDecision.validateAgainst(wrongRun, first.manifest).nonEmpty)
    // forRun builds from the manifest, so it cannot be given a clock.
    val built = MatchDecision.forRun(
      first.manifest,
      d.sourceId,
      d.targetId,
      d.features,
      d.rulesFired,
      d.decision,
      d.confidence,
      d.reasonCodes,
      d.policyVersion,
      d.modelVersion,
      d.provenance
    )
    assertEquals(built.map(_.decidedAt), Right(first.manifest.createdAt))
  }

  test(
    "outputs follow the dataset contracts, partition run=<token>, and parse with the core validators"
  ) {
    val dec = dirOf(out1, DatasetContracts.matchDecisions, first)
    val res = dirOf(out1, DatasetContracts.canonicalResearchers, first)
    val aut = dirOf(out1, DatasetContracts.authorships, first)
    assert(dec.toString.endsWith(s"curated/match-decisions/v1/run=${first.outputToken}"))
    val decisions = Codec
      .parseLines[MatchDecision](ErIo.readLines(dec).mkString("\n"))
      .fold(es => fail(es.mkString), identity)
    val researchers = Codec
      .parseLines[CanonicalResearcher](ErIo.readLines(res).mkString("\n"))
      .fold(es => fail(es.mkString), identity)
    val authorships = Codec
      .parseLines[AuthorshipRecord](ErIo.readLines(aut).mkString("\n"))
      .fold(es => fail(es.mkString), identity)
    assertEquals(decisions.size, first.decisions.size)
    assertEquals(researchers.size, first.researchers.size)
    assertEquals(authorships.size, first.inputs.mentions.size)
    // Uniqueness keys of the contracts.
    assertEquals(
      decisions.map(d => (d.sourceId, d.targetId, d.policyVersion)).distinct.size,
      decisions.size
    )
    assertEquals(researchers.map(_.researcherId).distinct.size, researchers.size)
    assertEquals(authorships.map(a => (a.workId, a.mentionId)).distinct.size, authorships.size)
    assertEquals(DatasetContracts.matchDecisions.producer, "entityResolution")
  }

  test(
    "markers: dataset _SUCCESS in each run directory and the run-level _SUCCESS, manifest persisted"
  ) {
    List(
      DatasetContracts.matchDecisions,
      DatasetContracts.canonicalResearchers,
      DatasetContracts.authorships
    ).foreach { c =>
      assert(Files.isRegularFile(dirOf(out1, c, first).resolve("_SUCCESS")), c.name)
    }
    val man = ErIo.manifestDir(out1, first.outputToken)
    assert(Files.isRegularFile(man.resolve("_SUCCESS")))
    val persisted =
      Codec.read[RunManifest](EntityResolution.readText(man.resolve("manifest.json"))).toOption.get
    assertEquals(persisted, first.manifest)
    // The persisted manifest is readable by the same discipline a downstream reader uses.
    assert(ErIo.readRunManifest(out1, first.outputToken).isRight)
  }

  test("readers require the run-level and dataset _SUCCESS markers") {
    val copy = tempDir("er-fx-")
    def cp(from: Path): Unit =
      val s = Files.walk(from)
      try
        s.iterator.asScala.foreach(p =>
          Files.copy(
            p,
            copy.resolve(from.relativize(p).toString),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING
          )
        )
      finally s.close()
    cp(fixtureRoot)
    val a = ErArgs(copy.toString, FixtureToken, tempDir("er-o-").toString)
    assert(EntityResolution.run(a, loadedConfig).isRight)
    val runMarker = ErIo.manifestDir(copy, FixtureToken).resolve("_SUCCESS")
    Files.delete(runMarker)
    val noRun = EntityResolution.run(a, loadedConfig)
    assert(noRun.left.exists(_.contains("_SUCCESS")), noRun.toString)
    Files.write(runMarker, Array.emptyByteArray)
    val dsMarker = Files
      .walk(copy)
      .iterator
      .asScala
      .find(p => p.getFileName.toString == "_SUCCESS" && p.toString.contains("match-candidates"))
      .get
    Files.delete(dsMarker)
    val noDs = EntityResolution.run(a, loadedConfig)
    assert(noDs.left.exists(_.contains("_SUCCESS")), noDs.toString)
  }

  test("a rerun with the same run ID clears stale parts and markers first (R1/R2)") {
    val out = tempDir("er-stale-")
    val r = run(out, "stale").fold(e => fail(e), identity)
    val dec = dirOf(out, DatasetContracts.matchDecisions, r)
    val stale = dec.resolve("part-00009.jsonl")
    Files.write(stale, "{\"stale\":true}\n".getBytes)
    val again = run(out, "stale").fold(e => fail(e), identity)
    assertEquals(again.manifest.runId, r.manifest.runId)
    assert(!Files.exists(stale))
    assertEquals(ErIo.readLines(dec).size, r.decisions.size)
    assert(Files.exists(ErIo.manifestDir(out, r.outputToken).resolve("_SUCCESS")))
  }

  test("rerun equivalence: two nonces give logically equivalent outputs (DeterminismContract)") {
    val b = run(tempDir("er-t2-"), "t2").fold(e => fail(e), identity)
    assertNotEquals(b.manifest.runId, first.manifest.runId)
    def logical[A](family: SchemaFamily, xs: Vector[A])(using RecordContract[A]) =
      xs.map(x => DeterminismContract.logicalFormOfLine(family.name, Codec.write(x)).toOption.get)
    assertEquals(
      logical(SchemaVersions.MatchDecision, b.decisions),
      logical(SchemaVersions.MatchDecision, first.decisions)
    )
    assertEquals(
      logical(SchemaVersions.CanonicalResearcher, b.researchers),
      logical(SchemaVersions.CanonicalResearcher, first.researchers)
    )
    assertEquals(
      logical(SchemaVersions.Authorship, b.authorships),
      logical(SchemaVersions.Authorship, first.authorships)
    )
    // The raw bytes do differ (run IDs), so the equivalence is not trivial.
    assertNotEquals(Codec.write(b.decisions.head), Codec.write(first.decisions.head))
    // Same nonce: byte-identical.
    val c = run(tempDir("er-t3-"), "t1").fold(e => fail(e), identity)
    assertEquals(c.decisions.map(Codec.write(_)), first.decisions.map(Codec.write(_)))
  }

  test(
    "clusters: one ORCID at most, unique researcher IDs, every mention has exactly one authorship"
  ) {
    first.clusters.clusters.foreach(c => assert(c.orcid.size <= 1))
    val orcids = first.researchers.flatMap(_.orcid)
    assertEquals(orcids.distinct.size, orcids.size)
    first.researchers.foreach { r =>
      r.orcid match
        case Some(o) => assertEquals(r.researcherId, s"researcher:orcid:$o")
        case None => assert(r.researcherId.startsWith("researcher:sc:v1:"))
      assertEquals(CanonicalResearcher.validate(r), Nil)
    }
    assertEquals(first.researchers.map(_.mentionCount).sum, first.inputs.mentions.size.toLong)
    assertEquals(
      first.authorships.map(_.mentionId).toSet,
      first.inputs.mentions.map(_.mentionId).toSet
    )
    val rids = first.researchers.map(_.researcherId).toSet
    first.authorships.foreach { a =>
      assert(rids.contains(a.researcherId))
      assertEquals(AuthorshipRecord.validate(a), Nil)
    }
    // A researcher's ORCID matches the ORCIDs on all its mentions.
    val byMention = first.inputs.mentions.map(m => m.mentionId -> m).toMap
    val ridOf = first.authorships.map(a => a.mentionId -> a.researcherId).toMap
    first.inputs.mentions.flatMap(m => m.orcid.map(o => (m, o))).foreach { (m, o) =>
      assertEquals(ridOf(m.mentionId), s"researcher:orcid:$o")
    }
    assert(byMention.nonEmpty)
  }

  test("sc researcher IDs use the smallest mention ID as the cluster key") {
    first.clusters.clusters.filter(_.orcid.isEmpty).foreach { c =>
      val expected = ResearcherId.scholarChain(c.members.min(using PairOrder.ordering)).toOption.get
      val ridOfFirst = first.authorships.find(_.mentionId == c.members.head).get.researcherId
      assertEquals(ridOfFirst, expected)
    }
  }

  test(
    "no decision merges two different ORCIDs: every accepted pair of ORCID-bearing mentions agrees"
  ) {
    val m = first.inputs.mentions.map(x => x.mentionId -> x.orcid).toMap
    first.decisions
      .filter(d =>
        d.decision == MatchOutcome.Accepted && m.contains(d.sourceId) && m.contains(d.targetId)
      )
      .foreach { d =>
        for a <- m(d.sourceId); b <- m(d.targetId) do assertEquals(a, b)
      }
  }

  test("the only adjudicator is offline: decisions that used it abstained") {
    val used = first.decisions.filter(_.modelVersion.isDefined)
    assert(used.nonEmpty)
    used.foreach { d =>
      assertEquals(d.modelVersion, Some("offline-abstain/v1"))
      assertEquals(d.decision, MatchOutcome.Unresolved)
      assert(d.reasonCodes.contains("llm_abstained"))
      assert(d.rulesFired.contains("adjudication:er-adjudication/v1"))
    }
    assertEquals(first.decisions.count(_.reasonCodes.contains("llm_accepted")), 0)
  }

  test("large blocks are bounded by er.max-candidates-per-record and reported") {
    val cfg = withEr(loadedConfig, _.copy(maxCandidatesPerRecord = 3))
    val r = run(tempDir("er-cap-"), "cap", cfg = cfg).fold(e => fail(e), identity)
    val big = r.resolved.blocks.find(_.blockSize == 236).get
    assertEquals(big.blockingKey, "rijke|m")
    assert(big.pairs > 0 && big.capped <= big.pairs)
    val capped = r.decisions.filter(_.reasonCodes.contains("candidate_cap_exceeded"))
    capped.foreach(d => assertEquals(d.decision, MatchOutcome.Unresolved))
    assertEquals(capped.size, r.resolved.blocks.map(_.capped).sum)
    assertEquals(r.counters("cappedPairs").num.toInt, capped.size)
    assert(r.counters("largestBlocks").arr.head("blockSize").num.toInt == 236)
  }

  test("thresholds from the loaded config reach the decisions") {
    val strict = withEr(loadedConfig, _.copy(acceptThreshold = 0.999, rejectThreshold = 0.5))
    val r = run(tempDir("er-thr-"), "thr", cfg = strict).fold(e => fail(e), identity)
    assertEquals(r.policy.acceptThreshold, 0.999)
    assert(r.decisions.forall(_.policyVersion == strict.config.er.policyVersion))
    val scoreAccepted = r.decisions.filter(d =>
      d.rulesFired.exists(_.startsWith("score:")) && d.decision == MatchOutcome.Accepted
    )
    scoreAccepted.foreach(d => assert(d.confidence >= 0.999))
  }

  test("the CLI argument parser") {
    val ok = Main.parse(
      List(
        "--input-root",
        "/a",
        "--input-run",
        "v1-x",
        "--output-root",
        "/b",
        "--nonce",
        "n",
        "--evaluation-out",
        "/e",
        "--policy-file",
        "/p.conf",
        "--review-queue-out",
        "/q.csv",
        "--gold-labels",
        "/g.csv"
      )
    )
    assertEquals(
      ok,
      Right(
        CliOptions(
          ErArgs("/a", "v1-x", "/b", "n", None, Some("/p.conf")),
          Some("/e"),
          Some("/q.csv"),
          Some("/g.csv")
        )
      )
    )
    assert(Main.parse(List("--input-root", "/a")).isLeft)
    assert(Main.parse(List("--bogus")).isLeft)
  }

class EvaluationSuite extends munit.FunSuite:

  private lazy val res =
    EntityResolution.run(args(tempDir("er-ev-")), loadedConfig).fold(e => fail(e), identity)

  test("silver labels come only from ORCID evidence and are labeled as silver") {
    val silver = Evaluation.silverPairs(res.inputs)
    assert(silver.exists(_.label) && silver.exists(!_.label))
    val orcids = res.inputs.mentions.map(m => m.mentionId -> m.orcid).toMap
    silver.foreach { p =>
      assertEquals(orcids(p.left).isDefined && orcids(p.right).isDefined, true)
      assertEquals(p.label, orcids(p.left) == orcids(p.right))
    }
    assert(Evaluation.LabelNote.contains("SILVER"))
    assert(Evaluation.LabelNote.contains("PENDING"))
  }

  test("the held-out evaluation hides ORCID: no ORCID feature, no conflict outcome") {
    val masked =
      Resolver.decideAll(res.inputs, res.policy, OfflineAbstainAdjudicator, useOrcid = false)
    masked.decisions.foreach { d =>
      assert(d.features.keys.forall(!_.contains("orcid")), d.features.keys.toString)
      assertNotEquals(d.outcome, MatchOutcome.Conflict)
      assert(!d.reasons.contains("exact_orcid_match"))
    }
    assert(
      !masked.decisions.exists(_.candidate.kind == MatchCandidateKind.MentionToExternalResearcher)
    )
  }

  test("confusion metrics: formulas and the report content") {
    val c = Confusion(8, 1, 1, 0, 1, 7, 2, 0)
    assertEquals(c.total, 20)
    assertEquals(c.precision, Some(8.0 / 9.0))
    assertEquals(c.recall, Some(0.8))
    assertEquals(c.recallOnDecided, Some(8.0 / 9.0))
    assertEquals(c.abstentionRate, 3.0 / 20.0)
    assertEqualsDouble(c.f1.get, 2 * (8.0 / 9.0) * 0.8 / (8.0 / 9.0 + 0.8), 1e-12)
    assertEquals(c.falsePositiveRate, Some(1.0 / 10.0))
    // Nothing accepted: precision and F1 are UNDEFINED, not 0.
    val none = Confusion(0, 3, 0, 0, 0, 5, 0, 0)
    assertEquals(none.precision, None)
    assertEquals(none.f1, None)
    assertEquals(none.recall, Some(0.0))
    val r = Evaluation.evaluate(res.inputs, res.policy, OfflineAbstainAdjudicator)
    assert(r.report.contains("SILVER labels"))
    assert(r.report.contains("False positives (accepted, true non-match)"))
    assertEquals(r.heldOut.total, r.silver.size)
    // ORCID visible: the decisive evidence equals the label, so it is perfect and not a quality estimate.
    assertEquals(r.orcidVisible.posAccepted, r.silver.count(_.label))
    assertEquals(r.orcidVisible.negConflict, r.silver.count(!_.label))
  }
