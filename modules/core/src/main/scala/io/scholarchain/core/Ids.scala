package io.scholarchain.core

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.regex.Pattern

/** Hashing with an unambiguous field encoding.
  *
  * Encoding: the input is the sequence `[domainTag, field1, field2, ...]`. Every element is UTF-8
  * encoded and written as a 4-byte big-endian length followed by its bytes. A sequence of
  * length-prefixed fields can be decoded in exactly one way, so two different field sequences never
  * produce the same input bytes: `("ab","c")` and `("a","bc")` hash differently. The ID is the
  * lowercase hex SHA-256 (64 characters) of those bytes. The domain tag (for example `coedge/v1`)
  * keeps IDs of different kinds and versions apart.
  *
  * Strings with unpaired (lone) UTF-16 surrogates are not valid Unicode. Plain UTF-8 encoding would
  * replace each with `?`, so two different strings could hash equal. [[encode]], [[idHash]] and
  * [[textHash]] therefore throw `IllegalArgumentException` for any input that does not round-trip
  * through UTF-8 (see [[Utf8.wellFormed]]). The validating ID builders reject such input before
  * hashing and return `id.encoding` instead of throwing.
  */
object Hashing:

  def sha256Hex(bytes: Array[Byte]): String =
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val sb = new StringBuilder(64)
    var i = 0
    while i < digest.length do
      val b = digest(i) & 0xff
      sb.append(Character.forDigit(b >> 4, 16)).append(Character.forDigit(b & 0xf, 16))
      i += 1
    sb.toString

  /** The exact bytes that are hashed for `[tag] ++ fields`. Exposed so tests can pin the encoding.
    */
  def encode(tag: String, fields: Seq[String]): Array[Byte] =
    val all = tag +: fields
    require(all.forall(Utf8.wellFormed), "hash input is not well-formed UTF-16 (lone surrogate)")
    val parts = all.map(_.getBytes(StandardCharsets.UTF_8))
    val buf = ByteBuffer.allocate(parts.map(_.length + 4).sum)
    parts.foreach { p =>
      buf.putInt(p.length)
      buf.put(p)
    }
    buf.array()

  def idHash(tag: String, fields: Seq[String]): String = sha256Hex(encode(tag, fields))

  /** SHA-256 of the raw UTF-8 text (no framing). Used as the `textHash` input of chunk IDs. */
  def textHash(text: String): String =
    require(Utf8.wellFormed(text), "text is not well-formed UTF-16 (lone surrogate)")
    sha256Hex(text.getBytes(StandardCharsets.UTF_8))

/** Well-formedness of strings that become IDs or hash input. */
object Utf8:

  /** True when `s` is non-null and every char is part of a valid UTF-16 sequence, that is, the
    * string survives a UTF-8 encode and decode unchanged. A lone high or low surrogate is rejected.
    */
  def wellFormed(s: String): Boolean =
    s != null && StandardCharsets.UTF_8
      .newEncoder()
      .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
      .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
      .canEncode(s)

/** Total order on ID strings: unsigned byte-wise comparison of their UTF-8 encodings.
  *
  * This equals Unicode code point order. It is NOT `String.compareTo` (UTF-16 code unit order),
  * which differs for supplementary characters. Spark's string comparison is also UTF-8 binary, so
  * Hadoop (this code), Spark and Neptune loaders agree.
  */
object PairOrder:
  def compare(a: String, b: String): Int =
    val x = a.getBytes(StandardCharsets.UTF_8)
    val y = b.getBytes(StandardCharsets.UTF_8)
    val n = math.min(x.length, y.length)
    var i = 0
    while i < n do
      val d = (x(i) & 0xff) - (y(i) & 0xff)
      if d != 0 then return d
      i += 1
    x.length - y.length

  def lt(a: String, b: String): Boolean = compare(a, b) < 0
  val ordering: Ordering[String] = (a: String, b: String) => compare(a, b)

/** A kind of stable ID: its strict shape (regex) and an optional extra semantic rule. */
final class IdKind(val name: String, regex: String, extra: String => Boolean = _ => true):
  val pattern: Pattern = Pattern.compile(regex)
  def isValid(s: String): Boolean =
    s != null && Utf8.wellFormed(s) && pattern.matcher(s).matches() && extra(s)

