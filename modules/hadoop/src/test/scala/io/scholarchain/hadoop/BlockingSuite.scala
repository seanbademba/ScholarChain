package io.scholarchain.hadoop

import io.scholarchain.core.*

import TestSupport.*

class BlockingSuite extends munit.FunSuite:

  private def cands(o: Out): Vector[MatchCandidate] =
    o.emits.toVector.collect {
      case (k, v) if k.startsWith("match-candidates\u0001") =>
        Codec.parse[MatchCandidate](v).toOption.get
    }

  private def mention(
      wid: String,
      pos: Int,
      raw: String,
      src: String = "dblp",
      orcid: Option[String] = None
  ): AuthorMention =
    AuthorMention(
      MentionId.of(wid, pos).toOption.get,
      wid,
      pos,
      raw,
      TextNorm.normalizeName(raw),
      orcid,
      provenance = Params.prov(src, wid, SchemaVersions.AuthorMention)
    )

  private def nameValue(m: AuthorMention): String =
    Blocking
      .mapMention(Codec.write(m), Params)
      .emits
      .collectFirst { case (k, v) if k.startsWith("name-block") => v }
      .get

  test("name block keys: last token plus first initial, suffix and accents ignored") {
    assertEquals(TextNorm.nameBlockKey(TextNorm.normalizeName("He Bai 0002")), Some("bai|h"))
    assertEquals(TextNorm.nameBlockKey(TextNorm.normalizeName("Björn Ruiz-López")), Some("lopez|b"))
    assertEquals(TextNorm.nameBlockKey(TextNorm.normalizeName("Madonna")), Some("madonna|"))
    assertEquals(TextNorm.nameBlockKey(""), None)
  }

  test("exact-doi: works that share a DOI across sources become work-to-work candidates") {
    val vals = List(
      "W\twork:dblp:a/1\tdblp",
      "W\twork:crossref:10.1/x\tcrossref",
      "W\twork:openalex:W1\topenalex"
    )
    val key = Blocking.blockKey(BlockingKeyTypes.ExactDoi, "10.1/x")
    val o = Blocking.reduce(key, vals.reverse, Params)
    val cs = cands(o)
    assertEquals(cs.size, 3)
    cs.foreach { c =>
      assertEquals(c.kind, MatchCandidateKind.WorkToWork)
      assertEquals(c.blockingKeyType, "exact-doi")
      assertEquals(c.exactIdentifierEvidence.toMap, Map("doi" -> "10.1/x"))
      assertEquals(c.candidateBlockSize, 3)
      assertEquals(c.provenance.sourceDataset, "derived")
      assertEquals(c.policyVersion, Blocking.PolicyVersion)
      assertEquals(MatchCandidate.validate(c), Nil)
    }
    // arrival order does not change the output
    assertEquals(Blocking.reduce(key, vals, Params).emits.toList, o.emits.toList)
    assertEquals(o.tally.get("candidates.exact-doi"), 3L)
  }

  test("exact-doi: a single work and an identical repeated value yield no candidate") {
    val key = Blocking.blockKey(BlockingKeyTypes.ExactDoi, "10.1/y")
    val o = Blocking.reduce(key, List("W\twork:dblp:a/1\tdblp", "W\twork:dblp:a/1\tdblp"), Params)
    assertEquals(cands(o), Vector.empty)
    assertEquals(o.tally.get("singleton_blocks.exact-doi"), 1L)
  }

  test("exact-orcid: each mention pairs with the ORCID researcher and records registry evidence") {
    val key = Blocking.blockKey(BlockingKeyTypes.ExactOrcid, "0000-0002-1825-0097")
    val m1 = MentionId.of("work:dblp:a/1", 1).toOption.get
    val m2 = MentionId.of("work:openalex:W1", 4).toOption.get
    val withReg =
      cands(Blocking.reduce(key, List(s"M\t$m1\tdblp", s"M\t$m2\topenalex", "R"), Params))
    assertEquals(withReg.size, 2)
    withReg.foreach { c =>
      assertEquals(c.kind, MatchCandidateKind.MentionToExternalResearcher)
      assertEquals(c.rightId, "researcher:orcid:0000-0002-1825-0097")
      assertEquals(c.exactIdentifierEvidence.get("orcid_registry"), Some("true"))
      assertEquals(c.candidateBlockSize, 3) // two mentions plus the researcher
      assertEquals(c.sourceDatasets.size, 1)
    }
    val noReg = cands(Blocking.reduce(key, List(s"M\t$m1\tdblp"), Params))
    assertEquals(noReg.map(_.exactIdentifierEvidence("orcid_registry")), Vector("false"))
    assertEquals(cands(Blocking.reduce(key, List("R"), Params)), Vector.empty)
  }

  test("name-block: same normalized name on different works, never the same work") {
    val a = mention("work:dblp:a/1", 1, "Wei Wang 0001")
    val b = mention("work:dblp:a/2", 3, "Wei Wang 0002")
    val c = mention("work:crossref:10.1/x", 2, "Wéi Wang", "crossref")
    val sameWork =
      mention("work:dblp:a/1", 2, "Wei Wang") // same paper as `a`: not a candidate with it
    val key = Blocking.blockKey(BlockingKeyTypes.NameBlock, "wang|w")
    val o = Blocking.reduce(key, List(a, b, c, sameWork).map(nameValue), Params)
    val cs = cands(o)
    assertEquals(cs.size, 5) // C(4,2) = 6 minus the (a, sameWork) pair
    assert(cs.forall(_.candidateBlockSize == 4))
    assert(cs.forall(_.kind == MatchCandidateKind.MentionToMention))
    assert(!cs.exists(x => Set(x.leftId, x.rightId) == Set(a.mentionId, sameWork.mentionId)))
    val ab = cs.find(x => Set(x.leftId, x.rightId) == Set(a.mentionId, b.mentionId)).get
    assertEquals(ab.features("dblp_suffix_conflict"), 1.0) // 0001 vs 0002 are different DBLP people
    assertEquals(ab.features("name_exact"), 1.0)
    assertEquals(ab.features("same_source"), 1.0)
    val ac = cs.find(x => Set(x.leftId, x.rightId) == Set(a.mentionId, c.mentionId)).get
    assertEquals(ac.features("same_source"), 0.0)
    assertEquals(ac.sourceDatasets, Vector("crossref", "dblp"))
    assertEquals(ac.provenance.sourceDataset, "derived")
    cs.foreach(x => assertEquals(MatchCandidate.validate(x), Nil))
  }

  test("name-block features: ORCID conflict and equality, token overlap") {
    val a = mention("work:dblp:a/1", 1, "Jim Lee", orcid = Some("0000-0002-1825-0097"))
    val b = mention("work:dblp:a/2", 1, "Jim Lee", orcid = Some("0000-0002-1694-233X"))
    val c = mention("work:dblp:a/3", 1, "J Lee", orcid = Some("0000-0002-1825-0097"))
    val key = Blocking.blockKey(BlockingKeyTypes.NameBlock, "lee|j")
    val cs = cands(Blocking.reduce(key, List(a, b, c).map(nameValue), Params))
    def f(x: AuthorMention, y: AuthorMention) =
      cs.find(k => Set(k.leftId, k.rightId) == Set(x.mentionId, y.mentionId)).get.features
    assertEquals(f(a, b)("orcid_conflict"), 1.0)
    assertEquals(f(a, c)("orcid_equal"), 1.0)
    assertEquals(f(a, c)("name_exact"), 0.0)
    assertEqualsDouble(f(a, c)("token_jaccard"), 1.0 / 3.0, 1e-9) // {jim, lee} vs {j, lee}
  }

  test("oversized-block cap: no candidates, a counter and a reject that records the size") {
    val p = Params.copy(maxBlockSize = 5)
    val ms = (1 to 6).map(i => mention(s"work:dblp:a/$i", 1, "Li Wang"))
    val key = Blocking.blockKey(BlockingKeyTypes.NameBlock, "wang|l")
    val o = Blocking.reduce(key, ms.map(nameValue), p)
    assertEquals(cands(o), Vector.empty)
    assertEquals(o.tally.get(Ctr.OversizeBlock), 1L)
    assertEquals(o.tally.get("oversize_block.name-block"), 1L)
    val r = rejects(Seq(o)).head
    assertEquals(r.reasonCode, Reason.OversizeBlock)
    assertEquals(r.rawSnippet, Some("blockSize=6"))
    // exactly at the cap is expanded: 5 members, 10 pairs
    val ok = Blocking.reduce(key, ms.take(5).map(nameValue), p)
    assertEquals(cands(ok).size, 10)
    assertEquals(ok.tally.get(Ctr.OversizeBlock), 0L)
  }

  test("streaming reduce: a huge block is counted with the true size, never fully buffered") {
    val p = Params.copy(maxBlockSize = 5)
    val key = Blocking.blockKey(BlockingKeyTypes.ExactDoi, "10.1/huge")
    var pulled = 0
    val it = Iterator.range(0, 100000).map { i =>
      pulled += 1
      s"W\twork:dblp:a/$i\tdblp"
    }
    val o = Blocking.reduceStream(key, it, p)
    assertEquals(pulled, 100000) // consumed once, as a stream
    assertEquals(cands(o), Vector.empty)
    assertEquals(rejects(Seq(o)).head.rawSnippet, Some("blockSize=100000"))
    assertEquals(o.maxima("block.exact-doi"), 100000L)
    // ORCID block: mentions plus the researcher
    val ok = Blocking.blockKey(BlockingKeyTypes.ExactOrcid, "0000-0002-1825-0097")
    val oo = Blocking.reduceStream(
      ok,
      Iterator.range(0, 50).map(i => s"M\tmention:x:$i\tdblp") ++ Iterator("R"),
      p
    )
    assertEquals(rejects(Seq(oo)).head.rawSnippet, Some("blockSize=51"))
  }

  test("streaming reduce: within the cap the output is byte-identical for any arrival order") {
    val p = Params.copy(maxBlockSize = 50)
    val ms = (1 to 8).map(i => mention(s"work:dblp:a/$i", 1, "Li Wang")).map(nameValue)
    val key = Blocking.blockKey(BlockingKeyTypes.NameBlock, "wang|l")
    val a = Blocking.reduceStream(key, ms.iterator, p)
    val b = Blocking.reduceStream(key, (ms.reverse ++ ms).iterator, p) // order and duplicates
    assertEquals(a.emits.toList, b.emits.toList)
    assertEquals(cands(a).size, 28)
    assertEquals(a.maxima("block.name-block"), 8L)
  }

  test("an oversized exact-doi block is capped the same way") {
    val p = Params.copy(maxBlockSize = 2)
    val key = Blocking.blockKey(BlockingKeyTypes.ExactDoi, "10.1/z")
    val o = Blocking.reduce(key, (1 to 3).map(i => s"W\twork:dblp:a/$i\tdblp"), p)
    assertEquals(cands(o), Vector.empty)
    assertEquals(o.tally.get("oversize_block.exact-doi"), 1L)
  }

  test(
    "map side: works emit a DOI key, mentions emit name and ORCID keys, bad lines are rejected"
  ) {
    val w = works(Seq(EnrichmentProcessor.crossref(0L, lines(CrossrefSample).head, Params))).head
    val ow = Blocking.mapWork(Codec.write(w), Params)
    assertEquals(ow.emits.toVector.map(_._1), Vector("exact-doi\u0001" + w.doi.get))
    val m = mention("work:dblp:a/1", 1, "Ana Ruiz", orcid = Some("0000-0002-1825-0097"))
    val om = Blocking.mapMention(Codec.write(m), Params)
    assertEquals(
      om.emits.map(_._1).toSet,
      Set("exact-orcid\u00010000-0002-1825-0097", "name-block\u0001ruiz|a")
    )
    val bad = Blocking.mapMention("{}", Params)
    assertEquals(rejects(Seq(bad)).map(_.reasonCode), Vector(Reason.SchemaFailure))
  }
end BlockingSuite
