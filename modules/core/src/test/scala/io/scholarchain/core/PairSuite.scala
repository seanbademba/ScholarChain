package io.scholarchain.core

import Fixtures.*

class PairSuite extends munit.FunSuite:

  private def ids(n: Int): Vector[String] = (1 to n).toVector.map(i => f"researcher:sc:v1:$i%064x")

  private def codes(v: Validated[?]): List[String] = v.left.toOption.toList.flatten.map(_.code)

  // ---- the total order ------------------------------------------------------------------------

  test("order is unsigned UTF-8 byte order, not UTF-16 code unit order") {
    val bmp = "～" // U+FF5E, UTF-8 EF BD 9E, one UTF-16 unit 0xFF5E
    val astral = "😀" // U+1F600, UTF-8 F0 9F 98 80, UTF-16 units D83D DE00
    assert(astral.compareTo(bmp) < 0, "UTF-16 order puts the astral character first")
    assert(PairOrder.lt(bmp, astral), "UTF-8 byte order puts the BMP character first")
    assertEquals(CanonicalPair.of(astral, bmp), Right(CanonicalPair(bmp, astral)))
  }

  test("order: ASCII, prefix and case rules") {
    assert(PairOrder.lt("a", "b"))
    assert(PairOrder.lt("a", "aa")) // a prefix sorts first
    assert(PairOrder.lt("Z", "a")) // uppercase before lowercase
    assertEquals(PairOrder.compare("same", "same"), 0)
  }

  test("order is a total order: antisymmetric and transitive on a mixed sample") {
    val sample =
      List("a", "B", "é", "z", "éa", "日本", "😀", "researcher:sc:é", "researcher:sc:z", "")
    for x <- sample; y <- sample do
      assertEquals(math.signum(PairOrder.compare(x, y)), -math.signum(PairOrder.compare(y, x)))
    for x <- sample; y <- sample; z <- sample do
      if PairOrder.compare(x, y) <= 0 && PairOrder.compare(y, z) <= 0 then
        assert(PairOrder.compare(x, z) <= 0)
  }

  test("non-ASCII IDs are ordered by UTF-8 bytes (é is 0xC3 0xA9, after z)") {
    assertEquals(
      CanonicalPair.of("researcher:sc:é", "researcher:sc:z"),
      Right(CanonicalPair("researcher:sc:z", "researcher:sc:é"))
    )
    assertEquals(
      CanonicalPair.of("researcher:sc:z", "researcher:sc:é"),
      Right(CanonicalPair("researcher:sc:z", "researcher:sc:é"))
    )
  }

  // ---- canonical pairs ------------------------------------------------------------------------

  test("a pair is canonical whichever way it is given") {
    assertEquals(CanonicalPair.of("b", "a"), Right(CanonicalPair("a", "b")))
    assertEquals(CanonicalPair.of("a", "b"), Right(CanonicalPair("a", "b")))
  }

  test("self-pairs and blank members are rejected") {
    assertEquals(codes(CanonicalPair.of("a", "a")), List("pair.self"))
    assertEquals(codes(CanonicalPair.of("", "a")), List("pair.blank"))
    assertEquals(codes(CanonicalPair.of("a", null)), List("pair.blank"))
  }

  test("orderErrors distinguishes a > b from a == b") {
    assertEquals(CanonicalPair.orderErrors("p", "a", "b"), Nil)
    assertEquals(CanonicalPair.orderErrors("p", "b", "a").map(_.code), List("pair.order"))
    assertEquals(CanonicalPair.orderErrors("p", "a", "a").map(_.code), List("pair.self"))
  }

  // ---- pair expansion --------------------------------------------------------------------------

  List(1 -> 0, 2 -> 1, 3 -> 3, 5 -> 10, 25 -> 300, 100 -> 4950).foreach { (n, expected) =>
    test(s"a team of $n distinct authors yields exactly n*(n-1)/2 = $expected pairs") {
      val team = ids(n)
      val pairs = Pairs.fromTeam(team).toOption.get
      assertEquals(pairs.size, expected)
      assertEquals(Pairs.expansionCount(n), expected.toLong)
      assertEquals(pairs.distinct.size, pairs.size) // no duplicates
      assert(pairs.forall(p => PairOrder.lt(p.a, p.b))) // ordered, so no self-pair
      assertEquals(
        pairs,
        pairs.sortBy(p => (p.a, p.b))(using Ordering.Tuple2(PairOrder.ordering, PairOrder.ordering))
      )
      // every unordered pair of the team appears exactly once
      val expectedSet = for i <- team.indices; j <- team.indices if i < j
      yield CanonicalPair.of(team(i), team(j)).toOption.get
      assertEquals(pairs.toSet, expectedSet.toSet)
    }
  }

  test("expansion count has no overflow for a very large team") {
    assertEquals(Pairs.expansionCount(100000), 4999950000L)
    assertEquals(Pairs.expansionCount(0), 0L)
    assertEquals(Pairs.expansionCount(-3), 0L)
  }

  test("pairs do not depend on the order in which the team is listed") {
    val team = ids(7)
    val expected = Pairs.fromTeam(team)
    assertEquals(Pairs.fromTeam(team.reverse), expected)
    assertEquals(Pairs.fromTeam(scala.util.Random(7).shuffle(team)), expected)
  }

  test("a team with non-ASCII IDs yields n*(n-1)/2 ordered pairs") {
    val team = Vector(
      "researcher:sc:é",
      "researcher:sc:z",
      "researcher:sc:日本",
      "researcher:sc:😀",
      "researcher:sc:a"
    )
    val pairs = Pairs.fromTeam(team).toOption.get
    assertEquals(pairs.size, 10)
    assert(pairs.forall(p => PairOrder.lt(p.a, p.b)))
    assertEquals(pairs.head, CanonicalPair("researcher:sc:a", "researcher:sc:z"))
    assertEquals(pairs.last, CanonicalPair("researcher:sc:日本", "researcher:sc:😀"))
  }

  test("duplicate members are rejected, or collapsed by the deduplicating variant") {
    val dup = Vector("a", "b", "a")
    assertEquals(codes(Pairs.fromTeam(dup)), List("pair.duplicate"))
    assertEquals(Pairs.fromTeamDeduplicating(dup), Right(Vector(CanonicalPair("a", "b"))))
    assertEquals(Pairs.fromTeamDeduplicating(Vector("a", "a")), Right(Vector.empty))
  }

  test("blank members are rejected") {
    assertEquals(codes(Pairs.fromTeam(Vector("a", ""))), List("pair.blank"))
  }

  test("checkPairs finds duplicates and wrong order in a collection") {
    assertEquals(Pairs.checkPairs(Vector(CanonicalPair("a", "b"), CanonicalPair("a", "c"))), Nil)
    assertEquals(
      Pairs.checkPairs(Vector(CanonicalPair("a", "b"), CanonicalPair("a", "b"))).map(_.code),
      List("pair.duplicate")
    )
    assertEquals(Pairs.checkPairs(Vector(CanonicalPair("b", "a"))).map(_.code), List("pair.order"))
    assertEquals(Pairs.checkPairs(Vector(CanonicalPair("a", "a"))).map(_.code), List("pair.self"))
  }

  // ---- mention-level candidates (what Hadoop emits) ------------------------------------------------

  private def teamOf(n: Int): PublicationTeam =
    val w = workId
    val members =
      (1 to n).toVector.map(p => TeamAuthor(p, ok(MentionId.of(w, p)), s"author $p", None))
    team.copy(teamSize = n, authors = members)

  List(1 -> 0, 2 -> 1, 3 -> 3, 5 -> 10, 25 -> 300).foreach { (n, expected) =>
    test(s"candidates of a $n-author work: $expected valid, unique, canonical pair records") {
      val t = teamOf(n)
      assertEquals(PublicationTeam.validate(t), Nil)
      val cands = Pairs.candidates(t).toVector
      assertEquals(cands.size, expected)
      assertEquals(cands.map(c => (c.mentionA, c.mentionB)).distinct.size, expected)
      cands.foreach { c =>
        assertEquals(CoauthorPairCandidate.validate(c), Nil)
        assertEquals(c.workId, t.workId)
        assertEquals(c.year, t.year)
        assertEquals(c.teamSize, n)
        assertEquals(c.provenance.runId, t.provenance.runId)
        assertEquals(c.provenance.schemaVersion, SchemaVersions.CoauthorPair.current)
      }
      // each author takes part in exactly n-1 pairs
      val appearances = cands
        .flatMap(c => List(c.positionA, c.positionB))
        .groupBy(identity)
        .view
        .mapValues(_.size)
        .toMap
      if n > 1 then assert(appearances.values.forall(_ == n - 1))
    }
  }

  test("candidates are deterministic and independent of the author listing order") {
    val t = teamOf(6)
    val shuffled = t.copy(authors = t.authors.reverse)
    assertEquals(Pairs.candidates(t).toVector, Pairs.candidates(shuffled).toVector)
  }

  test("the fixture team of three gives three pairs that cover the three position pairs") {
    val cands = Pairs.candidates(team).toVector
    assertEquals(
      cands.map(c => Set(c.positionA, c.positionB)).toSet,
      Set(Set(1, 2), Set(1, 3), Set(2, 3))
    )
  }