object IdKinds:
  private val Hex = "[0-9a-f]{64}"
  private val Ns = "[a-z][a-z0-9_]{0,31}"
  private val Local = "[^\\s\\p{Cc}]{1,512}"

  /** Work namespaces are source wire names, which may contain a hyphen (`semantic-scholar`). */
  private val WorkNs = "[a-z][a-z0-9_-]{0,31}"

  /** `work:<ns>:<id>` | `work:doi:<lowercase doi>` | `work:sc:v1:<hash>`. */
  val Work: IdKind = new IdKind(
    "work",
    s"work:(?:doi:10\\.[^\\s\\p{Cc}]{1,500}|sc:v1:$Hex|(?!doi:|sc:)$WorkNs:$Local)",
    s => !s.startsWith("work:doi:") || s == s.toLowerCase(Locale.ROOT)
  )

  /** `researcher:orcid:<id with valid checksum>` | `researcher:sc:v1:<hash>`. */
  val Researcher: IdKind = new IdKind(
    "researcher",
    s"researcher:(?:orcid:\\d{4}-\\d{4}-\\d{4}-\\d{3}[0-9X]|sc:v1:$Hex)",
    s =>
      !s.startsWith("researcher:orcid:") || Orcid.hasValidChecksum(
        s.stripPrefix("researcher:orcid:")
      )
  )
  val Mention: IdKind = new IdKind("mention", s"mention:v1:$Hex")
  val MatchCandidate: IdKind = new IdKind("match candidate", s"mcand:v1:$Hex")
  val CoauthorEdge: IdKind = new IdKind("coauthor edge", s"coedge:v1:$Hex")
  val GraphEdge: IdKind = new IdKind("graph edge", s"gedge:v1:$Hex")
  val Evidence: IdKind = new IdKind("evidence", s"evidence:v1:$Hex")
  val Chunk: IdKind = new IdKind("chunk", s"chunk:v1:$Hex")
  val Profile: IdKind = new IdKind("profile", s"profile:v1:$Hex")
  val Run: IdKind = new IdKind("run", s"run:v1:$Hex")
  val Bundle: IdKind = new IdKind("evidence bundle", s"bundle:v1:$Hex")
  val Venue: IdKind = new IdKind("venue", s"venue:$Ns:$Local")
  val Institution: IdKind = new IdKind("institution", s"inst:$Ns:$Local")
  val Topic: IdKind = new IdKind("topic", s"topic:$Ns:$Local")
  val DatasetSnapshot: IdKind = new IdKind(
    "dataset snapshot",
    "snapshot:[a-z0-9][a-z0-9_.-]{0,63}:[A-Za-z0-9][A-Za-z0-9_.-]{0,127}"
  )

  /** The ID kind a graph node of the given class must use. */
  def forNode(c: NodeClass): List[IdKind] = c match
    case NodeClass.Researcher => List(Researcher)
    case NodeClass.AuthorMention => List(Mention)
    case NodeClass.Work => List(Work)
    case NodeClass.Venue => List(Venue)
    case NodeClass.Institution => List(Institution)
    case NodeClass.Topic => List(Topic)
    case NodeClass.TextChunk => List(Chunk, Profile)
    case NodeClass.DatasetSnapshot => List(DatasetSnapshot)

/** ORCID iDs: 16 characters in four hyphenated groups, last character a check digit (ISO 7064
  * 11,2).
  */
object Orcid:
  private val Shape = Pattern.compile("\\d{4}-\\d{4}-\\d{4}-\\d{3}[0-9X]")

  def checkChar(first15Digits: String): Char =
    var total = 0
    first15Digits.foreach(c => total = (total + (c - '0')) * 2)
    val result = (12 - total % 11) % 11
    if result == 10 then 'X' else ('0' + result).toChar

  /** `canonical` is the hyphenated form, for example `0000-0002-1825-0097`. */
  def hasValidChecksum(canonical: String): Boolean =
    canonical != null && Shape.matcher(canonical).matches() && {
      val digits = canonical.replace("-", "")
      checkChar(digits.take(15)) == digits.charAt(15)
    }

  /** Accepts the bare iD or an `orcid.org` URL, any case of `x`. Returns the canonical form. */
  def normalize(raw: String): Validated[String] =
    if raw == null then Left(List(ValidationError("orcid", "orcid.malformed", "missing")))
    else
      val s = raw.trim
        .replaceFirst("(?i)^https?://orcid\\.org/", "")
        .replaceFirst("(?i)^orcid\\.org/", "")
        .toUpperCase(Locale.ROOT)
      if hasValidChecksum(s) then Right(s)
      else
        Left(
          List(
            ValidationError(
              "orcid",
              "orcid.malformed",
              s"not a valid ORCID iD (shape or checksum): '${Validation.abbreviate(raw)}'"
            )
          )
        )

