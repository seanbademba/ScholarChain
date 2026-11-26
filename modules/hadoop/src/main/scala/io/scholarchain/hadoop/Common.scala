package io.scholarchain.hadoop

import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

import scala.collection.mutable

import org.apache.hadoop.conf.Configuration

import io.scholarchain.core.*

/** Version string stamped into every record's provenance (`provenance.codeVersion`). */
object HadoopVersion:
  val Code: String = "scholarchain-hadoop/1.0.0-phase4"

/** Counter names. All counters live in the Hadoop counter group [[Ctr.Group]]. Dynamic names:
  * `input.<source>`, `normalized.<source>`, `accepted.<source>`, `rejected.<reason>`,
  * `duplicate.<dataset>`, `conflict.<dataset>`, `candidates.<blocking type>`,
  * `blocks.<blocking type>`, `oversize_block.<blocking type>`.
  */
object Ctr:
  val Group = "ScholarChain"
  val Input = "input_records"
  val RawOrcid = "raw_orcid_records"
  val Normalized = "normalized_records"
  val Accepted = "accepted_records"
  val Rejected = "rejected_records"
  val Duplicate = "duplicate_records"
  val Conflict = "conflict_records"
  val OversizeRecord = "oversize_records"
  val OversizeTeam = "oversize_author_teams"
  val OversizeBlock = "oversize_blocks"
  val MissingKey = "missing_key_records"
  val SchemaFailure = "schema_failure_records"
  val Works = "works"
  val Mentions = "author_mentions"
  val Teams = "publication_teams"
  val Pairs = "emitted_pairs"
  val PairsSuppressed = "suppressed_pairs_oversize_teams"
  val Candidates = "match_candidates"

/** Reject reason codes (`RejectRecord.reasonCode`). */
object Reason:
  val MalformedXml = "malformed_xml"
  val MalformedJson = "malformed_json"
  val UnsupportedType = "unsupported_record_type"
  val MissingKey = "missing_key"
  val MissingTitle = "missing_title"
  val SchemaFailure = "schema_failure"
  val OversizeRecord = "oversize_record"
  val OversizeTeam = "oversized_team"
  val OversizeBlock = "oversized_block"
  val InvalidOrcid = "invalid_orcid"
  val DuplicateKey = "duplicate_key"
  val ConflictingDuplicate = "conflicting_duplicate"

/** Counter increments gathered by pure processing code. A task flushes them to Hadoop counters. */
final class Tally:
  private val m = mutable.LinkedHashMap.empty[String, Long]
  def inc(name: String, n: Long = 1L): Unit =
    if n != 0L then m.update(name, m.getOrElse(name, 0L) + n)
  def all: Map[String, Long] = m.toMap
  def get(name: String): Long = m.getOrElse(name, 0L)

/** What a map or reduce step produces: (key, value) pairs plus counter increments. A step is a pure
  * function of its inputs and [[JobParams]]; there is no state shared between calls or tasks.
  */
final class Out:
  val emits: mutable.ArrayBuffer[(String, String)] = mutable.ArrayBuffer.empty
  val tally: Tally = new Tally

  def put(key: String, value: String): Unit = emits += ((key, value))

  /** Maxima (not sums): `block.<blocking type>` is the largest block size seen. */
  val maxima: mutable.Map[String, Long] = mutable.LinkedHashMap.empty

  def max(name: String, v: Long): Unit =
    maxima.update(name, math.max(maxima.getOrElse(name, 0L), v))

  /** Emit a record for dataset `contract`, partition source `source`, natural key `natural`. */
  def record[A](contract: DatasetContract, source: String, natural: String, a: A)(using
      RecordContract[A]
  ): Unit =
    put(Route.key(contract, source, natural), Codec.write(a))

/** The shuffle key of a dataset record: `<dataset>\u0001<source partition>\u0001<natural key>`. */
object Route:
  val Sep = '\u0001'

  def key(contract: DatasetContract, source: String, natural: String): String =
    s"${contract.name}$Sep$source$Sep$natural"

  /** (dataset name, source, natural key) of a routed key. */
  def parse(key: String): Option[(String, String, String)] =
    key.split(Sep.toString, 3) match
      case Array(d, s, n) => Some((d, s, n))
      case _ => None

/** Everything a task needs from the driver, carried in the Hadoop `Configuration`. All fields come
  * from the run manifest, the loaded `ScholarChainConfig` or job arguments. Nothing is hard-coded
  * in a task.
  */
final case class JobParams(
    runId: String,
    snapshot: String,
    codeVersion: String,
    maxTeamSize: Int,
    maxBlockSize: Int,
    dblpEncoding: String,
    maxRecordBytes: Int
):
  def prov(source: String, sourceRecordId: String, family: SchemaFamily): Provenance =
    Provenance(source, sourceRecordId, snapshot, runId, codeVersion, family.current)

  def writeTo(conf: Configuration): Unit =
    conf.set(JobParams.RunId, runId)
    conf.set(JobParams.Snapshot, snapshot)
    conf.set(JobParams.CodeVersion, codeVersion)
    conf.setInt(JobParams.MaxTeam, maxTeamSize)
    conf.setInt(JobParams.MaxBlock, maxBlockSize)
    conf.set(JobParams.Encoding, dblpEncoding)
    conf.setInt(JobParams.MaxRecordBytes, maxRecordBytes)

