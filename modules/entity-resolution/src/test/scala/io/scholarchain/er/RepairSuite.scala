package io.scholarchain.er

import java.nio.file.Files

import scala.collection.immutable.SortedMap

import com.typesafe.config.ConfigFactory

import io.scholarchain.core.*
import TestSupport.*

/** Tests of the Phase 5 repair round: ORCID seeding (E1), the policy file (E2), the evaluation
  * report (E3, E4), the review queue and gold path, the adjudication cache, path metrics.
  */
class RepairSuite extends munit.FunSuite:

  private lazy val res =
    EntityResolution.run(args(tempDir("er-rp-"), "rp"), loadedConfig).fold(e => fail(e), identity)

  private def policyText: String =
    val s = scala.io.Source.fromResource("er-policy-v1.conf")
    try s.mkString
    finally s.close()

  private def parsePolicy(text: String) = PolicyFile.parse(ConfigFactory.parseString(text))

  // ---------------------------------------------------------------------------------------------
  // E1
  // ---------------------------------------------------------------------------------------------

  test("E1 end to end: A(ORCID X) and C(ORCID Y) never share a cluster through an ORCID-less B") {
    val co = Seq("Bo Li", "Cy Wu", "Di Xu")
    def side(k: String, orcid: Option[String]) =
      val m = mention(workId(k), 1, "Ana Lucic", orcid)
      val cs = co.zipWithIndex.map((n, i) => mention(workId(k), i + 2, n))
      (m, cs, team(workId(k), Some(2020), Some("venue:dblp:x"), m +: cs.toVector))
    val (a, ca, ta) = side("a", Some(OrcidA))
    val (b, cb, tb) = side("b", None)
    val (c, cc, tc) = side("c", Some(OrcidB))
    val inputs = ErInputs(
      Vector(nameCandidate(a, b), nameCandidate(b, c)),
      Vector(a, b, c) ++ ca ++ cb ++ cc,
      Vector(ta, tb, tc),
      Vector.empty
    )
    val decisions = decide(inputs).decisions
    // Two name-score accepts, and no exact-orcid anchor candidates at all.
    assertEquals(decisions.map(_.outcome), Vector.fill(2)(MatchOutcome.Accepted))
    assert(decisions.forall(_.rules.exists(_.startsWith("score:"))))
    val (clusters, finalDecisions) = EntityResolution.resolveClusters(inputs, decisions)
    assertEquals(finalDecisions.count(_.outcome == MatchOutcome.Conflict), 1)
    assertEquals(finalDecisions.count(_.outcome == MatchOutcome.Accepted), 1)
    assert(finalDecisions.exists(_.reasons.contains("transitive_orcid_conflict")))
    val byMention = inputs.mentions.map(m => m.mentionId -> m.orcid).toMap
    clusters.clusters.foreach(cl => assert(cl.members.flatMap(byMention).distinct.size <= 1))
    assert(
      !clusters.clusters.exists(cl =>
        cl.members.contains(a.mentionId) && cl.members.contains(c.mentionId)
      )
    )
    // Both mentions are ORCID researchers, with their own IDs.
    assertEquals(clusters.clusters.flatMap(_.orcid).toSet, Set(OrcidA, OrcidB))
  }

  test("E1 invariant over the end-to-end fixture output: no researcher has two ORCIDs") {
    val orcidOf = res.inputs.mentions.map(m => m.mentionId -> m.orcid).toMap
    val byResearcher = res.authorships.groupBy(_.researcherId)
    byResearcher.foreach { (rid, as) =>
      val orcids = as.flatMap(a => orcidOf(a.mentionId)).distinct
      assert(orcids.size <= 1, s"$rid has ${orcids.size} ORCIDs")
      if orcids.size == 1 then assertEquals(rid, s"researcher:orcid:${orcids.head}")
    }
    // Mentions that carry the same ORCID are one researcher, with or without an anchor decision.
    val perOrcid = res.inputs.mentions.flatMap(m => m.orcid.map(_ -> m.mentionId)).groupBy(_._1)
    val ridOf = res.authorships.map(a => a.mentionId -> a.researcherId).toMap
    perOrcid.foreach((_, ms) => assertEquals(ms.map(x => ridOf(x._2)).distinct.size, 1))
  }

  // ---------------------------------------------------------------------------------------------
  // E2
  // ---------------------------------------------------------------------------------------------

  test("the bundled policy file holds the policy numbers and parses to the expected values") {
    val p = bundledPolicyFile
    assertEquals(p.fileVersion, "er-policy-file-v1")
    assertEquals(p.adjudicationBudget, 500)
    assertEquals(p.weights.nameSimilarityCutoff, 0.8)
    assertEquals(p.weights.unresolvedDoiUnverified, 0.5)
    assertEquals(p.weights.unresolvedDoiMismatch, 0.6)
    assertEquals(p.weights.reasonCodeMinTerm, 0.5)
    assertEquals(p.weights.exactOrcidConfidence, 0.99)
    assertEquals(p.sourceReliability("openalex"), 0.85)
    assertEquals(p.defaultReliability, 0.8)
    assertEquals(policy.maxAdjudications, 500)
    // Thresholds are NOT in the file: they come from ErConfig.
    val keys = ConfigFactory.parseString(policyText).root.keySet
    assert(keys.stream.noneMatch(_.contains("threshold")))
    assert(!keys.contains("policy-version"))
  }

  test("the policy hash follows the canonical content, not comments, layout or number spelling") {
    val base = parsePolicy(policyText).toOption.get
    val reformatted =
      parsePolicy(
        "# another comment\n" + policyText.replace("bias = -2.5", "bias   =   -2.50   # c")
      )
    assertEquals(reformatted.map(_.sha256), Right(base.sha256))
    val changed = parsePolicy(policyText.replace("bias = -2.5", "bias = -2.4")).toOption.get
    assertNotEquals(changed.sha256, base.sha256)
    assertEquals(changed.weights.bias, -2.4)
    assertEquals(base.sha256.length, 64)
  }

  test("an incomplete policy file is refused, never defaulted") {
    val r = parsePolicy(policyText.replace("name-similarity-cutoff = 0.8", ""))
    assert(r.left.exists(_.contains("invalid policy file")), r.toString)
    assert(PolicyFile.load(Some("/nonexistent/policy.conf")).isLeft)
    assertEquals(PolicyFile.load(None).map(_.sha256), Right(bundledPolicyFile.sha256))
  }

  test("a changed policy changes the run manifest input and the run ID") {
    val dir = tempDir("er-pol-")
    val same = dir.resolve("same.conf")
    val changed = dir.resolve("changed.conf")
    Files.writeString(same, policyText)
    Files.writeString(changed, policyText.replace("bias = -2.5", "bias = -2.4"))
    def go(p: Option[String]) =
      EntityResolution
        .run(args(tempDir("er-pm-"), "pol").copy(policyFile = p), loadedConfig)
        .fold(e => fail(e), identity)
    val bundled = go(None)
    val explicitSame = go(Some(same.toString))
    val other = go(Some(changed.toString))
    def snap(r: ErRunResult) = r.manifest.inputs.find(_.dataset == "er-policy").get
    assertEquals(snap(bundled).checksumSha256, bundledPolicyFile.sha256)
    assertEquals(snap(bundled).snapshot, "er-policy-file-v1")
    // Same content, same run ID (the policy is content-addressed).
    assertEquals(explicitSame.manifest.runId, bundled.manifest.runId)
    // One changed number: a different hash in the manifest and a different run ID.
    assertNotEquals(snap(other).checksumSha256, snap(bundled).checksumSha256)
    assertNotEquals(other.manifest.runId, bundled.manifest.runId)
    assertEquals(other.policy.weights.bias, -2.4)
    assertEquals(bundled.counters("policyFileSha256").str, bundledPolicyFile.sha256)
  }

  // ---------------------------------------------------------------------------------------------
  // Adjudication cache (E5)
  // ---------------------------------------------------------------------------------------------

  test("the adjudication cache answers a repeated request without calling the adjudicator") {
    var calls = 0
    val counting = new Adjudicator:
      val modelVersion = "counting/v1"
      def adjudicate(r: AdjudicationRequest): AdjudicationResponse =
        calls += 1
        AdjudicationResponse.abstain(r, modelVersion, AdjudicationSchema.ReasonAbstained)
    val req = AdjudicationRequest.create(
      "er-policy-v1",
      "mention-to-mention",
      "mention:v1:a",
      "mention:v1:b",
      SortedMap("name_exact" -> 1.0),
      Vector("score_borderline")
    )
    val cache = new CachingAdjudicator(counting)
    val first = cache.adjudicate(req)
    val second = cache.adjudicate(req)
    assertEquals(second, first)
    assertEquals(calls, 1)
    assertEquals((cache.hits, cache.misses), (1, 1))
    // A different policy version is a different key, so it is not a hit.
    cache.adjudicate(req.copy(policyVersion = "er-policy-v2"))
    assertEquals(calls, 2)
    assertEquals(cache.modelVersion, "counting/v1")
    // The run uses the cache and reports it.
    assertEquals(res.counters("adjudicationCacheHits").num.toInt, 0)
    assertEquals(
      res.counters("adjudicationCacheMisses").num.toInt,
      res.resolved.adjudicated
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Evaluation report (E3, E4) and extras
  // ---------------------------------------------------------------------------------------------

  private lazy val ev = Evaluation.evaluate(res.inputs, res.policy, OfflineAbstainAdjudicator)

  test(
    "the report leads with the false-positive rates, then per-category confusion, then aggregate"
  ) {
    val r = ev.report
    val headline = r.indexOf("1. Headline: false-positive rates")
    val perCat = r.indexOf("2. Confusion per category")
    val aggregate = r.indexOf("3. Aggregate metrics")
    assert(headline >= 0 && headline < perCat && perCat < aggregate)
    assert(r.contains("orcid-differ-same-name:"))
    assert(r.contains("negatives; accepted (false positives)"))
    assert(r.contains("BASE-RATE CAVEAT"))
    assert(r.contains("4. Leakage disclosure"))
    assert(r.contains("NOT a clean"))
    assert(r.contains("initialsCompatible"))
    assert(r.contains("SILVER"))
    assert(r.contains("PENDING"))
    // The caveat states the base rate it relies on.
    assert(r.contains("% of the silver pairs are positives"))
  }

  test("every markdown table row of the report keeps its leading pipe") {
    val rows = ev.report.linesIterator.filter(l => l.contains(" | ") && l.endsWith("|")).toVector
    assert(rows.size > 20)
    rows.foreach(l => assert(l.startsWith("|"), l))
    assert(!ev.report.linesIterator.exists(_.startsWith(" true match")))
  }

  test("precision is printed as undefined when nothing is accepted") {
    val none = Confusion(0, 3, 0, 0, 0, 5, 0, 0)
    assertEquals(none.precision, None)
    assert(
      ev.report.contains("precision ") && !ev.report.contains(
        "precision 0.000, recall 0.000 (on decided 0.000)"
      )
    )
  }

  test("threshold sensitivity: the configured thresholds' row equals the held-out confusion") {
    val line = ev.report.linesIterator.find(_.startsWith("| 0.92 | 0.35 |")).get
    val accepted = line.split('|').toVector.map(_.trim).apply(3).toInt
    assertEquals(accepted, ev.heldOut.posAccepted + ev.heldOut.negAccepted)
    assert(ev.report.contains("| accept | reject | accepted | precision | recall | abstention |"))
    // A stricter accept threshold never accepts more.
    def acceptedAt(a: String): Int =
      val l = ev.report.linesIterator.find(_.startsWith(s"| $a | 0.35 |")).get
      l.split('|').toVector.map(_.trim).apply(3).toInt
    assert(acceptedAt("0.98") <= acceptedAt("0.92"))
    assert(acceptedAt("0.92") <= acceptedAt("0.80"))
  }

  test("metrics by path keep llm_unavailable apart from llm_abstained") {
    val (in, _) = pairInputs("Ana Lucic", "Ana Lucic")
    val asked = decide(in).decisions.head
    val budgetGone = decide(in, policy.copy(maxAdjudications = 0)).decisions.head
    assertEquals(Evaluation.pathOf(asked), "adjudication (llm_abstained)")
    assertEquals(Evaluation.pathOf(budgetGone), "score (llm_unavailable: budget exhausted)")
    val (hard, _) = pairInputs("Ana Lucic", "Peter Novak")
    assertEquals(Evaluation.pathOf(decide(hard).decisions.head), "hard-rule")
    val (orcid, _) =
      pairInputs("A Smith", "Bob Jones", orcidA = Some(OrcidA), orcidB = Some(OrcidA))
    assertEquals(Evaluation.pathOf(decide(orcid).decisions.head), "exact-id")
    assert(ev.report.contains("## 7. Metrics by match path"))
    assert(ev.report.contains("| path | pairs |"))
  }

  test("the work-resolution proxy is labeled as a proxy") {
    val text = Evaluation.workProxy(res.inputs)
    assert(text.startsWith("PROXY"))
    assert(text.contains("not human-labeled"))
    assert(ev.report.contains("## 8. Work resolution (proxy)"))
  }

  // ---------------------------------------------------------------------------------------------
  // Review queue and gold path
  // ---------------------------------------------------------------------------------------------

  test("the review queue is traceable, stratified and never labeled by the system") {
    val rows = ev.queue
    assert(rows.nonEmpty)
    assertEquals(rows.map(_.pairId).distinct.size, rows.size)
    assertEquals(rows.map(_.candidateId).distinct.size, rows.size)
    val known = res.inputs.candidates.map(_.candidateId).toSet
    rows.foreach { r =>
      assert(known.contains(r.candidateId))
      assert(r.leftSource.nonEmpty && r.rightSource.nonEmpty)
      assert(r.leftSourceRecord.nonEmpty && r.rightSourceRecord.nonEmpty)
      assert(r.systemDecision.nonEmpty && r.matchPath.nonEmpty && r.heldOutDecision.nonEmpty)
    }
    assertEquals(ev.queueStrata.map(_._2).sum, rows.size)
    // The CSV round-trips, and the three human columns are blank in every row.
    val parsed = Evaluation.parseCsv(ev.queueCsv)
    assertEquals(parsed.head, Evaluation.QueueHeader)
    assertEquals(parsed.size, rows.size + 1)
    val label = Evaluation.QueueHeader.indexOf("human_label")
    parsed.tail.foreach { r =>
      assertEquals(r.size, Evaluation.QueueHeader.size)
      assertEquals(r.takeRight(3), Vector("", "", ""))
    }
    assertEquals(label, Evaluation.QueueHeader.size - 3)
  }

  test("the queue is deterministic") {
    assertEquals(
      Evaluation.evaluate(res.inputs, res.policy, OfflineAbstainAdjudicator).queueCsv,
      ev.queueCsv
    )
  }

  test("gold evaluation rejects duplicate candidate IDs before counting any labels") {
    val header = "candidate_id,human_label\n"
    val first = "synthetic-candidate,match\n"
    for label <- Vector("match", "non-match", "unsure", "") do
      val csv = s"$header$first synthetic-candidate ,$label\n"
      val error = intercept[Evaluation.InvalidGoldLabels] {
        Evaluation.gold(csv, Map.empty, Map.empty)
      }
      assertEquals(error.getMessage, "duplicate candidate_id in gold labels at data row 2")

    val duplicate = header + first + first
    intercept[Evaluation.InvalidGoldLabels] {
      Evaluation.evaluate(res.inputs, res.policy, OfflineAbstainAdjudicator, Some(duplicate))
    }
  }

  test("gold metrics from a labeled queue file (SYNTHETIC labels), split by hash, weights frozen") {
    val text = scala.io.Source.fromResource("synthetic-labeled-queue.csv").mkString
    // The CSV reader keeps quoted commas and skips the comment lines.
    val rows = Evaluation.parseCsv(text)
    assertEquals(rows.head.take(3), Vector("pair_id", "candidate_id", "human_label"))
    assert(rows.forall(_.size == 5))
    assertEquals(rows.size, 16)
    assertEquals(rows.find(_.head == "syn-05").get(4), "a note, with a comma")
    val production = Resolver.decideAll(res.inputs, res.policy, OfflineAbstainAdjudicator, true)
    val heldOut = Resolver.decideAll(res.inputs, res.policy, OfflineAbstainAdjudicator, false)
    val g = Evaluation.gold(
      text,
      production.decisions.map(d => d.candidate.candidateId -> d).toMap,
      heldOut.decisions.map(d => d.candidate.candidateId -> d).toMap
    )
    // 13 rows have a match or non-match label; 2 are unsure or blank; 1 id is not in the data.
    assertEquals((g.labeled, g.skipped, g.unknown), (12, 2, 1))
    assertEquals(g.devProduction.total + g.testProduction.total, 12)
    assertEquals(g.devHeldOut.total + g.testHeldOut.total, 12)
    assert(g.testProduction.total > 0 && g.devProduction.total > 0)
    assert(g.report.contains("Held-out test split"))
    assert(g.report.contains("weights frozen"))
    // Through the evaluation entry point as well.
    val viaEvaluate =
      Evaluation.evaluate(res.inputs, res.policy, OfflineAbstainAdjudicator, Some(text))
    assertEquals(viaEvaluate.gold.map(_.labeled), Some(12))
    assert(viaEvaluate.report.contains("## Gold evaluation (human labels, weights frozen)"))
    // Without labels there is no gold section.
    assert(ev.gold.isEmpty && !ev.report.contains("## Gold evaluation"))
  }
