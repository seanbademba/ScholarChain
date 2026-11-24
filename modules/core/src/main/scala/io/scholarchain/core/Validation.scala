package io.scholarchain.core

/** One rule violation. `path` locates the field, `code` is a stable machine-readable rule id. */
final case class ValidationError(path: String, code: String, message: String):
  override def toString: String = s"[$code] $path: $message"

/** Result type of every validating operation. Validation never throws. */
type Validated[A] = Either[List[ValidationError], A]

/** A versioned record family. `current` is what writers emit. `supported` is what readers accept.
  */
final case class SchemaFamily(name: String, current: Int, supported: Set[Int]):
  def supports(v: Int): Boolean = supported.contains(v)

/** Schema version constants, one per record family. Every persisted record states its version (in
  * `provenance.schemaVersion` for data records, in `schemaVersion` for runtime records). Changing a
  * record's wire shape means a new version here and a new golden file.
  */
object SchemaVersions:
  private def v1(name: String) = SchemaFamily(name, 1, Set(1))

  val Work: SchemaFamily = v1("work")
  val AuthorMention: SchemaFamily = v1("author-mention")
  val CanonicalResearcher: SchemaFamily = v1("canonical-researcher")
  val Authorship: SchemaFamily = v1("authorship")
  val PublicationTeam: SchemaFamily = v1("publication-team")
  val CoauthorPair: SchemaFamily = v1("coauthor-pair")
  val CoauthorEdge: SchemaFamily = v1("coauthor-edge")
  val ResearcherMetrics: SchemaFamily = v1("researcher-metrics")
  val Venue: SchemaFamily = v1("venue")
  val Institution: SchemaFamily = v1("institution")
  val Topic: SchemaFamily = v1("topic")
  val MatchCandidate: SchemaFamily = v1("match-candidate")
  val MatchDecision: SchemaFamily = v1("match-decision")
  val GraphNode: SchemaFamily = v1("graph-node")
  val GraphEdge: SchemaFamily = v1("graph-edge")
  val Reject: SchemaFamily = v1("reject")
  val RunManifest: SchemaFamily = v1("run-manifest")
  val EvidenceItem: SchemaFamily = v1("evidence-item")
  val EvidenceBundle: SchemaFamily = v1("evidence-bundle")
  val QueryPlan: SchemaFamily = v1("query-plan")
  val AnswerResponse: SchemaFamily = v1("answer-response")
  val Config: SchemaFamily = v1("config")

  val all: List[SchemaFamily] = List(
    Work,
    AuthorMention,
    CanonicalResearcher,
    Authorship,
    PublicationTeam,
    CoauthorPair,
    CoauthorEdge,
    ResearcherMetrics,
    Venue,
    Institution,
    Topic,
    MatchCandidate,
    MatchDecision,
    GraphNode,
    GraphEdge,
    Reject,
    RunManifest,
    EvidenceItem,
    EvidenceBundle,
    QueryPlan,
    AnswerResponse,
    Config
  )

/** Small, allocation-light rule helpers. Each returns the list of violations (empty = valid). */
object Validation:

  val MinYear = 1000
  val MaxYear = 3000

  def toValidated[A](a: A, errors: List[ValidationError]): Validated[A] =
    if errors.isEmpty then Right(a) else Left(errors)

  private def err(path: String, code: String, msg: String): List[ValidationError] =
    List(ValidationError(path, code, msg))

  def nonBlank(path: String, v: String): List[ValidationError] =
    if v == null || v.trim.isEmpty then err(path, "required", "must not be blank") else Nil

  def nonBlankOpt(path: String, v: Option[String]): List[ValidationError] =
    v.toList.flatMap(nonBlank(path, _))

  /** Confidence, probability and similarity values: finite and within [0, 1]. */
  def confidence(path: String, v: Double): List[ValidationError] =
    if v >= 0.0 && v <= 1.0 then Nil // false for NaN and infinities
    else err(path, "confidence.range", s"must be within [0,1] but was $v")

  def finite(path: String, v: Double): List[ValidationError] =
    if v.isNaN || v.isInfinite then err(path, "number.finite", s"must be finite but was $v")
    else Nil

  def nonNegative(path: String, v: Long): List[ValidationError] =
    if v < 0 then err(path, "number.negative", s"must be >= 0 but was $v") else Nil

  def nonNegativeD(path: String, v: Double): List[ValidationError] =
    finite(path, v) ++ (if v < 0.0 then err(path, "number.negative", s"must be >= 0 but was $v")
                        else Nil)

  def year(path: String, y: Int): List[ValidationError] =
    if y < MinYear || y > MaxYear then
      err(path, "year.range", s"must be within [$MinYear,$MaxYear] but was $y")
    else Nil

  def yearOpt(path: String, y: Option[Int]): List[ValidationError] = y.toList.flatMap(year(path, _))

  /** A time window is valid when both years are plausible and start <= end. */
  def window(path: String, start: Int, end: Int): List[ValidationError] =
    year(s"$path.start", start) ++ year(s"$path.end", end) ++
      (if start > end then err(path, "window.order", s"start year $start is after end year $end")
       else Nil)

  def schemaVersion(path: String, family: SchemaFamily, v: Int): List[ValidationError] =
    if family.supports(v) then Nil
    else
      err(
        path,
        "schema.unsupported",
        s"schema version $v is not supported for '${family.name}' (supported: ${family.supported.toList.sorted.mkString(",")})"
      )

  def id(path: String, kind: IdKind, v: String): List[ValidationError] =
    if kind.isValid(v) then Nil
    else err(path, "id.malformed", s"not a valid ${kind.name} ID: '${abbreviate(v)}'")

  def idOpt(path: String, kind: IdKind, v: Option[String]): List[ValidationError] =
    v.toList.flatMap(id(path, kind, _))

  /** Provenance must be present, complete, tied to a run, and at a supported version of `family`.
    */
  def provenance(
      p: Provenance,
      family: SchemaFamily,
      path: String = "provenance"
  ): List[ValidationError] =
    if p == null then err(path, "provenance.missing", "provenance is required")
    else
      nonBlank(s"$path.sourceDataset", p.sourceDataset) ++
        nonBlank(s"$path.sourceRecordId", p.sourceRecordId) ++
        nonBlank(s"$path.sourceSnapshot", p.sourceSnapshot) ++
        nonBlank(s"$path.codeVersion", p.codeVersion) ++
        id(s"$path.runId", IdKinds.Run, p.runId) ++
        schemaVersion(s"$path.schemaVersion", family, p.schemaVersion)

  /** An ISO-8601 instant such as `2026-01-15T10:30:00Z`. */
  def instant(path: String, v: String): List[ValidationError] =
    try
      java.time.Instant.parse(v)
      Nil
    catch
      case _: Exception =>
        err(path, "instant.malformed", s"not an ISO-8601 instant: '${abbreviate(v)}'")

  def abbreviate(s: String): String =
    if s == null then "null" else if s.length > 80 then s.take(77) + "..." else s
