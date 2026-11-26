package io.scholarchain.hadoop

import java.io.{BufferedInputStream, ByteArrayOutputStream, InputStream, PushbackInputStream}

import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, Text}
import org.apache.hadoop.io.compress.CompressionCodecFactory
import org.apache.hadoop.mapreduce.{InputSplit, JobContext, RecordReader, TaskAttemptContext}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit}

/** Splittable DBLP XML input.
  *
  * Contract: key = byte offset of the record's `<` in the file (LongWritable). A key below 0 marks
  * an oversize record (more than `scholarchain.dblp.max-record-bytes`): its offset is `-key - 1`
  * and the value holds only the first bytes of the record. Value = the raw bytes of exactly one
  * record element, from `<type ...>` to `</type>` inclusive (Text, undecoded).
  *
  * Split rule: a record belongs to the split that contains the position of its first byte, so a
  * record that spans a split boundary is read in full by the split where it starts, and the next
  * split skips its tail. A record start is a `<` followed by one of [[DblpInput.RecordTypes]] and a
  * space, `>`, or `/`. Compressed files are not splittable.
  */
final class DblpXmlInputFormat extends FileInputFormat[LongWritable, Text]:
  override def createRecordReader(
      split: InputSplit,
      ctx: TaskAttemptContext
  ): RecordReader[LongWritable, Text] = new DblpRecordReader

  override def isSplitable(ctx: JobContext, file: Path): Boolean =
    new CompressionCodecFactory(ctx.getConfiguration).getCodec(file) == null

object DblpInput:
  /** DBLP record elements. The reader finds all of them; the mapper decides which are works. */
  val RecordTypes: Set[String] = Set(
    "article",
    "inproceedings",
    "proceedings",
    "book",
    "incollection",
    "phdthesis",
    "mastersthesis",
    "www",
    "data"
  )
  val MaxNameChars: Int = RecordTypes.iterator.map(_.length).max
  val HeadBytes = 2000

final class DblpRecordReader extends RecordReader[LongWritable, Text]:
  private var in: PushbackInputStream = scala.compiletime.uninitialized
  private var pos = 0L
  private var splitStart = 0L
  private var end = 0L
  private var maxBytes = JobParams.DefaultMaxRecordBytes
  private val key = new LongWritable
  private val value = new Text

  override def initialize(genericSplit: InputSplit, ctx: TaskAttemptContext): Unit =
    val split = genericSplit.asInstanceOf[FileSplit]
    val conf = ctx.getConfiguration
    maxBytes = conf.getInt(JobParams.MaxRecordBytes, JobParams.DefaultMaxRecordBytes)
    val path = split.getPath
    val fs = path.getFileSystem(conf)
    val raw = fs.open(path)
    val codec = new CompressionCodecFactory(conf).getCodec(path)
    val stream: InputStream =
      if codec != null then
        pos = 0L
        splitStart = 0L
        end = Long.MaxValue
        codec.createInputStream(raw)
      else
        raw.seek(split.getStart)
        pos = split.getStart
        splitStart = split.getStart
        end = split.getStart + split.getLength
        raw
    in = new PushbackInputStream(new BufferedInputStream(stream, 1 << 16), 1)

  private def read(): Int =
    val b = in.read()
    if b >= 0 then pos += 1
    b

  private def unread(b: Int): Unit =
    in.unread(b)
    pos -= 1

  private def isNameChar(b: Int): Boolean =
    (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9') || b == '_' ||
      b == '-' || b == ':' || b == '.'

  override def nextKeyValue(): Boolean =
    var result = false
    var done = false
    while !done do
      val b = read()
      if b < 0 then done = true
      else if b == '<' then
        val p = pos - 1
        if p >= end then done = true
        else
          val name = new StringBuilder
          var c = read()
          var tooLong = false
          while c >= 0 && isNameChar(c) do
            if name.length < DblpInput.MaxNameChars then name.append(c.toChar)
            else tooLong = true
            c = read()
          if c == '<' then unread(c)
          val isRecord = !tooLong && DblpInput.RecordTypes.contains(name.toString) &&
            (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '>' || c == '/')
          if isRecord then
            readRecord(p, name.toString, c)
            result = true
            done = true
    result

  /** The `<name` and the following character `c` have been consumed. Reads to `</name>`. */
  private def readRecord(start: Long, name: String, c: Int): Unit =
    val buf = new ByteArrayOutputStream
    var oversize = false
    def put(b: Int): Unit =
      if buf.size < maxBytes then buf.write(b) else oversize = true
    put('<')
    name.foreach(ch => put(ch))
    put(c)
    var complete = false
    // Finish the start tag: quotes may hide a '>' (not in DBLP, but legal XML).
    var inTag = c != '>'
    var quote = -1
    var prev = c
    if c == '>' then inTag = false
    while inTag do
      val b = read()
      if b < 0 then
        inTag = false
        complete = true // truncated input: emit what there is
      else
        put(b)
        if quote >= 0 then
          if b == quote then quote = -1
        else if b == '"' || b == '\'' then quote = b
        else if b == '>' then
          inTag = false
          if prev == '/' then complete = true // <name .../>
        prev = b
    // Scan for the end tag. The pattern has '<' only at index 0, so this restart rule is exact.
    val pat = s"</$name>".getBytes(Bytes.Utf8)
    var matched = 0
    while !complete do
      val b = read()
      if b < 0 then complete = true
      else
        put(b)
        if b == pat(matched) then
          matched += 1
          if matched == pat.length then complete = true
        else matched = if b == '<' then 1 else 0
    if oversize then
      key.set(-start - 1)
      val head = buf.toByteArray
      value.set(head, 0, math.min(head.length, DblpInput.HeadBytes))
    else
      key.set(start)
      value.set(buf.toByteArray, 0, buf.size)

  override def getCurrentKey: LongWritable = key
  override def getCurrentValue: Text = value

  override def getProgress: Float =
    if end == Long.MaxValue || end == splitStart then 0.0f
    else math.min(1.0f, (pos - splitStart).toFloat / (end - splitStart).toFloat)

  override def close(): Unit = if in != null then in.close()