object JobParams:
  val RunId = "scholarchain.run-id"
  val Snapshot = "scholarchain.snapshot"
  val CodeVersion = "scholarchain.code-version"
  val MaxTeam = "scholarchain.max-team-size"
  val MaxBlock = "scholarchain.max-block-size"
  val Encoding = "scholarchain.dblp.encoding"
  val MaxRecordBytes = "scholarchain.dblp.max-record-bytes"
  val DefaultMaxRecordBytes: Int = 8 * 1024 * 1024
  val DefaultEncoding = "ISO-8859-1"

  def readFrom(conf: Configuration): JobParams =
    JobParams(
      conf.get(RunId),
      conf.get(Snapshot),
      conf.get(CodeVersion),
      conf.getInt(MaxTeam, 100),
      conf.getInt(MaxBlock, 1000),
      conf.get(Encoding, DefaultEncoding),
      conf.getInt(MaxRecordBytes, DefaultMaxRecordBytes)
    )

/** Reject records. A reject is data, never a log line. */
object Rejects:
  /** Truncate to at most `max` chars without cutting a surrogate pair. */
  def clip(s: String, max: Int = RejectRecord.MaxSnippetChars): String =
    if s.length <= max then s
    else if Character.isHighSurrogate(s.charAt(max - 1)) then s.substring(0, max - 1)
    else s.substring(0, max)

  def add(
      out: Out,
      p: JobParams,
      source: String,
      stage: String,
      recordId: String,
      reason: String,
      detail: String,
      snippet: Option[String] = None
  ): Unit =
    val rec = RejectRecord(
      stage,
      reason,
      if detail == null || detail.trim.isEmpty then reason else clip(detail, 500),
      snippet.map(s => clip(s)),
      p.prov(source, recordId, SchemaVersions.Reject)
    )
    out.record(
      DatasetContracts.rejects,
      source,
      s"$stage${Route.Sep}$recordId${Route.Sep}$reason",
      rec
    )
    out.tally.inc(Ctr.Rejected)
    out.tally.inc(s"rejected.$reason")
    reason match
      case Reason.MissingKey => out.tally.inc(Ctr.MissingKey)
      case Reason.SchemaFailure | Reason.MissingTitle => out.tally.inc(Ctr.SchemaFailure)
      case Reason.OversizeRecord => out.tally.inc(Ctr.OversizeRecord)
      case _ => ()

  def describe(errors: List[ValidationError]): String =
    errors.take(5).map(_.toString).mkString("; ")

/** Text normalization shared by every normalizer. */
object TextNorm:
  private val Suffix = "\\s+(\\d{4})$".r

  def fold(s: String): String =
    Normalizer
      .normalize(s, Normalizer.Form.NFKD)
      .replaceAll("\\p{M}+", "")
      .toLowerCase(Locale.ROOT)

  /** The DBLP homonym suffix of a raw author name (`He Bai 0002` gives `0002`). */
  def homonymSuffix(raw: String): Option[String] =
    Suffix.findFirstMatchIn(raw.trim).map(_.group(1))

  def stripHomonymSuffix(raw: String): String = raw.trim.replaceFirst("\\s+\\d{4}$", "")

  private def words(s: String): String =
    fold(s).replaceAll("[^\\p{L}\\p{N}]+", " ").trim

  /** Folded, lower case, punctuation-free author name, homonym suffix removed. */
  def normalizeName(raw: String): String = words(stripHomonymSuffix(raw))

  def normalizeTitle(raw: String): String = words(raw)

  /** Name block key: last token and the initial of the first token (`wang|w`). */
  def nameBlockKey(normalizedName: String): Option[String] =
    val toks = normalizedName.split(' ').filter(_.nonEmpty)
    if toks.isEmpty then None
    else
      val initial =
        if toks.length > 1 then new String(Character.toChars(toks.head.codePointAt(0))) else ""
      val k = s"${toks.last}|$initial"
      if k.length > 200 then None else Some(k)

  /** One-line, tab-free field for shuffle values. */
  def flat(s: String): String =
    s.map(c => if c == '\t' || c == '\n' || c == '\r' || c == Route.Sep then ' ' else c)

/** Small ujson access helpers (null and missing both give `None`). */
object J:
  def get(v: ujson.Value, k: String): Option[ujson.Value] = v match
    case o: ujson.Obj => o.value.get(k).filter(_ != ujson.Null)
    case _ => None
  def str(v: ujson.Value): Option[String] = v match
    case ujson.Str(s) if s.trim.nonEmpty => Some(s.trim)
    case _ => None
  def str(v: ujson.Value, k: String): Option[String] = get(v, k).flatMap(str)
  def arr(v: ujson.Value, k: String): Vector[ujson.Value] = get(v, k) match
    case Some(a: ujson.Arr) => a.value.toVector
    case _ => Vector.empty
  def int(v: ujson.Value): Option[Int] = v match
    case ujson.Num(d) if d.isWhole && d.abs < 1e9 => Some(d.toInt)
    case _ => None

  /** The last path segment of an identifier URL (`https://openalex.org/W1` gives `W1`). */
  def tail(url: String): String = url.trim.stripSuffix("/").split('/').last

/** Teams derived from works. */
object Teams:
  def of(w: WorkRecord): Option[PublicationTeam] =
    if w.authors.isEmpty then None
    else
      Some(
        PublicationTeam(
          workId = w.workId,
          year = w.year,
          venueId = w.venueId,
          teamSize = w.authors.size,
          authors =
            w.authors.map(a => TeamAuthor(a.position, a.mentionId, a.normalizedName, a.orcid)),
          provenance = w.provenance.copy(schemaVersion = SchemaVersions.PublicationTeam.current)
        )
      )

object Bytes:
  val Utf8 = StandardCharsets.UTF_8
