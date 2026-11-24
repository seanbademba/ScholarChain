package io.scholarchain.hadoop

import java.nio.file.Files

import io.scholarchain.core.*

import TestSupport.*

class EnrichmentSuite extends munit.FunSuite:

  private def firstLine(p: java.nio.file.Path): String = lines(p).head

  private def recs[A](o: Out, dataset: String)(using c: RecordContract[A]): Vector[A] =
    o.emits.toVector.collect {
      case (k, v) if k.startsWith(dataset + "\u0001") => Codec.parse[A](v).toOption.get
    }

  test("DOI normalization: URL forms, prefix, case") {
    assertEquals(
      WorkId.normalizeDoi("https://doi.org/10.1109/ISSCC19947.2020.9062984"),
      Right("10.1109/isscc19947.2020.9062984")
    )
    assertEquals(WorkId.normalizeDoi("doi: 10.1000/ABC"), Right("10.1000/abc"))
    assert(WorkId.normalizeDoi("not-a-doi").isLeft)
    assert(WorkId.normalizeDoi("   ").isLeft)
  }

  test("ORCID normalization: bare, URL, lower-case x, bad checksum, bad shape") {
    assertEquals(
      Orcid.normalize("https://orcid.org/0000-0002-1825-0097"),
      Right("0000-0002-1825-0097")
    )
    assertEquals(Orcid.normalize(" 0000-0002-1694-233x "), Right("0000-0002-1694-233X"))
    assert(Orcid.normalize("0000-0002-1825-0098").isLeft)
    assert(Orcid.normalize("0000000218250097").isLeft)
    assert(OrcidNormalizer.normalize("garbage").left.exists(_._1 == Reason.InvalidOrcid))
  }

  test("ORCID list mapper on a synthetic fixture: valid ids registered, invalid ones rejected") {
    val fixture =
      lines(java.nio.file.Paths.get(getClass.getResource("/orcid-ids-synthetic.txt").toURI))
    val outs = fixture.zipWithIndex.map((l, i) => Blocking.mapOrcid(i.toLong, l, Params))
    val registered = outs.flatMap(_.emits).map(_._1).filter(_.startsWith("exact-orcid"))
    assertEquals(
      registered,
      Vector(
        "exact-orcid\u00010000-0002-1825-0097",
        "exact-orcid\u00010000-0002-1694-233X",
        "exact-orcid\u00010000-0002-1825-0097"
      )
    )
    val rj = rejects(outs)
    assertEquals(rj.map(_.reasonCode), Vector.fill(2)(Reason.InvalidOrcid))
    assert(rj.forall(_.provenance.sourceDataset == "orcid"))
    assertEquals(outs.map(_.tally.get(Ctr.Input)).sum, 5L) // the blank line is skipped, not counted
  }

  test("real ORCID id list: all 100 ids are valid") {
    val outs = lines(OrcidIds).zipWithIndex.map((l, i) => Blocking.mapOrcid(i.toLong, l, Params))
    assertEquals(outs.flatMap(_.emits).size, 100)
    assertEquals(rejects(outs), Vector.empty)
  }

  test("Crossref normalizer: first real record keeps DOI, authors, affiliation, ORCID") {
    val o = EnrichmentProcessor.crossref(0L, firstLine(CrossrefSample), Params)
    val w = works(Seq(o)).head
    assertEquals(w.workId, "work:crossref:10.1109/isscc19947.2020.9062984")
    assertEquals(w.source, SourceType.Crossref)
    assertEquals(w.doi, Some("10.1109/isscc19947.2020.9062984"))
    assertEquals(w.year, Some(2020))
    assertEquals(w.authors.head.rawName, "Yang Jiao")
    assertEquals(w.authors.head.affiliationRaw, Some("Alibaba,Sunnyvale,CA"))
    assertEquals(w.authors.map(_.position), (1 to w.authors.size).toVector)
    assertEquals(w.provenance.sourceDataset, "crossref")
    assertEquals(w.workType, Some("proceedings-article"))
    assertEquals(Codec.parse[WorkRecord](Codec.write(w)), Right(w))
  }

  test("Crossref: ORCID URL is normalized, missing DOI and malformed JSON are rejected") {
    val line =
      """{"DOI":"10.1000/X.1","title":["T"],"type":"journal-article","issued":{"date-parts":[[2019,5]]},
        |"author":[{"given":"A","family":"B","ORCID":"https://orcid.org/0000-0002-1825-0097"},{"name":"Org Lab"},{"sequence":"x"}]}""".stripMargin
        .replace("\n", "")
    val o = EnrichmentProcessor.crossref(0L, line, Params)
    val w = works(Seq(o)).head
    assertEquals(w.authors.map(_.rawName), Vector("A B", "Org Lab"))
    assertEquals(w.authors.head.orcid, Some("0000-0002-1825-0097"))
    assertEquals(w.year, Some(2019))
    assertEquals(o.tally.get("author_without_name"), 1L)
    val noDoi = EnrichmentProcessor.crossref(5L, """{"title":["T"]}""", Params)
    assertEquals(rejects(Seq(noDoi)).map(_.reasonCode), Vector(Reason.MissingKey))
    assertEquals(noDoi.tally.get(Ctr.MissingKey), 1L)
    val bad = EnrichmentProcessor.crossref(9L, "{not json", Params)
    assertEquals(rejects(Seq(bad)).map(_.reasonCode), Vector(Reason.MalformedJson))
    assert(rejects(Seq(bad)).head.provenance.sourceRecordId.startsWith("nokey:9:"))
  }

  test("OpenAlex work normalizer: ids, DOI, ORCID, institutions, venue and topics") {
    val o = EnrichmentProcessor.openAlexWork(0L, firstLine(OpenAlexWorks), Params)
    val w = works(Seq(o)).head
    assertEquals(w.workId, "work:openalex:W3016082253")
    assertEquals(w.doi, Some("10.1109/isscc19947.2020.9062984"))
    assertEquals(w.authors.head.sourceAuthorId, Some("A5100295734"))
    assertEquals(w.authors.head.orcid, Some("0009-0004-8607-5819"))
    assertEquals(w.authors.head.rawName, "Yang Jiao")
    assert(w.venueId.exists(_.startsWith("venue:openalex:S")))
    assertEquals(w.provenance.sourceDataset, "openalex")
    assertEquals(recs[Venue](o, "venues").size, 1)
    assertEquals(recs[Topic](o, "topics").map(_.topicId).toSet, w.topicIds.toSet)
    assert(w.topicIds.nonEmpty)
    recs[Institution](o, "institutions").foreach(i =>
      assert(i.institutionId.startsWith("inst:openalex:I"))
    )
    w.authors
      .flatMap(_.institutionId)
      .foreach(id => assert(recs[Institution](o, "institutions").exists(_.institutionId == id)))
  }

  test("OpenAlex author profile: institutions only, missing id rejected") {
    val o = EnrichmentProcessor.openAlexAuthor(0L, firstLine(OpenAlexAuthors), Params)
    val is = recs[Institution](o, "institutions")
    assert(is.nonEmpty)
    assertEquals(o.tally.get("authors_with_orcid"), 1L)
    assert(is.forall(_.provenance.sourceDataset == "openalex"))
    val bad = EnrichmentProcessor.openAlexAuthor(0L, """{"display_name":"x"}""", Params)
    assertEquals(rejects(Seq(bad)).map(_.reasonCode), Vector(Reason.MissingKey))
  }

  test("every real Crossref and OpenAlex line normalizes without a reject") {
    val cr = lines(CrossrefSample).zipWithIndex.map((l, i) =>
      EnrichmentProcessor.crossref(i.toLong, l, Params)
    )
    val oa = lines(OpenAlexWorks).zipWithIndex.map((l, i) =>
      EnrichmentProcessor.openAlexWork(i.toLong, l, Params)
    )
    val au = lines(OpenAlexAuthors).zipWithIndex.map((l, i) =>
      EnrichmentProcessor.openAlexAuthor(i.toLong, l, Params)
    )
    assertEquals(works(cr).size, 150)
    assertEquals(works(oa).size, 150)
    assertEquals(rejects(cr ++ oa ++ au), Vector.empty)
    assertEquals(Files.size(CrossrefSample) > 0, true)
  }
end EnrichmentSuite
