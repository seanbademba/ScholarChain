package io.scholarchain.er

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*
import TestSupport.*

class TextSuite extends munit.FunSuite:

  test("jaroWinkler: identical, empty, and a known value") {
    assertEquals(Text.jaroWinkler("abc", "abc"), 1.0)
    assertEquals(Text.jaroWinkler("abc", ""), 0.0)
    assertEqualsDouble(Text.jaroWinkler("martha", "marhta"), 0.961, 0.001)
    assert(Text.jaroWinkler("smith", "jones") < 0.6)
  }

  test("name similarity ignores token order and punctuation") {
    assertEquals(Text.nameSimilarity("Le, Linh", "linh le"), 1.0)
    assert(Text.nameSimilarity("shuyi wang", "shuai wang") > 0.9)
  }

  test("initials compatibility") {
    assert(Text.initialsCompatible("j smith", "john smith"))
    assert(Text.initialsCompatible("john a smith", "john smith"))
    assert(Text.initialsCompatible("arjen p de vries", "arjen de vries"))
    assert(!Text.initialsCompatible("john smith", "jane smith"))
    assert(!Text.initialsCompatible("j smith", "j smyth"))
    assert(!Text.initialsCompatible("smith", "john smith"))
  }

  test("jaccard: empty sets give no evidence") {
    assertEquals(Text.jaccard(Set.empty[String], Set.empty[String]), 0.0)
    assertEquals(Text.jaccard(Set("a", "b"), Set("b", "c")), 1.0 / 3.0)
  }

class FeatureSuite extends munit.FunSuite:

  private def features(inputs: ErInputs, c: MatchCandidate, useOrcid: Boolean = true) =
    val ev = Evidence(inputs)
    Features.mentionPair(
      c,
      ev.mentions(c.leftId),
      ev.mentions(c.rightId),
      ev,
      Set.empty,
      policy,
      useOrcid
    )

  test("name features: exact, similarity, initials") {
    val (in, c) = pairInputs("Ana Lucic", "Ana Lucic")
    val f = features(in, c)
    assertEquals(f("name_exact"), 1.0)
    assertEquals(f("initials_compatible"), 1.0)
    assertEquals(f("name_similarity"), 1.0)
    val (in2, c2) = pairInputs("A Lucic", "Ana Lucic")
    val f2 = features(in2, c2)
    assertEquals(f2("name_exact"), 0.0)
    assertEquals(f2("initials_compatible"), 1.0)
  }

  test("coauthor overlap comes from the publication teams, excluding the mention itself") {
    val (in, c) = pairInputs(
      "Ana Lucic",
      "Ana Lucic",
      Seq("Bo Li", "Cy Wu", "Di Xu"),
      Seq("Bo Li", "Cy Wu", "Ed Yu")
    )
    val f = features(in, c)
    assertEquals(f("shared_coauthors"), 2.0)
    assertEquals(f("coauthor_jaccard"), 0.5)
  }

  test("year distance and venue overlap are present only when both sides know them") {
    val (in, c) = pairInputs(
      "Ana Lucic",
      "Ana Lucic",
      yearA = Some(2020),
      yearB = Some(2024),
      venueA = Some("venue:dblp:x"),
      venueB = Some("venue:dblp:x")
    )
    val f = features(in, c)
    assertEquals(f("year_distance"), 4.0)
    assertEquals(f("venue_overlap"), 1.0)
    val (in2, c2) =
      pairInputs("Ana Lucic", "Ana Lucic", yearA = Some(2020), venueA = Some("venue:dblp:x"))
    val f2 = features(in2, c2)
    assert(!f2.contains("year_distance"))
    assert(!f2.contains("venue_overlap"))
  }

  test("institution compatibility and source reliability") {
    val wa = workId("a")
    val wb = workId("b")
    val ma = mention(wa, 1, "ana lucic", src = "dblp", inst = Some("inst:openalex:I1"))
    val mb = mention(wb, 1, "ana lucic", src = "openalex", inst = Some("inst:openalex:I2"))
    val c = nameCandidate(ma, mb)
    val in = ErInputs(Vector(c), Vector(ma, mb), Vector.empty, Vector.empty)
    val f = features(in, c)
    assertEquals(f("institution_equal"), 0.0)
    assertEquals(f("source_reliability"), 0.85)
  }

  test("DOI and ORCID evidence features") {
    val (in, c) = pairInputs("A B", "A B", orcidA = Some(OrcidA), orcidB = Some(OrcidA))
    val f = features(in, c)
    assertEquals(f("orcid_equal"), 1.0)
    assertEquals(f("orcid_both_present"), 1.0)
    val (in2, c2) = pairInputs("A B", "A B", orcidA = Some(OrcidA), orcidB = Some(OrcidB))
    assertEquals(features(in2, c2)("orcid_conflict"), 1.0)
  }

  test("work pair features: the DOI must be verified on both works") {
    val cand = MatchCandidate
      .create(
        MatchCandidateKind.WorkToWork,
        "work:dblp:a",
        "work:dblp:b",
        "10.1/x",
        BlockingKeyTypes.ExactDoi,
        SortedMap("doi" -> "10.1/x"),
        Seq("dblp"),
        SortedMap.empty,
        2,
        "hadoop-blocking/v1",
        prov("dblp")
      )
      .toOption
      .get
    val ev = Evidence(ErInputs(Vector.empty, Vector.empty, Vector.empty, Vector.empty))
    assertEquals(Features.workPair(cand, None, None, ev)("doi_equal"), 0.0)
    assertEquals(
      Policy.decideWorkPair(Features.workPair(cand, None, None, ev), policy).outcome,
      MatchOutcome.Unresolved
    )
  }

  test("held-out features contain no ORCID information at all, and ignore ORCID values") {
    val (withO, c) =
      pairInputs("Ana Lucic", "Ana Lucic", Seq("Bo Li"), Seq("Bo Li"), Some(OrcidA), Some(OrcidB))
    val (without, c2) = pairInputs("Ana Lucic", "Ana Lucic", Seq("Bo Li"), Seq("Bo Li"))
    val f1 = features(withO, c, useOrcid = false)
    val f2 = features(without, c2, useOrcid = false)
    assert(f1.keys.forall(k => !k.contains("orcid")))
    assertEquals(f1, f2)
    assertEquals(
      decide(withO, useOrcid = false).decisions.head.outcome,
      decide(without, useOrcid = false).decisions.head.outcome
    )
  }