private def idError[A](code: String, msg: String): Validated[A] =
  Left(List(ValidationError("id", code, msg)))

private def requireNonBlank(label: String, v: String): Validated[String] =
  if v == null || v.trim.isEmpty then idError("id.input", s"$label must not be blank")
  else if !Utf8.wellFormed(v) then
    idError("id.encoding", s"$label is not well-formed Unicode (lone surrogate)")
  else Right(v)

/** Hash with the well-formedness check made explicit: a lone surrogate in any field is an
  * `id.encoding` error, never an exception and never a silent `?`.
  */
private[core] def hashed(tag: String, fields: Seq[String]): Validated[String] =
  if fields.forall(Utf8.wellFormed) then Right(Hashing.idHash(tag, fields))
  else idError("id.encoding", s"hash input for $tag is not well-formed Unicode (lone surrogate)")

/** Work IDs. Formula: `work:<namespace>:<authoritative source id>`, for example
  * `work:dblp:journals/jacm/Smith20` and `work:doi:10.1000/xyz123` (DOI lowercased, URL prefix and
  * `doi:` removed). A work without any authoritative ID gets `work:sc:v1:` +
  * `Hashing.idHash("work-sc/v1", [source, sourceRecordId])`.
  */
object WorkId:
  def of(namespace: String, sourceId: String): Validated[String] =
    requireNonBlank("sourceId", sourceId).flatMap { _ =>
      val id = s"work:$namespace:${sourceId.trim}"
      if IdKinds.Work.isValid(id) then Right(id)
      else
        idError(
          "id.malformed",
          s"cannot form a work ID from namespace '$namespace' and '${Validation.abbreviate(sourceId)}'"
        )
    }

  def dblp(key: String): Validated[String] = of("dblp", key)

  def normalizeDoi(raw: String): Validated[String] =
    requireNonBlank("doi", raw).flatMap { r =>
      val d = r.trim
        .replaceFirst("(?i)^https?://(dx\\.)?doi\\.org/", "")
        .replaceFirst("(?i)^doi:\\s*", "")
        .toLowerCase(Locale.ROOT)
      if d.startsWith("10.") && d.length > 3 && DoiShape.matcher(d).matches() then Right(d)
      else idError("doi.malformed", s"not a DOI: '${Validation.abbreviate(raw)}'")
    }

  /** After trimming: `10.` plus at least one character, none of them whitespace (any Unicode
    * space), control or surrogate-only.
    */
  private val DoiShape: Pattern = Pattern.compile("10\\.[^\\s\\p{Cc}\\p{Z}]+")

  def doi(raw: String): Validated[String] = normalizeDoi(raw).flatMap(d => of("doi", d))

  def scholarChain(source: String, sourceRecordId: String): Validated[String] =
    for
      s <- requireNonBlank("source", source)
      r <- requireNonBlank("sourceRecordId", sourceRecordId)
    yield "work:sc:v1:" + Hashing.idHash("work-sc/v1", Seq(s, r))

/** Researcher IDs. Formula: `researcher:orcid:<ORCID with valid checksum>` when an ORCID is
  * validated, otherwise `researcher:sc:v1:` + `Hashing.idHash("researcher-sc/v1", [clusterKey])`.
  * The entity-resolution stage chooses `clusterKey` (recommended: the smallest mention ID of the
  * cluster under [[PairOrder]], so that the ID does not depend on input order).
  */
object ResearcherId:
  def fromOrcid(raw: String): Validated[String] = Orcid.normalize(raw).map("researcher:orcid:" + _)

  def scholarChain(clusterKey: String): Validated[String] =
    requireNonBlank("clusterKey", clusterKey).map(k =>
      "researcher:sc:v1:" + Hashing.idHash("researcher-sc/v1", Seq(k))
    )

/** Author mention IDs. Formula: `mention:v1:` + `Hashing.idHash("mention/v1", [workId, position])`
  * with `position` the 1-based decimal author position.
  */
