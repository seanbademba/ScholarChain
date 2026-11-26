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
    out.emits.foreach { (key, value) =>
      // Sort differing reject payloads deterministically; identical occurrences share the
      // reducer key and are all written. The digest is shuffle metadata, not a source ID.
      val sortedKey = if Route.parse(key).exists(_._1 == DatasetContracts.rejects.name) then
        s"$key${Route.Sep}${Hashing.textHash(value)}"
      else key
      context.write(new Text(sortedKey), new Text(value))
    }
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
    context.getCounter(Ctr.Group, Ctr.RawOrcid).increment(1L)
    emit(Blocking.mapOrcid(key.get, value.toString, params), context)

type RedCtx = Reducer[Text, Text, NullWritable, Text]#Context

/** Small per-reducer aggregates, written as one line of JSON per reducer task under the job
  * output's `_stats/` directory and merged by the driver (O(reducers) data, never the datasets).
  * `records` are summed, `maxTeamSize` and `largestBlock` are maxima.
  */
final case class StatsPart(
    records: Map[String, Long] = Map.empty,
    maxTeamSize: Int = 0,
    largestBlock: Map[String, Int] = Map.empty
):
  def merge(o: StatsPart): StatsPart =
    StatsPart(
      (records.keySet ++ o.records.keySet)
        .map(k => k -> (records.getOrElse(k, 0L) + o.records.getOrElse(k, 0L)))
        .toMap,
      math.max(maxTeamSize, o.maxTeamSize),
      (largestBlock.keySet ++ o.largestBlock.keySet)
        .map(k => k -> math.max(largestBlock.getOrElse(k, 0), o.largestBlock.getOrElse(k, 0)))
        .toMap
    )

  def toJson: String =
    ujson.write(
      ujson.Obj(
        "records" -> ujson.Obj.from(
          records.toList.sortBy(_._1).map((k, v) => k -> ujson.Num(v.toDouble))
        ),
        "maxTeamSize" -> ujson.Num(maxTeamSize),
        "largestBlock" -> ujson.Obj.from(
          largestBlock.toList.sortBy(_._1).map((k, v) => k -> ujson.Num(v))
        )
      )
    )

object StatsPart:
  def fromJson(s: String): StatsPart =
    val v = ujson.read(s)
    StatsPart(
      v("records").obj.map((k, x) => k -> x.num.toLong).toMap,
      v("maxTeamSize").num.toInt,
      v("largestBlock").obj.map((k, x) => k -> x.num.toInt).toMap
    )

  /** Directory, inside a job output, of the per-reducer stats files. */
  val Dir = "_stats"

abstract class BaseReducer extends Reducer[Text, Text, NullWritable, Text]:
  protected var params: JobParams = scala.compiletime.uninitialized
  private var writer: DatasetWriter = scala.compiletime.uninitialized
  private var mos: MultipleOutputs[NullWritable, Text] = scala.compiletime.uninitialized
  private var tag: String = "j"
  private val records = scala.collection.mutable.Map.empty[String, Long]
  private val blocks = scala.collection.mutable.Map.empty[String, Int]
  private var maxTeam = 0

  /** Values arrive as a one-pass iterator: a step must not buffer an unbounded number of them. */
  protected def step(key: String, values: Iterator[String]): Out

  override def setup(context: RedCtx): Unit =
    params = JobParams.readFrom(context.getConfiguration)
    mos = new MultipleOutputs[NullWritable, Text](context)
    tag = context.getConfiguration.get(Tasks.JobTag, "j")
    writer = new DatasetWriter(mos, params, tag)

  private def writeRecord(key: String, value: String): Unit =
    writer.write(key, value)
    Route.parse(key).foreach { (ds, _, _) =>
      records.update(ds, records.getOrElse(ds, 0L) + 1L)
      if ds == DatasetContracts.publicationTeams.name then
        maxTeam = math.max(maxTeam, ujson.read(value)("teamSize").num.toInt)
    }

  override def reduce(key: Text, values: JIterable[Text], context: RedCtx): Unit =
    // Hadoop reuses the Text objects, so each value is copied out as it is consumed.
    val route = key.toString
    val rows = values.iterator.asScala.map(_.toString)
    if Route.parse(route).exists(_._1 == DatasetContracts.rejects.name) then
      // Reject counters were emitted by the mapper. Persist every occurrence without retaining
      // an entire group, including malformed derived rows in the blocking job.
      rows.foreach(writeRecord(route, _))
    else
      val out = step(route, rows)
      out.emits.foreach((k, v) => writeRecord(k, v))
      out.maxima.foreach { (n, v) =>
        if n.startsWith("block.") then
          val t = n.stripPrefix("block.")
          blocks.update(t, math.max(blocks.getOrElse(t, 0), v.toInt))
      }
      Tasks.flushCounters(out, (n, v) => context.getCounter(Ctr.Group, n).increment(v))

  override def cleanup(context: RedCtx): Unit =
    val part = StatsPart(records.toMap, maxTeam, blocks.toMap)
    mos.write("stats", NullWritable.get, new Text(part.toJson), s"${StatsPart.Dir}/s-$tag")
    writer.close()

/** Jobs 1 and 2 reducer: [[DedupProcessor]]. */
final class DedupReducer extends BaseReducer:
  override protected def step(key: String, values: Iterator[String]): Out =
    DedupProcessor.reduceStream(key, values, params)

/** Job 3 reducer: [[Blocking.reduceStream]] (bounded memory per block). */
final class BlockReducer extends BaseReducer:
  override protected def step(key: String, values: Iterator[String]): Out =
    Blocking.reduceStream(key, values, params)