class PolicySuite extends munit.FunSuite:

  private def one(r: Resolved): Decided = r.decisions.head

  test("threshold boundaries: accept at or above, reject at or below, otherwise unresolved") {
    assertEquals(Policy.classify(0.92, policy), MatchOutcome.Accepted)
    assertEquals(Policy.classify(0.9199, policy), MatchOutcome.Unresolved)
    assertEquals(Policy.classify(0.35, policy), MatchOutcome.Rejected)
    assertEquals(Policy.classify(0.3501, policy), MatchOutcome.Unresolved)
    assertEquals(Policy.classify(1.0, policy), MatchOutcome.Accepted)
    assertEquals(Policy.classify(0.0, policy), MatchOutcome.Rejected)
  }

  test("thresholds come from configuration, not from code") {
    val p = ErPolicy.fromConfig(ErConfig("custom-v9", 0.6, 0.4, 7), bundledPolicyFile)
    assertEquals(
      (p.version, p.acceptThreshold, p.rejectThreshold, p.maxCandidatesPerRecord),
      ("custom-v9", 0.6, 0.4, 7)
    )
    assertEquals(Policy.classify(0.6, p), MatchOutcome.Accepted)
    assertEquals(Policy.classify(0.5, p), MatchOutcome.Unresolved)
    val (in, _) = pairInputs("Ana Lucic", "Ana Lucic")
    // The same evidence is borderline under the default thresholds and accepted under lenient ones.
    assertEquals(one(decide(in)).outcome, MatchOutcome.Unresolved)
    val lenient = policy.copy(acceptThreshold = 0.5, rejectThreshold = 0.1)
    assertEquals(one(decide(in, lenient)).outcome, MatchOutcome.Accepted)
  }

  test("strong evidence is accepted: exact name, coauthors, venue") {
    val (in, _) = pairInputs(
      "Ana Lucic",
      "Ana Lucic",
      Seq("Bo Li", "Cy Wu", "Di Xu"),
      Seq("Bo Li", "Cy Wu", "Ed Yu"),
      venueA = Some("venue:dblp:x"),
      venueB = Some("venue:dblp:x")
    )
    val d = one(decide(in))
    assertEquals(d.outcome, MatchOutcome.Accepted)
    assert(d.confidence >= policy.acceptThreshold)
    assert(d.reasons.contains("coauthor_overlap"))
    assert(d.reasons.contains("score_above_accept"))
  }

  test("a name-only match stays unresolved (homonym risk) and is sent to the adjudicator") {
    val (in, _) = pairInputs("Ana Lucic", "Ana Lucic")
    val d = one(decide(in))
    assertEquals(d.outcome, MatchOutcome.Unresolved)
    assert(d.reasons.contains("score_borderline"))
    assert(d.reasons.contains("llm_abstained"))
  }

  test("a same-name pair in a very large block with no other evidence is rejected") {
    val (in, _) = pairInputs("Ana Lucic", "Ana Lucic", block = 236)
    val d = one(decide(in))
    assertEquals(d.outcome, MatchOutcome.Rejected)
    assert(d.reasons.contains("large_block"))
    assert(d.confidence <= policy.rejectThreshold)
  }

  test("incompatible names are rejected by a hard rule") {
    val (in, _) = pairInputs("Ana Lucic", "Peter Novak")
    val d = one(decide(in))
    assertEquals(d.outcome, MatchOutcome.Rejected)
    assertEquals(d.reasons, Vector("name_incompatible"))
    assert(d.rules.contains("hard:name"))
  }

  test("two mentions on one work are never the same person") {
    val w = workId("same")
    val a = mention(w, 1, "ana lucic")
    val b = mention(w, 2, "ana lucic")
    val c = nameCandidate(a, b)
    val in =
      ErInputs(Vector(c), Vector(a, b), Vector(team(w, None, None, Vector(a, b))), Vector.empty)
    val d = one(decide(in))
    assertEquals(d.outcome, MatchOutcome.Rejected)
    assertEquals(d.reasons, Vector("same_work_distinct_positions"))
  }

  test("exact ORCID evidence is decisive, even against a different-looking name") {
    val (in, _) = pairInputs("A Smith", "Bob Jones", orcidA = Some(OrcidA), orcidB = Some(OrcidA))
    val d = one(decide(in))
    assertEquals(d.outcome, MatchOutcome.Accepted)
    assertEquals(d.reasons, Vector("exact_orcid_match"))
    assertEquals(d.confidence, policy.weights.exactOrcidConfidence)
  }

  test("two different ORCIDs are a conflict, however similar the names") {
    val (in, _) = pairInputs(
      "Ana Lucic",
      "Ana Lucic",
      Seq("Bo Li", "Cy Wu"),
      Seq("Bo Li", "Cy Wu"),
      orcidA = Some(OrcidA),
      orcidB = Some(OrcidB)
    )
    val d = one(decide(in))
    assertEquals(d.outcome, MatchOutcome.Conflict)
    assertEquals(d.reasons, Vector("orcid_conflict"))
    // With ORCID hidden the same pair is scored on names and coauthors alone.
    assertNotEquals(one(decide(in, useOrcid = false)).outcome, MatchOutcome.Conflict)
  }

  test("mention to ORCID: equal accepts, different conflicts, invalid checksum stays unresolved") {
    val w = workId("o")
    val m = mention(w, 1, "ana lucic", Some(OrcidA))
    def run(cand: MatchCandidate, mm: AuthorMention = m) =
      one(decide(ErInputs(Vector(cand), Vector(mm), Vector.empty, Vector.empty)))
    assertEquals(run(orcidCandidate(m, OrcidA)).outcome, MatchOutcome.Accepted)
    assertEquals(run(orcidCandidate(m, OrcidB)).outcome, MatchOutcome.Conflict)
    // A candidate cannot be built with an invalid ORCID (the researcher ID would be invalid), so
    // the evidence of a valid one is replaced to simulate a corrupted input.
    val corrupted = orcidCandidate(m, OrcidA).copy(
      exactIdentifierEvidence = SortedMap("orcid" -> "0000-0002-1825-0098")
    )
    val bad = run(corrupted)
    assertEquals(bad.outcome, MatchOutcome.Unresolved)
    assertEquals(bad.reasons, Vector("orcid_invalid_checksum"))
    val none = mention(w, 1, "ana lucic")
    assertEquals(run(orcidCandidate(m, OrcidA), none).reasons, Vector("mention_without_orcid"))
  }

  test("candidates per mention are bounded and reported") {
    val w0 = workId("hub")
    val hub = mention(w0, 1, "ana lucic")
    val others = (1 to 6).map(i => mention(workId(s"o$i"), 1, "ana lucic"))
    val cands = others.map(o => nameCandidate(hub, o, blockSize = 7)).toVector
    val teams = (hub +: others).map(m => team(m.workId, None, None, Vector(m))).toVector
    val in = ErInputs(cands, hub +: others.toVector, teams, Vector.empty)
    val r = decide(in, policy.copy(maxCandidatesPerRecord = 2, maxAdjudications = 0))
    val capped = r.decisions.filter(_.reasons.contains("candidate_cap_exceeded"))
    // Each leaf keeps its one pair, so the hub's cap of 2 is outweighed: a pair is kept when either side keeps it.
    assertEquals(capped.size, 0)
    assertEquals(r.blocks.map(_.capped).sum, 0)
    // With the cap applied to both sides of a clique, pairs beyond it are reported.
    val ms = (1 to 5).map(i => mention(workId(s"c$i"), 1, "ana lucic")).toVector
    val clique = for i <- ms.indices; j <- i + 1 until ms.size yield nameCandidate(ms(i), ms(j), 5)
    val in2 = ErInputs(
      clique.toVector,
      ms,
      ms.map(m => team(m.workId, None, None, Vector(m))),
      Vector.empty
    )
    val r2 = decide(in2, policy.copy(maxCandidatesPerRecord = 1, maxAdjudications = 0))
    assert(r2.blocks.head.capped > 0)
    assertEquals(r2.blocks.head.blockSize, 5)
    r2.decisions.filter(_.reasons.contains("candidate_cap_exceeded")).foreach { d =>
      assertEquals(d.outcome, MatchOutcome.Unresolved)
      assert(d.rules.contains("bound:max-candidates-per-record"))
    }
  }

  test("DOI pairs: verified DOI with agreeing authors is accepted, a content mismatch is not") {
    val doi = "10.1/x"
    def work(id: String, year: Int) =
      WorkRecord(
        id,
        SourceType.Dblp,
        id.stripPrefix("work:dblp:"),
        "t",
        "t",
        Some(year),
        None,
        None,
        None,
        Some(doi),
        None,
        Vector.empty,
        Vector.empty,
        Vector.empty,
        None,
        prov()
      )
    val wa = work("work:dblp:a", 2020)
    val wb = work("work:dblp:b", 2020)
    val mA = mention(wa.workId, 1, "ana lucic")
    val mB = mention(wb.workId, 1, "ana lucic")
    val cand = MatchCandidate
      .create(
        MatchCandidateKind.WorkToWork,
        wa.workId,
        wb.workId,
        doi,
        BlockingKeyTypes.ExactDoi,
        SortedMap("doi" -> doi),
        Seq("dblp"),
        SortedMap.empty,
        2,
        "hadoop-blocking/v1",
        prov("dblp")
      )
      .toOption
      .get
    def run(tb: PublicationTeam) =
      one(
        decide(
          ErInputs(
            Vector(cand),
            Vector(mA, mB),
            Vector(team(wa.workId, Some(2020), None, Vector(mA)), tb),
            Vector(wa, wb)
          )
        )
      )
    assertEquals(run(team(wb.workId, Some(2020), None, Vector(mB))).outcome, MatchOutcome.Accepted)
    val other = mention(wb.workId, 1, "someone else")
    val mismatch = run(team(wb.workId, Some(2020), None, Vector(other)))
    assertEquals(mismatch.outcome, MatchOutcome.Unresolved)
    assertEquals(mismatch.reasons, Vector("doi_equal_but_content_mismatch"))
  }
