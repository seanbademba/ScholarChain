package io.scholarchain.hadoop

import java.lang.{Iterable as JIterable}

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Mapper, Partitioner, Reducer, TaskAttemptContext}
import org.apache.hadoop.mapreduce.lib.output.{MultipleOutputs, TextOutputFormat}

import io.scholarchain.core.*

/** Output format of every job: JSON Lines. A file is `<base>-r-NNNNN.jsonl`, so with the base
  * `.../part-<job>` it matches the dataset glob `part-*.jsonl`.
  */
final class JsonlOutputFormat extends TextOutputFormat[NullWritable, Text]:
  override def getDefaultWorkFile(context: TaskAttemptContext, extension: String): Path =
    super.getDefaultWorkFile(context, ".jsonl" + extension)

/** Explicit partition strategy: the whole shuffle key, hashed with `String.hashCode` (specified by
  * the Java language, so the same on every JVM). Equal keys meet in one reducer and the key to
  * reducer assignment never changes between runs.
  */
final class StablePartitioner extends Partitioner[Text, Text]:
  override def getPartition(key: Text, value: Text, numPartitions: Int): Int =
    (key.toString.hashCode & Int.MaxValue) % numPartitions

/** Where a dataset's records go, relative to a job output directory. */
object Layout:
  def relativeDir(
      contract: DatasetContract,
      source: String,
      snapshot: String,
      runId: String
  ): String =
    val result = for
      token <- DatasetContracts.runToken(runId)
      dir <- contract.directory(
        "x",
        Map("source" -> source, "snapshot" -> snapshot, "run" -> token).filter((k, _) =>
          contract.partitionKeys.contains(k)
        )
      )
    yield dir.stripPrefix("x/")
    result.fold(e => throw new IllegalStateException(Rejects.describe(e)), identity)

/** Writes routed `(key, JSON line)` pairs to their dataset directories through MultipleOutputs. */
final class DatasetWriter(
    mos: MultipleOutputs[NullWritable, Text],
    p: JobParams,
    tag: String
):
  def write(key: String, value: String): Unit =
    val (ds, source, _) = Route
      .parse(key)
      .getOrElse(
        throw new IllegalStateException(s"unroutable key: ${key.take(80)}")
      )
    val contract = DatasetContracts
      .byName(ds)
      .getOrElse(
        throw new IllegalStateException(s"unknown dataset '$ds'")
      )
    val dir = Layout.relativeDir(contract, source, p.snapshot, p.runId)
    mos.write("jsonl", NullWritable.get, new Text(value), s"$dir/part-$tag")

  def close(): Unit = mos.close()

object Tasks:
  val JobTag = "scholarchain.job-tag"

  def flushCounters(out: Out, count: (String, Long) => Unit): Unit =
    out.tally.all.foreach((n, v) => count(n, v))

type MapCtx = Mapper[LongWritable, Text, Text, Text]#Context

/** Common map plumbing: parameters from the configuration, counters flushed after each record. */
abstract class BaseMapper extends Mapper[LongWritable, Text, Text, Text]:
  protected var params: JobParams = scala.compiletime.uninitialized

  override def setup(context: MapCtx): Unit =
    params = JobParams.readFrom(context.getConfiguration)

  protected def emit(out: Out, context: MapCtx): Unit =
    out.emits.foreach((k, v) => context.write(new Text(k), new Text(v)))
    Tasks.flushCounters(out, (n, v) => context.getCounter(Ctr.Group, n).increment(v))

/** Job 1. Input: DBLP record bytes (see [[DblpXmlInputFormat]]). Output: routed dataset keys. */
final class DblpMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    val oversize = key.get < 0
    val offset = if oversize then -key.get - 1 else key.get
    emit(DblpProcessor.process(offset, value.copyBytes(), oversize, params), context)

/** Job 1. Input: Crossref `message` objects, one per line. */
final class CrossrefMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    emit(EnrichmentProcessor.crossref(key.get, value.toString, params), context)

/** Job 1. Input: OpenAlex works, one per line. */
final class OpenAlexWorksMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    emit(EnrichmentProcessor.openAlexWork(key.get, value.toString, params), context)

/** Job 1. Input: OpenAlex author profiles, one per line. */
final class OpenAlexAuthorsMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    emit(EnrichmentProcessor.openAlexAuthor(key.get, value.toString, params), context)

/** Job 2. Input: `PublicationTeam` JSON lines. Output: one pair record per author pair. */
final class PairMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    emit(PairProcessor.process(value.toString, params), context)

/** Job 3. Input: normalized works. */
final class WorkBlockMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    emit(Blocking.mapWork(value.toString, params), context)

/** Job 3. Input: author mentions. */
final class MentionBlockMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    emit(Blocking.mapMention(value.toString, params), context)

/** Job 3. Input: ORCID iD list, one iD per line. */
final class OrcidBlockMapper extends BaseMapper:
  override def map(key: LongWritable, value: Text, context: MapCtx): Unit =
    emit(Blocking.mapOrcid(key.get, value.toString, params), context)

type RedCtx = Reducer[Text, Text, NullWritable, Text]#Context

abstract class BaseReducer extends Reducer[Text, Text, NullWritable, Text]:
  protected var params: JobParams = scala.compiletime.uninitialized
  private var writer: DatasetWriter = scala.compiletime.uninitialized

  protected def step(key: String, values: Seq[String]): Out

  override def setup(context: RedCtx): Unit =
    params = JobParams.readFrom(context.getConfiguration)
    val mos = new MultipleOutputs[NullWritable, Text](context)
    writer = new DatasetWriter(mos, params, context.getConfiguration.get(Tasks.JobTag, "j"))

  override def reduce(key: Text, values: JIterable[Text], context: RedCtx): Unit =
    // Values arrive in shuffle order. Copy them out of the reused Text and let the step sort.
    val vs = values.asScala.map(_.toString).toVector
    val out = step(key.toString, vs)
    out.emits.foreach((k, v) => writer.write(k, v))
    Tasks.flushCounters(out, (n, v) => context.getCounter(Ctr.Group, n).increment(v))

  override def cleanup(context: RedCtx): Unit = writer.close()

/** Jobs 1 and 2 reducer: [[DedupProcessor]]. */
final class DedupReducer extends BaseReducer:
  override protected def step(key: String, values: Seq[String]): Out =
    DedupProcessor.reduce(key, values, params)

/** Job 3 reducer: [[Blocking.reduce]]. */
final class BlockReducer extends BaseReducer:
  override protected def step(key: String, values: Seq[String]): Out =
    Blocking.reduce(key, values, params)
