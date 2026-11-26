package io.scholarchain.hadoop

import io.scholarchain.core.*

import TestSupport.*

class DedupSuite extends munit.FunSuite:

  private def work(key: String, title: String, authors: List[String]): WorkRecord =
    val wid = WorkId.dblp(key).toOption.get
    val ms = authors.zipWithIndex.map { (n, i) =>
      AuthorMention(
        MentionId.of(wid, i + 1).toOption.get,
        wid,
        i + 1,
        n,
        TextNorm.normalizeName(n),
        provenance = Params.prov("dblp", key, SchemaVersions.AuthorMention)
      )
    }.toVector
    WorkRecord(
      wid,
      SourceType.Dblp,
      key,
      title,
      TextNorm.normalizeTitle(title),
      Some(2020),
      None,
      None,
      None,
      None,
      None,
      Vector.empty,
      Vector.empty,
      ms,
      None,
      Params.prov("dblp", key, SchemaVersions.Work)
    )

  private def routeKey(w: WorkRecord): String =
    Route.key(DatasetContracts.normalizedWorks, "dblp", w.workId)

  private def datasets(o: Out): Map[String, Int] =
    o.emits.toVector
      .map(e => Route.parse(e._1).get._1)
      .groupBy(identity)
      .view
      .mapValues(_.size)
      .toMap

  test("a winning work also writes its mentions and its publication team") {
    val w = work("a/1", "T", List("A One", "B Two", "C Three"))
    val o = DedupProcessor.reduce(routeKey(w), List(Codec.write(w)), Params)
    assertEquals(
      datasets(o),
      Map("normalized-works" -> 1, "author-mentions" -> 3, "publication-teams" -> 1)
    )
    assertEquals(o.tally.get(Ctr.Works), 1L)
    assertEquals(o.tally.get(Ctr.Mentions), 3L)
    assertEquals(o.tally.get(Ctr.Teams), 1L)
    assertEquals(o.tally.get(Ctr.Accepted), 1L)
    assertEquals(o.tally.get(Ctr.Duplicate), 0L)
    val team = o.emits.collectFirst {
      case (k, v) if k.startsWith("publication-teams") =>
        Codec.parse[PublicationTeam](v).toOption.get
    }.get
    assertEquals(team.teamSize, 3)
    assertEquals(team.authors.map(_.position), Vector(1, 2, 3))
  }

  test("a work without authors has no team") {
    val w = work("a/2", "T", Nil)
    val o = DedupProcessor.reduce(routeKey(w), List(Codec.write(w)), Params)
    assertEquals(datasets(o), Map("normalized-works" -> 1))
    assertEquals(o.tally.get("works_without_authors"), 1L)
  }

  test("identical copies are duplicates: one kept, counted, and written as a reject") {
    val w = work("a/1", "T", List("A One", "B Two"))
    val j = Codec.write(w)
    val o = DedupProcessor.reduce(routeKey(w), List(j, j, j), Params)
    assertEquals(o.tally.get(Ctr.Duplicate), 2L)
    assertEquals(o.tally.get("duplicate.normalized-works"), 2L)
    assertEquals(o.tally.get(Ctr.Conflict), 0L)
    assertEquals(o.tally.get(Ctr.Works), 1L)
    assertEquals(rejects(Seq(o)).map(_.reasonCode), Vector(Reason.DuplicateKey))
  }

  test("dedup streams repeated values and fails closed on excessive distinct variants") {
    val w = work("a/1", "T", List("A One"))
    val key = routeKey(w)
    val value = Codec.write(w)
    val repeated = DedupProcessor.reduceStream(key, Iterator.fill(100000)(value), Params)
    assertEquals(repeated.tally.get(Ctr.Duplicate), 99999L)
    assertEquals(works(Seq(repeated)).size, 1)
    val error = intercept[IllegalStateException] {
      val variants = Iterator.range(0, DedupProcessor.MaxDedupVariants + 1).map(_.toString)
      DedupProcessor.reduceStream(key, variants, Params)
    }
    assert(error.getMessage.contains("dedup variation limit"))
  }

  test("differing copies are a conflict: the smallest JSON wins whatever the arrival order") {
    val a = work("a/1", "Alpha", List("A One"))
    val b = work("a/1", "Beta", List("A One", "B Two"))
    val ja = Codec.write(a)
    val jb = Codec.write(b)
    val o1 = DedupProcessor.reduce(routeKey(a), List(ja, jb), Params)
    val o2 = DedupProcessor.reduce(routeKey(a), List(jb, ja), Params)
    assertEquals(o1.emits.toList, o2.emits.toList)
    assertEquals(o1.tally.get(Ctr.Conflict), 1L)
    assertEquals(o1.tally.get("conflict.normalized-works"), 1L)
    val kept = works(Seq(o1))
    assertEquals(kept.map(_.title), Vector(List("Alpha", "Beta").min))
    // no orphan mentions of the losing copy: the team has the winner's size
    assertEquals(o1.tally.get(Ctr.Mentions), kept.head.authors.size.toLong)
    val r = rejects(Seq(o1))
    assertEquals(r.map(_.reasonCode), Vector(Reason.ConflictingDuplicate))
    assert(r.head.rawSnippet.exists(_.contains(if kept.head.title == "Alpha" then "Beta"
    else "Alpha")))
  }

  test("dimension records repeat by design: counted, no reject") {
    val v = Venue(
      "venue:dblp:conf/x",
      "X",
      "x",
      None,
      None,
      Params.prov("dblp", "venue:dblp:conf/x", SchemaVersions.Venue)
    )
    val k = Route.key(DatasetContracts.venues, "dblp", v.venueId)
    val o = DedupProcessor.reduce(k, List(Codec.write(v), Codec.write(v)), Params)
    assertEquals(o.tally.get("duplicate.venues"), 1L)
    assertEquals(rejects(Seq(o)), Vector.empty)
    assertEquals(o.emits.size, 1)
  }

  test("a conflicting dimension is counted and the smallest kept, without a reject") {
    val prov = Params.prov("openalex", "inst:openalex:I1", SchemaVersions.Institution)
    val a = Institution(
      "inst:openalex:I1",
      "Alpha U",
      "alpha u",
      None,
      scala.collection.immutable.SortedMap.empty,
      prov
    )
    val b = a.copy(name = "Beta U")
    val k = Route.key(DatasetContracts.institutions, "openalex", a.institutionId)
    val o = DedupProcessor.reduce(k, List(Codec.write(b), Codec.write(a)), Params)
    assertEquals(o.tally.get("conflict.institutions"), 1L)
    assertEquals(rejects(Seq(o)), Vector.empty)
    assert(o.emits.head._2.contains("Alpha U"))
  }

  test("partitioner is a pure function of the key") {
    val p = new StablePartitioner
    val k = new org.apache.hadoop.io.Text("coauthor-pairs\u0001dblp\u0001x")
    val v = new org.apache.hadoop.io.Text("")
    val first = p.getPartition(k, v, 7)
    assert(first >= 0 && first < 7)
    assertEquals(p.getPartition(new org.apache.hadoop.io.Text(k.toString), v, 7), first)
    assertEquals("work".hashCode & Int.MaxValue, 3655441) // String.hashCode is specified by the JLS
  }
end DedupSuite
