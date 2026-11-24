package io.scholarchain.hadoop

import io.scholarchain.core.*

import TestSupport.*

class DblpParseSuite extends munit.FunSuite:

  private def one(xml: String): Out =
    DblpProcessor.process(0L, xml.getBytes("ISO-8859-1"), false, Params)

  test("character entities of dblp.dtd are resolved, the homonym suffix stays in rawName") {
    val out = one(
      """<inproceedings key="conf/x/Y20"><author>Bj&ouml;rn J&eacute;r&ocirc;me 0002</author>
        |<author orcid="0000-0002-1825-0097">Ana Ruiz</author><title>On &lt;i&gt; and <i>nested</i> markup &amp; more.</title>
        |<year>2020</year><booktitle>XCONF</booktitle><ee type="oa">https://doi.org/10.1000/ABC.1</ee>
        |<url>db/conf/x/x2020.html#Y20</url></inproceedings>""".stripMargin
    )
    val w = works(Seq(out)).head
    assertEquals(w.authors.map(_.rawName), Vector("Björn Jérôme 0002", "Ana Ruiz"))
    assertEquals(w.authors.head.normalizedName, "bjorn jerome")
    assertEquals(w.authors(1).orcid, Some("0000-0002-1825-0097"))
    assertEquals(w.title, "On <i> and nested markup & more.")
    assertEquals(w.doi, Some("10.1000/abc.1"))
    assertEquals(w.year, Some(2020))
    assertEquals(w.workId, "work:dblp:conf/x/Y20")
    assertEquals(w.venueId, Some("venue:dblp:conf/x"))
    assertEquals(w.workType, Some("inproceedings"))
    assert(w.links.contains("https://dblp.org/db/conf/x/x2020.html#Y20"))
    assertEquals(w.provenance.sourceDataset, "dblp")
    assertEquals(w.provenance.sourceRecordId, "conf/x/Y20")
    assertEquals(w.provenance.sourceSnapshot, "s1")
    assertEquals(w.provenance.runId, Params.runId)
    assertEquals(w.provenance.codeVersion, "test-code")
    assertEquals(Codec.parse[WorkRecord](Codec.write(w)), Right(w))
  }

  test("an undeclared entity, an unclosed element and a stray tag become rejects, not crashes") {
    val bad = List(
      """<article key="a/1"><author>X &nosuch; Y</author><title>t</title></article>""",
      """<article key="a/2"><author>X</author><title>t</article>""",
      """<article key="a/3"><author>X</author><title>t</title></article><article key="a/4"/>""",
      """<article key="a/5">""",
      "no xml at all"
    )
    bad.foreach { x =>
      val out = one(x)
      assertEquals(rejects(Seq(out)).map(_.reasonCode), Vector(Reason.MalformedXml), x)
      assertEquals(works(Seq(out)), Vector.empty, x)
    }
  }

  test("missing key, missing title, unsupported type and unusable year are counted and typed") {
    val noKey = one("""<article><author>X</author><title>t</title></article>""")
    assertEquals(rejects(Seq(noKey)).map(_.reasonCode), Vector(Reason.MissingKey))
    assertEquals(noKey.tally.get(Ctr.MissingKey), 1L)
    val noTitle = one("""<article key="a/1"><author>X</author></article>""")
    assertEquals(rejects(Seq(noTitle)).map(_.reasonCode), Vector(Reason.MissingTitle))
    assertEquals(noTitle.tally.get(Ctr.SchemaFailure), 1L)
    val www = one("""<www key="homepages/x"><author>X</author><title>Home Page</title></www>""")
    assertEquals(rejects(Seq(www)).map(_.reasonCode), Vector(Reason.UnsupportedType))
    val noAuthor = one(
      """<proceedings key="conf/p/2020"><title>Proceedings.</title><year>20x0</year></proceedings>"""
    )
    assertEquals(works(Seq(noAuthor)).head.authors, Vector.empty)
    assertEquals(works(Seq(noAuthor)).head.year, None)
    assertEquals(noAuthor.tally.get("year_invalid"), 1L)
    val blankName = one("""<article key="a/9"><author>--</author><title>t</title></article>""")
    assertEquals(rejects(Seq(blankName)).map(_.reasonCode), Vector(Reason.SchemaFailure))
  }

  test("an invalid ORCID on an author is dropped and counted, the work stays") {
    val out = one(
      """<article key="a/1"><author orcid="0000-0000-0000-0000">X Y</author><title>t</title></article>"""
    )
    val w = works(Seq(out)).head
    assertEquals(w.authors.head.orcid, None)
    assertEquals(out.tally.get("orcid_invalid"), 1L)
  }

  test("the synthetic article fixture parses: 7 articles, journal venue, one 22-author team") {
    val outs = dblpOut(SyntheticArticles)
    val ws = works(outs)
    assertEquals(ws.size, 7)
    assertEquals(rejects(outs), Vector.empty)
    assert(ws.forall(_.workType.contains("article")))
    assert(ws.forall(_.provenance.sourceRecordId.startsWith("synthetic/")))
    assertEquals(ws.map(_.authors.size).max, 22)
    val a2 = ws.find(_.sourceRecordId.endsWith("Article02")).get
    assertEquals(a2.authors.head.orcid, None) // 0000-0000-0000-0000 fails the checksum
    assertEquals(a2.venueName, Some("Journal of Synthetic Testing"))
    assertEquals(a2.doi, Some("10.5555/synthetic.0002"))
    val venues =
      outs.flatMap(_.emits).collect { case (k, _) if k.startsWith("venues\u0001") => k }.distinct
    assertEquals(venues.size, 1)
  }

  test("the real DBLP sample: 402 works, no rejects, 2022 mentions, largest team 33") {
    val outs = dblpOut(DblpSample)
    val ws = works(outs)
    assertEquals(outs.map(_.tally.get(Ctr.Input)).sum, 402L)
    assertEquals(ws.size, 402)
    assertEquals(rejects(outs), Vector.empty)
    assertEquals(ws.map(_.authors.size).sum, 2022)
    assertEquals(ws.map(_.authors.size).max, 33)
    assertEquals(ws.map(_.workId).distinct.size, 402)
    assert(ws.forall(_.doi.isDefined), "every sample record has a DOI link")
    assert(ws.flatMap(_.authors).exists(_.rawName.matches(".* \\d{4}$")), "homonym suffixes kept")
    assert(ws.flatMap(_.authors).forall(a => !a.normalizedName.matches(".*\\d{4}$")))
    assertEquals(ws.flatMap(_.authors).count(_.orcid.isDefined), 1038)
  }
end DblpParseSuite
