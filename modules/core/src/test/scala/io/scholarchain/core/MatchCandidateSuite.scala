package io.scholarchain.core

import scala.collection.immutable.SortedMap

import Fixtures.*

class MatchCandidateSuite extends munit.FunSuite:

  private val m1 = authors(0).mentionId
  private val m2 = authors(1).mentionId
  private val m3 = authors(2).mentionId

  private def has(errs: List[ValidationError], code: String, path: String): Unit =
    assert(errs.exists(e => e.code == code && e.path == path), s"expected [$code] at $path: $errs")

  private def mk(
      kind: MatchCandidateKind = MatchCandidateKind.MentionToMention,
      left: String = m1,
      right: String = m2,
      key: String = "lovelace:a",
      keyType: String = BlockingKeyTypes.NameBlock,
      evidence: SortedMap[String, String] = SortedMap.empty,
      sources: Seq[String] = Seq("dblp"),
      features: SortedMap[String, Double] = SortedMap.empty,
      size: Int = 7,
      policy: String = candidatePolicy
  ): Validated[MatchCandidate] =
    MatchCandidate.create(
      kind,
      left,
      right,
      key,
      keyType,
      evidence,
      sources,
      features,
      size,
      policy,
      prov(SchemaVersions.MatchCandidate)
    )

  // ---- stable ID: known answers (computed independently with SHA-256 over the length-prefixed
  // fields [tag, kind, left, right, blockingKey, policyVersion]; see Hashing) --------------------

  test("candidate ID known answers: mention-to-mention") {
    assertEquals(
      MatchCandidateId.of(
        MatchCandidateKind.MentionToMention,
        m1,
        m2,
        "lovelace:a",
        "block-policy-v1"
      ),
      Right("mcand:v1:75ae1c54a88f6e839f3cc626432a5917370b61d96fd55e482bae488fcb74ff79")
    )
  }

  test("candidate ID known answers: mention-to-external-researcher and work-to-work") {
    assertEquals(
      MatchCandidateId.of(
        MatchCandidateKind.MentionToExternalResearcher,
        m1,
        researcherA,
        orcid,
        "block-policy-v1"
      ),
      Right("mcand:v1:17a5c842b6cae01f86fb7a04aba16932cd922a3b6788e5482a71919f8dfe31d3")
    )
    assertEquals(
      candidate.candidateId,
      "mcand:v1:17a5c842b6cae01f86fb7a04aba16932cd922a3b6788e5482a71919f8dfe31d3"
    )
    // work:dblp:... sorts before work:doi:... (UTF-8 byte order), whatever the argument order
    val expected =
      Right("mcand:v1:ab8ef58f48bb2cf7804174555a83d42b096099f0d8a48f328d0cbe75484ca99c")
    List(
      ("work:doi:10.1000/a", "work:dblp:journals/jacm/Smith20"),
      ("work:dblp:journals/jacm/Smith20", "work:doi:10.1000/a")
    ).foreach((l, r) =>
      assertEquals(
        MatchCandidateId.of(MatchCandidateKind.WorkToWork, l, r, "10.1000/a", "block-policy-v1"),
        expected
      )
    )
  }

  test("candidate ID is independent of argument order for symmetric kinds") {
    val ab = MatchCandidateId.of(MatchCandidateKind.MentionToMention, m1, m2, "k", "p")
    val ba = MatchCandidateId.of(MatchCandidateKind.MentionToMention, m2, m1, "k", "p")
    assert(ab.isRight)
    assertEquals(ab, ba)
    // and the record built from either order is the same record
    assertEquals(mk(left = m1, right = m2), mk(left = m2, right = m1))
    val c = mk(left = m2, right = m1).toOption.get
    assertEquals((c.leftId, c.rightId), (m1, m2))
  }

  test("candidate ID changes with kind, pair, blocking key and policy version") {
    val base = MatchCandidateId.of(MatchCandidateKind.MentionToMention, m1, m2, "k", "p")
    val variants = List(
      MatchCandidateId.of(MatchCandidateKind.MentionToMention, m1, m3, "k", "p"),
      MatchCandidateId.of(MatchCandidateKind.MentionToMention, m1, m2, "k2", "p"),
      MatchCandidateId.of(MatchCandidateKind.MentionToMention, m1, m2, "k", "p2")
    )
    variants.foreach(v => assert(v.isRight && v != base, v.toString))
    assertEquals((base :: variants).distinct.size, 4)
    // fields are length prefixed: shifting a character between key and policy changes the ID
    assertNotEquals(
      MatchCandidateId.of(MatchCandidateKind.MentionToMention, m1, m2, "ab", "c"),
      MatchCandidateId.of(MatchCandidateKind.MentionToMention, m1, m2, "a", "bc")
    )
  }

  test("a mention-to-external-researcher pair keeps its direction") {
    assert(
      MatchCandidateId
        .of(MatchCandidateKind.MentionToExternalResearcher, researcherA, m1, "k", "p")
        .isLeft
    )
    val c = candidate
    assertEquals(c.leftId, m1)
    assertEquals(c.rightId, researcherA)
  }

  // ---- validation rejections ---------------------------------------------------------------------

  test("the fixture is valid and round-trips") {
    assertEquals(MatchCandidate.validate(candidate), Nil)
    assertEquals(Codec.parse[MatchCandidate](Codec.write(candidate)), Right(candidate))
    assertEquals(candidate.sourceDatasets, Vector("dblp", "orcid")) // sorted by create()
  }

  test("a self-pair, a wrong ID class, a malformed ID and an unordered pair are rejected") {
    assert(mk(left = m1, right = m1).isLeft)
    assert(mk(kind = MatchCandidateKind.MentionToMention, left = m1, right = researcherA).isLeft)
    assert(mk(kind = MatchCandidateKind.WorkToWork, left = m1, right = m2).isLeft)
    assert(mk(left = "mention:v1:xyz").isLeft)
    // a hand-built record in the wrong order is rejected by validate (create() never makes one)
    val good = mk().toOption.get
    val swapped = good.copy(leftId = good.rightId, rightId = good.leftId)
    assert(MatchCandidate.validate(swapped).exists(e => e.code == "pair.order"))
    val self = good.copy(rightId = good.leftId)
    assert(MatchCandidate.validate(self).exists(_.code == "pair.self"))
  }

  test("candidateId must be the derived ID") {
    val good = mk().toOption.get
    has(
      MatchCandidate.validate(good.copy(candidateId = "mcand:v1:" + "0" * 64)),
      "inconsistent",
      "candidateId"
    )
    has(MatchCandidate.validate(good.copy(candidateId = "x")), "id.malformed", "candidateId")
    // changing the key without re-deriving the ID is caught
    has(
      MatchCandidate.validate(good.copy(blockingKey = "other")),
      "inconsistent",
      "candidateId"
    )
    has(
      MatchCandidate.validate(good.copy(policyVersion = "other")),
      "inconsistent",
      "candidateId"
    )
  }

  test("blocking key, key type, block size, evidence and features are validated") {
    val good = mk().toOption.get
    assert(mk(key = " ").isLeft)
    assert(mk(key = "a\uD800b").isLeft) // lone surrogate
    assert(mk(key = "x" * 513).isLeft)
    has(
      MatchCandidate.validate(good.copy(blockingKeyType = "Name Block")),
      "blocking.type",
      "blockingKeyType"
    )
    has(
      MatchCandidate.validate(good.copy(blockingKeyType = "")),
      "blocking.type",
      "blockingKeyType"
    )
    BlockingKeyTypes.all.foreach(t =>
      assertEquals(MatchCandidate.validate(good.copy(blockingKeyType = t)), Nil)
    )
    assert(mk(size = 1).isLeft)
    assert(mk(size = 0).isLeft)
    assert(mk(size = 2).isRight)
    has(
      MatchCandidate.validate(good.copy(candidateBlockSize = -1)),
      "number.range",
      "candidateBlockSize"
    )
    assert(mk(evidence = SortedMap("DOI" -> "10.1/x")).isLeft)
    assert(mk(evidence = SortedMap("doi" -> " ")).isLeft)
    assert(mk(evidence = SortedMap("doi" -> "10.1/x")).isRight)
    assert(mk(features = SortedMap("f" -> Double.NaN)).isLeft)
    assert(mk(features = SortedMap("f" -> Double.PositiveInfinity)).isLeft)
    assert(mk(features = SortedMap.empty).isRight) // features may be empty
    assert(mk(policy = "").isLeft)
  }

  test("source datasets: non-empty, known, distinct, sorted; single source equals provenance") {
    val good = mk().toOption.get
    has(
      MatchCandidate.validate(good.copy(sourceDatasets = Vector.empty)),
      "required",
      "sourceDatasets"
    )
    has(
      MatchCandidate.validate(good.copy(sourceDatasets = Vector("myspace"))),
      "source.unknown",
      "sourceDatasets[0]"
    )
    has(
      MatchCandidate.validate(good.copy(sourceDatasets = Vector("dblp", "dblp"))),
      "duplicate",
      "sourceDatasets"
    )
    has(
      MatchCandidate.validate(good.copy(sourceDatasets = Vector("orcid", "dblp"))),
      "order",
      "sourceDatasets"
    )
    // create() de-duplicates and sorts
    assertEquals(
      mk(sources = Seq("orcid", "dblp", "dblp")).map(_.sourceDatasets),
      Right(Vector("dblp", "orcid"))
    )
    // single source: provenance.sourceDataset must be that source
    has(
      MatchCandidate.validate(
        good.copy(provenance = good.provenance.copy(sourceDataset = "openalex"))
      ),
      "inconsistent",
      "provenance.sourceDataset"
    )
    // several sources: provenance names one of them, or "derived"
    val two = mk(sources = Seq("dblp", "orcid")).toOption.get
    assertEquals(MatchCandidate.validate(two), Nil)
    assertEquals(
      MatchCandidate.validate(
        two.copy(provenance = two.provenance.copy(sourceDataset = "derived"))
      ),
      Nil
    )
    has(
      MatchCandidate.validate(
        two.copy(provenance = two.provenance.copy(sourceDataset = "openalex"))
      ),
      "inconsistent",
      "provenance.sourceDataset"
    )
  }

  test("provenance is required on a candidate") {
    has(
      MatchCandidate.validate(mk().toOption.get.copy(provenance = null)),
      "provenance.missing",
      "provenance"
    )
  }

  test("the wire form is rejected on an unknown kind and on a missing key") {
    val g = Codec.write(candidate)
    assert(Codec.parse[MatchCandidate](g.replace("mention-to-external-researcher", "x")).isLeft)
    assert(Codec.parse[MatchCandidate](g.replace("\"candidateBlockSize\":2,", "")).isLeft)
    assert(
      Codec
        .parse[MatchCandidate](g.replace("\"candidateBlockSize\":2", "\"candidateBlockSize\":1"))
        .isLeft
    )
  }