object MentionId:
  def of(workId: String, position: Int): Validated[String] =
    if !IdKinds.Work.isValid(workId) then
      idError("id.malformed", s"malformed work ID '${Validation.abbreviate(workId)}'")
    else if position < 1 then idError("id.input", s"position must be >= 1 but was $position")
    else Right("mention:v1:" + Hashing.idHash("mention/v1", Seq(workId, position.toString)))

/** Coauthor edge IDs. Formula: `coedge:v1:` + `Hashing.idHash("coedge/v1", [a, b, windowStartYear,
  * windowEndYear, policyVersion])` where `(a, b)` is the canonical pair (a before b in
  * [[PairOrder]]). Either argument order gives the same ID. Self-pairs and invalid windows are
  * rejected.
  */
object CoauthorEdgeId:
  def of(
      r1: String,
      r2: String,
      startYear: Int,
      endYear: Int,
      policyVersion: String
  ): Validated[String] =
    for
      pair <- CanonicalPair.of(r1, r2)
      _ <- Validation.toValidated((), Validation.window("window", startYear, endYear))
      p <- requireNonBlank("policyVersion", policyVersion)
    yield "coedge:v1:" + Hashing.idHash(
      "coedge/v1",
      Seq(pair.a, pair.b, startYear.toString, endYear.toString, p)
    )

/** Match candidate IDs. Formula: `mcand:v1:` + `Hashing.idHash("mcand/v1", [kind.wire, left, right,
  * blockingKey, policyVersion])`. For a symmetric kind (`mention-to-mention`, `work-to-work`) the
  * pair is put in canonical order first ([[PairOrder]]), so either argument order gives the same
  * ID. For `mention-to-external-researcher` the order is fixed: left is the mention. Both IDs must
  * be valid stable IDs of the kind's classes, and a self-pair is rejected.
  */
object MatchCandidateId:
  def of(
      kind: MatchCandidateKind,
      left: String,
      right: String,
      blockingKey: String,
      policyVersion: String
  ): Validated[String] =
    for
      pair <- ordered(kind, left, right)
      k <- requireNonBlank("blockingKey", blockingKey)
      p <- requireNonBlank("policyVersion", policyVersion)
      h <- hashed("mcand/v1", Seq(kind.wire, pair.a, pair.b, k, p))
    yield "mcand:v1:" + h

  /** The (left, right) pair in the order the record stores it, after checking the ID classes. */
  def ordered(kind: MatchCandidateKind, left: String, right: String): Validated[CanonicalPair] =
    if !kind.leftKind.isValid(left) then
      idError("id.malformed", s"leftId is not a valid ${kind.leftKind.name} ID for ${kind.wire}")
    else if !kind.rightKind.isValid(right) then
      idError("id.malformed", s"rightId is not a valid ${kind.rightKind.name} ID for ${kind.wire}")
    else if kind.symmetric then CanonicalPair.of(left, right)
    else if left == right then idError("pair.self", "a candidate cannot pair an ID with itself")
    else Right(CanonicalPair(left, right))

/** Graph edge IDs. Formula: `gedge:v1:` + `Hashing.idHash("gedge/v1", [edgeType, from, to,
  * policyVersion] ++ sortedEvidenceRefs)`. For an undirected edge class the endpoints are put in
  * canonical order first. The evidence references are sorted by [[PairOrder]] and de-duplicated.
  */
object GraphEdgeId:
  def of(
      edgeType: EdgeClass,
      from: String,
      to: String,
      policyVersion: String,
      evidenceRefs: Seq[String]
  ): Validated[String] =
    for
      f <- requireNonBlank("from", from)
      t <- requireNonBlank("to", to)
      p <- requireNonBlank("policyVersion", policyVersion)
      ends <-
        if edgeType.undirected then CanonicalPair.of(f, t).map(c => (c.a, c.b)) else Right((f, t))
      ev = evidenceRefs.distinct.sorted(using PairOrder.ordering)
      h <- hashed("gedge/v1", Seq(edgeType.wire, ends._1, ends._2, p) ++ ev)
    yield "gedge:v1:" + h

/** Evidence IDs. Formula: `evidence:v1:` + `Hashing.idHash("evidence/v1", [evidenceType,
  * opt(workId), sourceUri, opt(chunkId)] ++ pathFields)`. `opt(None)` is `"N"` and `opt(Some(x))`
  * is `"S" + x`. `pathFields` is `["N"]` for no path and `["P", n, step1 .. stepN]` for a path of n
  * steps.
  */
