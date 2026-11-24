package io.scholarchain.hadoop

import io.scholarchain.core.*

import TestSupport.*

class PairSuite extends munit.FunSuite:

  private def team(n: Int, id: String = "t/1"): PublicationTeam =
    val wid = WorkId.dblp(id).toOption.get
    val authors = (1 to n).toVector.map { i =>
      TeamAuthor(i, MentionId.of(wid, i).toOption.get, s"author $i", None)
    }
    PublicationTeam(
      wid,
      Some(2020),
      None,
      n,
      authors,
      Params.prov("dblp", id, SchemaVersions.PublicationTeam)
    )

  private def run(t: PublicationTeam, p: JobParams = Params): Out =
    PairProcessor.process(Codec.write(t), p)

  private def pairs(o: Out): Vector[CoauthorPairCandidate] =
    o.emits.toVector.collect {
      case (k, v) if k.startsWith("coauthor-pairs\u0001") =>
        Codec.parse[CoauthorPairCandidate](v).toOption.get
    }

  test("hand-checkable papers: 1, 2, 3 and 4 authors give 0, 1, 3 and 6 pairs") {
    for (n, expected) <- List(1 -> 0, 2 -> 1, 3 -> 3, 4 -> 6) do
      val o = run(team(n))
      assertEquals(pairs(o).size, expected, s"n=$n")
      assertEquals(o.tally.get(Ctr.Pairs), expected.toLong)
  }

  test("a 3-author paper expands to exactly the three unordered pairs, in position terms") {
    val t = team(3)
    val ps = pairs(run(t))
    val positions = ps.map(p => Set(p.positionA, p.positionB))
    assertEquals(positions.toSet, Set(Set(1, 2), Set(1, 3), Set(2, 3)))
    ps.foreach { p =>
      assertEquals(p.workId, t.workId)
      assertEquals(p.year, Some(2020))
      assertEquals(p.teamSize, 3)
      assertEquals(p.provenance.sourceRecordId, "t/1")
      assertEquals(p.provenance.runId, Params.runId)
      assertEquals(CoauthorPairCandidate.validate(p), Nil)
    }
  }

  test("a 20-author team gives 190 pairs and a 22-author team 231, all distinct and ordered") {
    for (n, expected) <- List(20 -> 190, 22 -> 231) do
      val ps = pairs(run(team(n)))
      assertEquals(ps.size, expected)
      assertEquals(ps.map(p => (p.mentionA, p.mentionB)).distinct.size, expected)
      assert(ps.forall(p => PairOrder.lt(p.mentionA, p.mentionB)))
  }

  test("the real 33-author team (conf/isscc/JiaoHJSHYLCCLHY20) gives exactly 528 pairs") {
    val w = works(dblpOut(DblpSample)).find(_.sourceRecordId == "conf/isscc/JiaoHJSHYLCCLHY20").get
    assertEquals(w.authors.size, 33)
    val t = Teams.of(w).get
    val o = run(t)
    assertEquals(pairs(o).size, 528)
    assertEquals(o.tally.get(Ctr.Pairs), 528L)
    assertEquals(Pairs.expansionCount(33), 528L)
  }

  test("a team above max-team-size is counted and rejected, never silently dropped or expanded") {
    val p = Params.copy(maxTeamSize = 10)
    val o = run(team(12), p)
    assertEquals(pairs(o), Vector.empty)
    assertEquals(o.tally.get(Ctr.OversizeTeam), 1L)
    assertEquals(o.tally.get(Ctr.PairsSuppressed), 66L)
    val r = rejects(Seq(o))
    assertEquals(r.map(_.reasonCode), Vector(Reason.OversizeTeam))
    assertEquals(r.head.rawSnippet, Some("teamSize=12"))
    assertEquals(r.head.provenance.sourceRecordId, WorkId.dblp("t/1").toOption.get)
    // exactly at the bound is still expanded
    assertEquals(pairs(run(team(10), p)).size, 45)
  }

  test("a team line that is not a valid PublicationTeam is rejected with a schema failure") {
    val o = PairProcessor.process("""{"workId":"nope"}""", Params)
    assertEquals(rejects(Seq(o)).map(_.reasonCode), Vector(Reason.SchemaFailure))
    assertEquals(o.tally.get(Ctr.SchemaFailure), 1L)
  }
end PairSuite
