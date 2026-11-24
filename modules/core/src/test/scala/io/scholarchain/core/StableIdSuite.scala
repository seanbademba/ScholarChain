package io.scholarchain.core

import Fixtures.*

/** Known-answer values below were computed independently with `printf | shasum -a 256` (length
  * prefixed fields), not with this code.
  */
class StableIdSuite extends munit.FunSuite:

  private val h64 = "a" * 64

  private def left[A](v: Validated[A]): List[String] = v.left.toOption.toList.flatten.map(_.code)

  // ---- hashing and encoding ----------------------------------------------------------------

  test("encoding is length prefixed: exact bytes for a small input") {
    val bytes = Hashing.encode("t", Seq("ab")).toList
    assertEquals(bytes, List[Byte](0, 0, 0, 1, 't', 0, 0, 0, 2, 'a', 'b'))
  }

  test("different field splits never collide: (ab,c) vs (a,bc), and empty-field shifts") {
    val x = Hashing.idHash("coedge/v1", Seq("ab", "c"))
    val y = Hashing.idHash("coedge/v1", Seq("a", "bc"))
    assertNotEquals(x, y)
    assertEquals(x, "0d36576fe283ce22d35586eaceea5f6e4ee475a508b9fc966a39d6ad4272034b")
    assertEquals(y, "f23ed85a20f8b9e6ddedd09be409c87db2a9dea735cb5fd582a5c514825685b0")
    assertNotEquals(Hashing.idHash("t", Seq("", "a")), Hashing.idHash("t", Seq("a", "")))
    assertNotEquals(Hashing.idHash("t", Seq("a", "b")), Hashing.idHash("t", Seq("a", "b", "")))
    assertNotEquals(Hashing.idHash("t", Seq("a")), Hashing.idHash("t", Seq("a", "")))
  }

  test("the domain tag separates kinds that share fields") {
    assertNotEquals(Hashing.idHash("run/v1", Seq("x")), Hashing.idHash("bundle/v1", Seq("x")))
  }

  test("known answer: non-ASCII field is hashed as UTF-8") {
    assertEquals(
      Hashing.idHash("t/v1", Seq("é")),
      "9e78567428826b8a9b18fca3be30cd02ab73d84ea4072786a5dedfb6f3ecfb7a"
    )
  }

  test("textHash is plain SHA-256 of the UTF-8 text") {
    assertEquals(
      Hashing.textHash("hello"),
      "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
    )
  }

  // ---- known answers for each ID kind --------------------------------------------------------

  test("known answer: researcher ScholarChain ID") {
    assertEquals(
      ResearcherId.scholarChain("cluster-1"),
      Right("researcher:sc:v1:80a76b17d0e79668b9ccfa9e3497fbd2119d83d73eac2a297492e7b223701e2f")
    )
  }

  test("known answer: work ScholarChain fallback ID") {
    assertEquals(
      WorkId.scholarChain("dblp", "abc/def"),
      Right("work:sc:v1:f2806f5832862ecf5a8eaf7ad8164c42002a5ed1463149b4e42ad44592e51d7d")
    )
  }

  test("known answer: coauthor edge ID, and the order of the two researchers does not matter") {
    val expected = "coedge:v1:7454a2af15917b16bd3a15d6724a9183701353b0838f522805abe97105b4a943"
    assertEquals(
      CoauthorEdgeId.of(researcherA, researcherB, 2015, 2024, "graph-policy-v1"),
      Right(expected)
    )
    assertEquals(
      CoauthorEdgeId.of(researcherB, researcherA, 2015, 2024, "graph-policy-v1"),
      Right(expected)
    )
  }

  test("known answers: mention IDs by position") {
    assertEquals(
      MentionId.of(workId, 1),
      Right("mention:v1:104b4fc5179ef08c937cefefbf1ddf7889b9a673c9a5b9d67bb83701d6f0369d")
    )
    assertEquals(
      MentionId.of(workId, 2),
      Right("mention:v1:570a41107768552a081650efc29c831bc001398770f6ef8791fb74ab72a6c75a")
    )
  }

  test("known answer: run ID") {
    assertEquals(
      RunId.of("abc123", "cfg456", "nonce-1", Vector(InputSnapshot("dblp", "2025-01-01", h64))),
      Right("run:v1:3b06b9c1c909727366707228cde91e09137a84cad4264525f1a26a2b148a8885")
    )
  }

  test("known answer: evidence bundle ID of a query with no evidence") {
    assertEquals(
      BundleId.of("q-1", Nil),
      Right("bundle:v1:cd66169b4057b7fa944c395e3a9d4fee65a7cd4d685fea850e802410b88f8bf9")
    )
  }

  // ---- determinism and sensitivity --------------------------------------------------------------

  test("IDs are deterministic across calls") {
    assertEquals(ResearcherId.scholarChain("k"), ResearcherId.scholarChain("k"))
    assertEquals(WorkId.dblp("journals/x/Y1"), WorkId.dblp("journals/x/Y1"))
    assertNotEquals(ResearcherId.scholarChain("k1"), ResearcherId.scholarChain("k2"))
  }

  test("coauthor edge ID depends on window and policy version") {
    val base = CoauthorEdgeId.of(researcherA, researcherB, 2015, 2024, "p1")
    assertNotEquals(base, CoauthorEdgeId.of(researcherA, researcherB, 2016, 2024, "p1"))
    assertNotEquals(base, CoauthorEdgeId.of(researcherA, researcherB, 2015, 2023, "p1"))
    assertNotEquals(base, CoauthorEdgeId.of(researcherA, researcherB, 2015, 2024, "p2"))
  }

  test("coauthor edge ID rejects a self-pair, a reversed window and a blank policy") {
    assertEquals(
      left(CoauthorEdgeId.of(researcherA, researcherA, 2015, 2024, "p")),
      List("pair.self")
    )
    assertEquals(
      left(CoauthorEdgeId.of(researcherA, researcherB, 2024, 2015, "p")),
      List("window.order")
    )
    assertEquals(
      left(CoauthorEdgeId.of(researcherA, researcherB, 2015, 2024, " ")),
      List("id.input")
    )
  }

  test("run ID ignores input order but reacts to nonce, code, config and input content") {
    val i1 = InputSnapshot("dblp", "s1", "1" * 64)
    val i2 = InputSnapshot("openalex", "s2", "2" * 64)
    val base = RunId.of("c", "cfg", "n", Vector(i1, i2))
    assertEquals(base, RunId.of("c", "cfg", "n", Vector(i2, i1)))
    assertNotEquals(base, RunId.of("c", "cfg", "n2", Vector(i1, i2)))
    assertNotEquals(base, RunId.of("c2", "cfg", "n", Vector(i1, i2)))
    assertNotEquals(base, RunId.of("c", "cfg2", "n", Vector(i1, i2)))
    assertNotEquals(base, RunId.of("c", "cfg", "n", Vector(i1, i2.copy(checksumSha256 = "3" * 64))))
    assertNotEquals(base, RunId.of("c", "cfg", "n", Vector(i1)))
  }

  test("run ID is independent of the creation timestamp (it is not an input)") {
    val a = RunManifest.create("s", "c", "cfg", "n", inputs, "2026-01-01T00:00:00Z")
    val b = RunManifest.create("s", "c", "cfg", "n", inputs, "2030-12-31T23:59:59Z")
    assertEquals(a.map(_.runId), b.map(_.runId))
  }

  test("graph edge ID: undirected endpoints are symmetric, directed are not") {
    val undirected =
      GraphEdgeId.of(EdgeClass.CoauthoredWith, researcherA, researcherB, "p", Seq("w1"))
    assertEquals(
      undirected,
      GraphEdgeId.of(EdgeClass.CoauthoredWith, researcherB, researcherA, "p", Seq("w1"))
    )
    val directed = GraphEdgeId.of(EdgeClass.Authored, researcherA, workId, "p", Seq("w1"))
    assertNotEquals(
      directed,
      GraphEdgeId.of(EdgeClass.Authored, workId, researcherA, "p", Seq("w1"))
    )
    assertNotEquals(
      directed,
      GraphEdgeId.of(EdgeClass.DerivedFrom, researcherA, workId, "p", Seq("w1"))
    )
  }

  test("graph edge ID: evidence is a set (order and duplicates do not matter), content does") {
    val e = (ev: Seq[String]) =>
      GraphEdgeId.of(EdgeClass.CoauthoredWith, researcherA, researcherB, "p", ev)
    assertEquals(e(Seq("w1", "w2")), e(Seq("w2", "w1", "w1")))
    assertNotEquals(e(Seq("w1", "w2")), e(Seq("w1")))
    assertNotEquals(e(Seq("w1")), e(Nil))
  }

  test("evidence ID distinguishes absent from empty, and different paths") {
    val none = EvidenceId.of(EvidenceType.GraphPath, None, "u", None, None)
    val someEmpty = EvidenceId.of(EvidenceType.GraphPath, Some(""), "u", None, None)
    assertNotEquals(none, someEmpty)
    val p1 = EvidenceId.of(EvidenceType.GraphPath, None, "u", None, Some(Vector("a", "b")))
    val p2 = EvidenceId.of(EvidenceType.GraphPath, None, "u", None, Some(Vector("a", "b", "c")))
    val p3 = EvidenceId.of(EvidenceType.GraphPath, None, "u", None, Some(Vector.empty))
    assertEquals(Set(none, p1, p2, p3).size, 4)
    assertNotEquals(EvidenceId.of(EvidenceType.TextChunk, None, "u", None, None), none)
  }

  test("chunk and profile IDs: text, ordinal and kind all matter") {
    val h1 = Hashing.textHash("some text")
    val h2 = Hashing.textHash("other text")
    val c = ChunkId.chunk("researcher:x", "v1", "abstract", Some(0), h1)
    assertNotEquals(c, ChunkId.chunk("researcher:x", "v1", "abstract", Some(0), h2))
    assertNotEquals(c, ChunkId.chunk("researcher:x", "v1", "abstract", Some(1), h1))
    assertNotEquals(c, ChunkId.chunk("researcher:x", "v1", "abstract", None, h1))
    assertNotEquals(c, ChunkId.chunk("researcher:x", "v2", "abstract", Some(0), h1))
    assert(ChunkId.chunk("e", "v", "d", None, h1).exists(IdKinds.Chunk.isValid))
    assert(ChunkId.profile("e", "v", "d", None, h1).exists(IdKinds.Profile.isValid))
    assertEquals(left(ChunkId.chunk("e", "v", "d", None, "not-a-hash")), List("id.input"))
  }

  test("bundle ID does not depend on retrieval order") {
    assertEquals(
      BundleId.of("q", Seq("evidence:v1:b", "evidence:v1:a")),
      BundleId.of("q", Seq("evidence:v1:a", "evidence:v1:b"))
    )
    assertNotEquals(BundleId.of("q", Seq("x")), BundleId.of("q2", Seq("x")))
  }

  test("run path token has no colon and keeps the version") {
    val tok = RunId.pathToken(runId)
    assertEquals(tok, Right(runId.stripPrefix("run:").replace(':', '-')))
    assert(tok.toOption.get.startsWith("v1-"))
    assert(!tok.toOption.get.contains(":"))
    assert(RunId.pathToken("run:v1:xyz").isLeft)
  }

  // ---- validators ---------------------------------------------------------------------------------

  private val hex = "0123456789abcdef" * 4

  test("validators accept well-formed IDs of every kind") {
    val good: List[(IdKind, String)] = List(
      IdKinds.Work -> "work:dblp:journals/jacm/Smith20",
      IdKinds.Work -> "work:doi:10.1000/xyz123",
      IdKinds.Work -> s"work:sc:v1:$hex",
      IdKinds.Work -> "work:semantic_scholar:abc123",
      IdKinds.Researcher -> "researcher:orcid:0000-0002-1825-0097",
      IdKinds.Researcher -> "researcher:orcid:0000-0002-1694-233X",
      IdKinds.Researcher -> s"researcher:sc:v1:$hex",
      IdKinds.Mention -> s"mention:v1:$hex",
      IdKinds.CoauthorEdge -> s"coedge:v1:$hex",
      IdKinds.GraphEdge -> s"gedge:v1:$hex",
      IdKinds.Evidence -> s"evidence:v1:$hex",
      IdKinds.Chunk -> s"chunk:v1:$hex",
      IdKinds.Profile -> s"profile:v1:$hex",
      IdKinds.Run -> s"run:v1:$hex",
      IdKinds.Bundle -> s"bundle:v1:$hex",
      IdKinds.Venue -> "venue:dblp:journals/jacm",
      IdKinds.Institution -> "inst:openalex:I123",
      IdKinds.Topic -> "topic:openalex:T1",
      IdKinds.DatasetSnapshot -> "snapshot:dblp:2025-01-01"
    )
    good.foreach((k, id) => assert(k.isValid(id), s"${k.name}: $id"))
  }

  test("validators reject malformed IDs of every kind") {
    val bad: List[(IdKind, String)] = List(
      IdKinds.Work -> "",
      IdKinds.Work -> "work:",
      IdKinds.Work -> "work:DBLP:x", // namespace must be lowercase
      IdKinds.Work -> "work:dblp:has space",
      IdKinds.Work -> "work:dblp:tab\there",
      IdKinds.Work -> "work:doi:10.1000/ABC", // DOI must be lowercase
      IdKinds.Work -> "work:doi:11.1000/x", // not a DOI
      IdKinds.Work -> s"work:sc:v1:${hex.take(63)}", // short hash
      IdKinds.Work -> s"work:sc:v1:${hex.toUpperCase}",
      IdKinds.Work -> "dblp:journals/x",
      IdKinds.Researcher -> "researcher:orcid:0000-0002-1825-0096", // bad checksum
      IdKinds.Researcher -> "researcher:orcid:0000000218250097", // no hyphens
      IdKinds.Researcher -> "researcher:orcid:0000-0002-1825-009x", // lowercase x
      IdKinds.Researcher -> s"researcher:sc:v2:$hex",
      IdKinds.Researcher -> s"researcher:sc:v1:${hex}0",
      IdKinds.Researcher -> "researcher:openalex:A1",
      IdKinds.Mention -> "mention:v1:abc",
      IdKinds.CoauthorEdge -> s"edge:v1:$hex",
      IdKinds.Run -> s"run:v2:$hex",
      IdKinds.Run -> s"run:v1:${hex.take(60)}",
      IdKinds.Venue -> "venue:DBLP:x",
      IdKinds.DatasetSnapshot -> "snapshot:dblp:"
    )
    bad.foreach((k, id) => assert(!k.isValid(id), s"${k.name} should reject: $id"))
    assert(!IdKinds.Work.isValid(null))
  }

  test("factories only produce IDs their own validator accepts") {
    assert(WorkId.dblp("journals/x/Y1").exists(IdKinds.Work.isValid))
    assert(WorkId.doi("10.1000/ABC.1").exists(IdKinds.Work.isValid))
    assert(ResearcherId.fromOrcid(orcid).exists(IdKinds.Researcher.isValid))
    assert(ResearcherId.scholarChain("k").exists(IdKinds.Researcher.isValid))
    assert(MentionId.of(workId, 7).exists(IdKinds.Mention.isValid))
    assertEquals(left(WorkId.dblp("has space")), List("id.malformed"))
    assertEquals(left(WorkId.dblp("  ")), List("id.input"))
    assertEquals(left(MentionId.of(workId, 0)), List("id.input"))
    assertEquals(left(MentionId.of("bad", 1)), List("id.malformed"))
  }

  // ---- DOI and ORCID --------------------------------------------------------------------------------

  test("DOI normalisation: lowercase, URL and doi: prefixes removed") {
    assertEquals(WorkId.normalizeDoi("https://doi.org/10.1000/ABC.1"), Right("10.1000/abc.1"))
    assertEquals(WorkId.normalizeDoi("http://dx.doi.org/10.1000/ABC.1"), Right("10.1000/abc.1"))
    assertEquals(WorkId.normalizeDoi("doi:10.1000/ABC.1"), Right("10.1000/abc.1"))
    assertEquals(WorkId.doi(" 10.1000/XYZ123 "), Right("work:doi:10.1000/xyz123"))
    assertEquals(left(WorkId.normalizeDoi("not-a-doi")), List("doi.malformed"))
    assertEquals(left(WorkId.normalizeDoi("10.")), List("doi.malformed"))
  }

  test("ORCID checksum: the documented example and other valid iDs") {
    assert(Orcid.hasValidChecksum("0000-0002-1825-0097"))
    assert(Orcid.hasValidChecksum("0000-0001-5109-3700"))
    assert(Orcid.hasValidChecksum("0000-0002-1694-233X")) // check character X (value 10)
  }

  test("ORCID checksum: single-digit changes and transpositions are caught") {
    assert(!Orcid.hasValidChecksum("0000-0002-1825-0096"))
    assert(!Orcid.hasValidChecksum("0000-0002-1825-0098"))
    assert(!Orcid.hasValidChecksum("0000-0002-1825-0079")) // last two digits swapped
    assert(!Orcid.hasValidChecksum("0000-0003-1825-0097")) // body digit changed
    assert(!Orcid.hasValidChecksum("0000-0002-1694-2330")) // X replaced by 0
    assert(!Orcid.hasValidChecksum("0000-0002-1825-009")) // too short
    assert(!Orcid.hasValidChecksum("0000-0002-1825-00977"))
    assert(!Orcid.hasValidChecksum("0000-0002-1825-009x")) // canonical form is uppercase
    assert(!Orcid.hasValidChecksum(null))
  }

  test("ORCID check character computation") {
    assertEquals(Orcid.checkChar("000000021825009"), '7')
    assertEquals(Orcid.checkChar("000000021694233"), 'X')
  }

  test("ORCID normalisation accepts URLs and lowercase x, and rejects bad checksums") {
    assertEquals(
      Orcid.normalize("https://orcid.org/0000-0002-1825-0097"),
      Right("0000-0002-1825-0097")
    )
    assertEquals(Orcid.normalize("orcid.org/0000-0002-1825-0097"), Right("0000-0002-1825-0097"))
    assertEquals(Orcid.normalize(" 0000-0002-1694-233x "), Right("0000-0002-1694-233X"))
    assertEquals(left(Orcid.normalize("0000-0002-1825-0096")), List("orcid.malformed"))
    assertEquals(left(Orcid.normalize(null)), List("orcid.malformed"))
    assertEquals(
      ResearcherId.fromOrcid("https://orcid.org/0000-0002-1825-0097"),
      Right("researcher:orcid:0000-0002-1825-0097")
    )
    assertEquals(left(ResearcherId.fromOrcid("0000-0002-1825-0096")), List("orcid.malformed"))
  }
