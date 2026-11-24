package io.scholarchain.core

import java.nio.charset.StandardCharsets

import Fixtures.*

/** The frozen wire examples. A change to any golden file is a breaking contract change. */
class GoldenWireSuite extends munit.FunSuite:

  private def golden(name: String): String =
    val in = getClass.getResourceAsStream(s"/golden/$name.json")
    assert(in != null, s"missing golden resource golden/$name.json")
    try new String(in.readAllBytes(), StandardCharsets.UTF_8).stripSuffix("\n")
    finally in.close()

  private def check[A](name: String, sample: A)(using RecordContract[A]): Unit =
    test(s"golden wire example: $name (exact string, both directions)") {
      val g = golden(name)
      // write direction: the serialization is byte-for-byte the frozen text
      assertEquals(Codec.write(sample), g)
      // read direction: the frozen text parses (and validates) back to the same value
      assertEquals(Codec.parse[A](g), Right(sample))
      // and the round trip is the identity on text
      assertEquals(Codec.write(Codec.parse[A](g).toOption.get), g)
    }

  check("work-record", work)
  check("author-mention", authors.head)
  check("publication-team", team)
  check("coauthor-pair-candidate", pair)
  check("coauthor-edge", edge)
  check("match-candidate", candidate)
  check("match-decision", decision)
  check("evidence-bundle", bundle)
  check("answer-response", response)
  check("researcher-metrics", metrics)
  check("run-manifest", manifest)

  test("golden files are single-line compact JSON, with no type tag") {
    List("work-record", "publication-team", "coauthor-edge", "evidence-bundle", "answer-response")
      .foreach { n =>
        val g = golden(n)
        assert(!g.contains("\n"), s"$n must be one line")
        assert(!g.contains("$type"), s"$n must not carry a type tag")
        assert(!g.contains(": "), s"$n must be compact")
      }
  }

  test("None is written as an explicit null so every record has a fixed key set") {
    val g = golden("work-record")
    assert(g.contains("\"arxivId\":null"))
    assert(g.contains("\"abstractTextRef\":null"))
    assert(golden("match-decision").contains("\"modelVersion\":null"))
  }

  test("absent keys read as None (writers that drop nulls, such as Spark, stay readable)") {
    val stripped = golden("work-record").replaceAll(",\"[A-Za-z]+\":null", "")
    assert(!stripped.contains(":null"))
    assertEquals(Codec.parse[WorkRecord](stripped), Right(work))
    val strippedEdge = golden("coauthor-edge").replace(",\"minMatchConfidence\":0.97", "")
    assertEquals(Codec.parse[CoauthorEdge](strippedEdge).map(_.minMatchConfidence), Right(None))
  }

  test("an unknown enum value is rejected on read") {
    val bad = golden("work-record").replace("\"source\":\"dblp\"", "\"source\":\"myspace\"")
    val r = Codec.parse[WorkRecord](bad)
    assertEquals(r.left.toOption.map(_.map(_.code)), Some(List("wire.malformed")))
    val msg = r.left.toOption.get.head.message
    assert(msg.contains("source"), msg) // uPickle reports the JSON path of the rejected value
    val badDecision = golden("match-decision").replace("\"accepted\"", "\"maybe\"")
    assert(Codec.parse[MatchDecision](badDecision).isLeft)
  }

  test("a missing required key is rejected, never thrown") {
    val noTitle = golden("work-record").replace("\"title\":\"On Computable Collaboration\",", "")
    assertEquals(
      Codec.parse[WorkRecord](noTitle).left.toOption.map(_.head.code),
      Some("wire.malformed")
    )
    val noProvenance = golden("coauthor-edge").replaceAll(",\"provenance\":\\{[^}]*\\}", "")
    assertEquals(
      Codec.parse[CoauthorEdge](noProvenance).left.toOption.map(_.head.code),
      Some("wire.malformed")
    )
  }

  test("garbage input yields errors, not exceptions") {
    List("", "not json", "{}", "null", "[]", "{\"workId\":1}", "{\"a\":").foreach { s =>
      val r = Codec.parse[WorkRecord](s)
      assertEquals(r.left.toOption.map(_.head.code), Some("wire.malformed"), s"input: <$s>")
    }
  }

  test("non-ASCII text survives the round trip") {
    val w = work.copy(title = "Müller über Größe – 数据 😀", normalizedTitle = "muller uber grosse")
    val json = Codec.write(w)
    assertEquals(Codec.parse[WorkRecord](json), Right(w))
  }

  test("JSON Lines: one record per line, blank lines skipped, error carries the line number") {
    val lines =
      Codec.write(edge) + "\n\n" + Codec.write(edge.copy(jointPublicationCount = 4L)) + "\n"
    val parsed = Codec.parseLines[CoauthorEdge](lines)
    assertEquals(parsed.map(_.map(_.jointPublicationCount)), Right(Vector(3L, 4L)))
    val broken = Codec.write(edge) + "\n" + Codec.write(edge.copy(jointPublicationCount = 0L))
    val errs = Codec.parseLines[CoauthorEdge](broken).left.toOption.get
    assert(errs.forall(_.path.startsWith("line 2:")), errs.toString)
  }

  test("maps are written in key order") {
    val g = golden("match-decision")
    val i1 = g.indexOf("coauthor_overlap")
    val i2 = g.indexOf("name_similarity")
    val i3 = g.indexOf("orcid_exact\":1")
    assert(i1 > 0 && i1 < i2 && i2 < i3)
  }
