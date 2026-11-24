package io.scholarchain.hadoop

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.mapreduce.{Job, TaskAttemptID}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit}
import org.apache.hadoop.mapreduce.task.TaskAttemptContextImpl

import io.scholarchain.core.*

object TestSupport:
  /** The repository root: the nearest parent of the working directory that holds `datasets/`. */
  lazy val repoRoot: Path =
    Iterator
      .iterate(Paths.get(System.getProperty("user.dir")).toAbsolutePath)(_.getParent)
      .takeWhile(_ != null)
      .find(p => Files.isDirectory(p.resolve("datasets/samples")))
      .getOrElse(sys.error("repository root not found"))

  def repo(rel: String): Path = repoRoot.resolve(rel)

  val DblpSample: Path = repo("datasets/samples/dblp/dblp-sample.xml")
  val SyntheticArticles: Path = repo("datasets/fixtures/synthetic/dblp-articles.xml")
  val CrossrefSample: Path = repo("datasets/samples/crossref/works.jsonl")
  val OpenAlexWorks: Path = repo("datasets/samples/openalex/works.jsonl")
  val OpenAlexAuthors: Path = repo("datasets/samples/openalex/authors.jsonl")
  val OrcidIds: Path = repo("datasets/samples/orcid/orcid-ids.txt")

  val TestRunId: String =
    RunManifest
      .create(
        "hadoop-ingest",
        "test",
        "cfg",
        "n",
        Vector(InputSnapshot("dblp", "s1", "0" * 64)),
        "2026-01-01T00:00:00Z"
      )
      .toOption
      .get
      .runId

  val Params: JobParams =
    JobParams(
      TestRunId,
      "s1",
      "test-code",
      maxTeamSize = 100,
      maxBlockSize = 1000,
      "ISO-8859-1",
      8 << 20
    )

  def lines(p: Path): Vector[String] =
    Files.readAllLines(p, StandardCharsets.UTF_8).asScala.toVector

  /** A hadoop configuration that runs jobs in-process with LocalJobRunner under `tmp`. */
  def localConf(tmp: Path): Configuration =
    val c = new Configuration(false)
    c.set("fs.defaultFS", "file:///")
    c.set("mapreduce.framework.name", "local")
    c.set("hadoop.tmp.dir", tmp.resolve("hadoop-tmp").toString)
    c.set("mapreduce.cluster.local.dir", tmp.resolve("local").toString)
    c.set("mapreduce.jobtracker.staging.root.dir", tmp.resolve("staging").toString)
    c.setInt("mapreduce.local.map.tasks.maximum", 2)
    c

  /** Read every record of `file` through [[DblpXmlInputFormat]] with at most `splitBytes` per
    * split. Returns (key, bytes) in split order, and the number of splits.
    */
  def readSplits(
      file: Path,
      splitBytes: Long,
      conf: Configuration
  ): (Vector[(Long, Array[Byte])], Int) =
    val c = new Configuration(conf)
    val job = Job.getInstance(c)
    FileInputFormat.setInputPaths(job, new org.apache.hadoop.fs.Path(file.toUri))
    FileInputFormat.setMaxInputSplitSize(job, splitBytes)
    val fmt = new DblpXmlInputFormat
    val splits = fmt.getSplits(job).asScala.toVector.sortBy(_.asInstanceOf[FileSplit].getStart)
    val recs = splits.flatMap { s =>
      val reader = fmt.createRecordReader(
        s,
        new TaskAttemptContextImpl(job.getConfiguration, new TaskAttemptID())
      )
      reader.initialize(s, new TaskAttemptContextImpl(job.getConfiguration, new TaskAttemptID()))
      val buf = Vector.newBuilder[(Long, Array[Byte])]
      while reader.nextKeyValue() do
        buf += ((reader.getCurrentKey.get, reader.getCurrentValue.copyBytes()))
      reader.close()
      buf.result()
    }
    (recs, splits.size)

  def text(b: Array[Byte]): String = new String(b, StandardCharsets.ISO_8859_1)

  def tempDir(prefix: String): Path = Files.createTempDirectory(prefix)

  /** Process every record of `file` as one DBLP map task would. */
  def dblpOut(file: Path, p: JobParams = Params): Vector[Out] =
    val (recs, _) = readSplits(file, Long.MaxValue / 4, localConf(tempDir("rd")))
    recs.map((k, b) => DblpProcessor.process(k, b, k < 0, p))

  def works(outs: Seq[Out]): Vector[WorkRecord] =
    outs.toVector.flatMap(_.emits).collect {
      case (k, v) if k.startsWith("normalized-works\u0001") =>
        Codec.parse[WorkRecord](v).toOption.get
    }

  def rejects(outs: Seq[Out]): Vector[RejectRecord] =
    outs.toVector.flatMap(_.emits).collect {
      case (k, v) if k.startsWith("rejects\u0001") => Codec.parse[RejectRecord](v).toOption.get
    }