object EvidenceId:
  private def opt(v: Option[String]): String = v.fold("N")("S" + _)

  def of(
      evidenceType: EvidenceType,
      workId: Option[String],
      sourceUri: String,
      chunkId: Option[String],
      graphPath: Option[Vector[String]]
  ): Validated[String] =
    requireNonBlank("sourceUri", sourceUri).flatMap { u =>
      val path = graphPath.fold(Seq("N"))(p => Seq("P", p.size.toString) ++ p)
      hashed(
        "evidence/v1",
        Seq(evidenceType.wire, opt(workId), u, opt(chunkId)) ++ path
      ).map("evidence:v1:" + _)
    }

/** Evidence bundle IDs. Formula: `bundle:v1:` + `Hashing.idHash("bundle/v1", [queryId] ++
  * evidenceIds sorted by [[PairOrder]])`. The bundle ID does not depend on the order in which items
  * were retrieved.
  */
object BundleId:
  def of(queryId: String, evidenceIds: Seq[String]): Validated[String] =
    requireNonBlank("queryId", queryId).flatMap(q =>
      hashed("bundle/v1", q +: evidenceIds.sorted(using PairOrder.ordering))
        .map("bundle:v1:" + _)
    )

/** Chunk and profile IDs. Formula: `chunk:v1:` (or `profile:v1:`) + `Hashing.idHash("chunk/v1" or
  * "profile/v1", [entityId, sourceVersion, documentType, opt(ordinal), textHash])`. `textHash` is
  * `Hashing.textHash(text)`. `opt` is as in [[EvidenceId]].
  */
object ChunkId:
  private def build(
      prefix: String,
      entityId: String,
      sourceVersion: String,
      documentType: String,
      ordinal: Option[Int],
      textHash: String
  ): Validated[String] =
    for
      e <- requireNonBlank("entityId", entityId)
      v <- requireNonBlank("sourceVersion", sourceVersion)
      d <- requireNonBlank("documentType", documentType)
      h <-
        if textHash != null && textHash.matches("[0-9a-f]{64}") then Right(textHash)
        else idError("id.input", "textHash must be 64 lowercase hex characters")
    yield s"$prefix:v1:" + Hashing.idHash(
      s"$prefix/v1",
      Seq(e, v, d, ordinal.fold("N")(o => "S" + o.toString), h)
    )

  def chunk(
      entityId: String,
      sourceVersion: String,
      documentType: String,
      ordinal: Option[Int],
      textHash: String
  ): Validated[String] =
    build("chunk", entityId, sourceVersion, documentType, ordinal, textHash)

  def profile(
      entityId: String,
      sourceVersion: String,
      documentType: String,
      ordinal: Option[Int],
      textHash: String
  ): Validated[String] =
    build("profile", entityId, sourceVersion, documentType, ordinal, textHash)

/** Run IDs. Formula: `run:v1:` + `Hashing.idHash("run/v1", [codeVersion, configHash, nonce] ++ for
  * each input sorted by (dataset, snapshot, checksum): [dataset, snapshot, checksumSha256])`. No
  * timestamp, host or counter enters the hash: the same manifest content always gives the same run
  * ID, and a deliberate rerun changes `nonce` to get a new one.
  */
object RunId:
  /** The run ID in a form that is safe inside a file path (no colon): `run:v1:<hex>` becomes
    * `v1-<hex>`.
    */
  def pathToken(runId: String): Validated[String] =
    if IdKinds.Run.isValid(runId) then Right(runId.stripPrefix("run:").replace(':', '-'))
    else idError("id.malformed", s"not a valid run ID: '${Validation.abbreviate(runId)}'")

  def of(
      codeVersion: String,
      configHash: String,
      nonce: String,
      inputs: Seq[InputSnapshot]
  ): Validated[String] =
    for
      c <- requireNonBlank("codeVersion", codeVersion)
      h <- requireNonBlank("configHash", configHash)
      n <- requireNonBlank("nonce", nonce)
      sorted = inputs.sortBy(i => (i.dataset, i.snapshot, i.checksumSha256))(using
        Ordering.Tuple3(PairOrder.ordering, PairOrder.ordering, PairOrder.ordering)
      )
      hex <- hashed(
        "run/v1",
        Seq(c, h, n) ++ sorted.flatMap(i => Seq(i.dataset, i.snapshot, i.checksumSha256))
      )
    yield "run:v1:" + hex
