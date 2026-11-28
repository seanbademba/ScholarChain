package io.scholarchain.hadoop

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import TestSupport.*

class DblpInputSuite extends munit.FunSuite:

  private val conf = localConf(tempDir("dblp-input"))

  private def keysOf(recs: Vector[(Long, Array[Byte])]): Vector[Long] = recs.map(_._1)

  test("the whole sample file reads as 402 records, each one complete element") {
    val (recs, splits) = readSplits(DblpSample, Long.MaxValue / 4, conf)
    assertEquals(splits, 1)
    assertEquals(recs.size, 402)
    recs.foreach { (_, b) =>
      val s = text(b)
      assert(s.startsWith("<inproceedings "), s.take(60))
      assert(s.endsWith("</inproceedings>"), s.takeRight(60))
    }
  }

  test("a record that spans a split boundary is read once, whatever the split size") {
    val (whole, _) = readSplits(DblpSample, Long.MaxValue / 4, conf)
    val expected = whole.map((k, b) => (k, text(b)))
    assertEquals(whole.size, 402)
    // Boundary-critical sizes are derived from real record offsets, so the first split boundary
    // falls exactly on a record's '<' (r), one byte before it (r - 1), one byte after it (r + 1),
    // inside its start-tag name (r + 3), and inside the previous record's end tag (e - 2). Every
    // later boundary (a multiple of the size) then lands at other, unplanned positions.
    val r = whole(1)._1
    val e = whole(0)._1 + whole(0)._2.length
    val derived = List(r - 1, r, r + 1, r + 3, e - 2)
    // Fixed sizes cut inside tags and text all across the file (prime and power-of-two sizes,
    // from about 2,500 splits down to 4).
    val fixed = List(100L, 777L, 1024L, 4096L, 10007L, 65536L)
    for size <- (derived ++ fixed).distinct do
      val (recs, splits) = readSplits(DblpSample, size, conf)
      assert(splits > 1, s"size $size gave $splits splits")
      assertEquals(recs.map((k, b) => (k, text(b))), expected, s"split size $size")
      assertEquals(keysOf(recs).distinct.size, 402, s"split size $size")
  }

  test("tiny slivers: split sizes 1 and 7 over a bounded prefix of the sample") {
    // A one-byte split opens one reader per byte, so these sizes run on the sample's header and
    // first three records (the same bytes and offsets), not on the whole 250 KB file.
    val (whole, _) = readSplits(DblpSample, Long.MaxValue / 4, conf)
    val cut = whole(3)._1.toInt
    val bytes =
      Files.readAllBytes(DblpSample).take(cut) ++ "</dblp>\n".getBytes(StandardCharsets.ISO_8859_1)
    val f = tempDir("prefix").resolve("prefix.xml")
    Files.write(f, bytes)
    val expected = whole.take(3).map((k, b) => (k, text(b)))
    for size <- List(1L, 7L) do
      val (recs, splits) = readSplits(f, size, conf)
      assert(splits >= bytes.length / size.toInt, s"size $size gave $splits splits")
      assertEquals(recs.map((k, b) => (k, text(b))), expected, s"split size $size")
  }

  test("every possible single cut point yields each record exactly once") {
    val f = tempDir("cut").resolve("two.xml")
    val body =
      "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<dblp>\n" +
        "<article key=\"a/1\"><author>A One</author><title>T1</title></article>\n" +
        "<inproceedings key=\"c/2\"><author>B Two</author><title>T2</title></inproceedings></dblp>"
    Files.write(f, body.getBytes(StandardCharsets.ISO_8859_1))
    val total = Files.size(f)
    val (whole, _) = readSplits(f, total, conf)
    assertEquals(whole.size, 2)
    for size <- 1L to total do
      val (recs, _) = readSplits(f, size, conf)
      assertEquals(
        recs.map((k, b) => (k, text(b))),
        whole.map((k, b) => (k, text(b))),
        s"size $size"
      )
  }

  test("glued records without newline, self-closing records and a truncated tail") {
    val f = tempDir("glue").resolve("g.xml")
    val body =
      "<dblp><incollection key=\"x/1\"><title>A</title></incollection><incollection key=\"x/2\">" +
        "<title>B</title></incollection><www key=\"homepages/x\"/><book key=\"b/1\"><title>cut"
    Files.write(f, body.getBytes(StandardCharsets.ISO_8859_1))
    val (recs, _) = readSplits(f, Long.MaxValue / 4, conf)
    assertEquals(recs.size, 4)
    assertEquals(text(recs(2)._2), "<www key=\"homepages/x\"/>")
    // The truncated record is still emitted so that the mapper can reject it.
    assert(text(recs(3)._2).startsWith("<book key=\"b/1\">"))
    assert(!text(recs(3)._2).endsWith("</book>"))
  }

  test("long unknown record-name prefixes do not hide the following record") {
    val file = tempDir("long-name").resolve("input.xml")
    val unknown = "<inproceedings" + "x" * (1024 * 1024)
    val known = "<article key=\"x/1\"><title>Visible</title></article>"
    Files.writeString(file, unknown + known)
    val (records, _) = readSplits(file, Long.MaxValue / 4, conf)
    assertEquals(
      records.map((offset, value) => (offset, text(value))),
      Vector((unknown.length.toLong, known))
    )
  }

  test("an oversize record is flagged with a negative key and only its head is kept") {
    val f = tempDir("big").resolve("big.xml")
    val big = "<article key=\"big/1\"><title>" + ("x" * 5000) + "</title></article>"
    Files.write(
      f,
      ("<dblp>" + big + "<article key=\"s/2\"><title>ok</title></article></dblp>").getBytes(
        StandardCharsets.ISO_8859_1
      )
    )
    val c = new org.apache.hadoop.conf.Configuration(conf)
    c.setInt(JobParams.MaxRecordBytes, 1000)
    val (recs, _) = readSplits(f, 1L << 20, c)
    assertEquals(recs.size, 2)
    assertEquals(recs(0)._1, -7L) // starts at byte offset 6 ("<dblp>"), flagged as -offset - 1
    assertEquals(recs(0)._2.length, 1000)
    assertEquals(recs(1)._1, 6L + big.length) // the next record is found after the oversize one
    assert(text(recs(1)._2).endsWith("</article>"))
    // The mapper turns it into a reject, not a crash.
    val out =
      DblpProcessor.process(6L, recs(0)._2, oversize = true, Params.copy(maxRecordBytes = 1000))
    assertEquals(out.tally.get(Ctr.OversizeRecord), 1L)
    assertEquals(rejects(Seq(out)).map(_.reasonCode), Vector(Reason.OversizeRecord))
  }
end DblpInputSuite
