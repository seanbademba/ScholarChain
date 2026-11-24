package io.scholarchain.core

/** Which fields of a batch record are run-specific, as plain data.
  *
  * @param recordType
  *   the Scala record type (as in `DatasetContract.recordType`)
  * @param family
  *   the schema family name (`SchemaFamily.name`)
  * @param runSpecificFields
  *   JSON paths of the fields that may differ between two runs over the same inputs and config.
  *   `a.b` is a nested object key and `a[]` means every element of an array, for example
  *   `authors[].provenance.runId`. Every other field must be byte-equal.
  */
final case class DeterminismRule(
    recordType: String,
    family: String,
    runSpecificFields: List[String]
)

/** The determinism contract of the batch pipeline (Phase 4 gate: "equivalent logical output on
  * rerun").
  *
  * Rule: a rerun over the same input snapshots with the same configuration and code version writes
  * records that are equal in every field EXCEPT the run-specific fields below. Nothing in a batch
  * record may come from the wall clock, a host, a counter or an iteration order that is not fixed
  * (records and maps are written in a fixed order).
  *
  * Run-specific, for every batch record that has provenance: `provenance.runId` (a deliberate rerun
  * changes the run ID through the manifest `nonce`). Additionally:
  *   - `MatchDecision`: `runId` and `decidedAt`. `decidedAt` is the `createdAt` of the producing
  *     run's [[RunManifest]] (see [[MatchDecision.forRun]]), so it is a function of the run, not of
  *     the clock.
  *   - `RunManifest`: `runId`, `nonce` and `createdAt`. The inputs, code version and config hash
  *     are deterministic.
  *
  * Deterministic, which must be equal across reruns: every ID (`workId`, `mentionId`,
  * `candidateId`, `edgeId`, ...; none of them hashes a run ID or a time), every payload field,
  * `provenance.sourceDataset`, `provenance.sourceRecordId`, `provenance.sourceSnapshot`,
  * `provenance.codeVersion` and `provenance.schemaVersion`.
  *
  * Runtime records (`EvidenceBundle.createdAt`, `AnswerResponse.generatedAt`) are not batch output
  * and are outside this contract.
  */
object DeterminismContract:

  private val ProvRun = "provenance.runId"

  private def r(recordType: String, fam: SchemaFamily, extra: String*): DeterminismRule =
    DeterminismRule(recordType, fam.name, ProvRun :: extra.toList)

  /** One rule per batch record type. */
  val rules: List[DeterminismRule] = List(
    r("WorkRecord", SchemaVersions.Work, s"authors[].$ProvRun"),
    r("AuthorMention", SchemaVersions.AuthorMention),
    r("PublicationTeam", SchemaVersions.PublicationTeam),
    r("CoauthorPairCandidate", SchemaVersions.CoauthorPair),
    r("RejectRecord", SchemaVersions.Reject),
    r("Venue", SchemaVersions.Venue),
    r("Institution", SchemaVersions.Institution),
    r("Topic", SchemaVersions.Topic),
    r("MatchCandidate", SchemaVersions.MatchCandidate),
    r("MatchDecision", SchemaVersions.MatchDecision, "runId", "decidedAt"),
    r("CanonicalResearcher", SchemaVersions.CanonicalResearcher),
    r("AuthorshipRecord", SchemaVersions.Authorship),
    r("CoauthorEdge", SchemaVersions.CoauthorEdge),
    r("ResearcherMetrics", SchemaVersions.ResearcherMetrics),
    r("GraphNode", SchemaVersions.GraphNode),
    r("GraphEdge", SchemaVersions.GraphEdge),
    // the manifest has no provenance: it IS the run
    DeterminismRule(
      "RunManifest",
      SchemaVersions.RunManifest.name,
      List("runId", "nonce", "createdAt")
    )
  )

  def forRecordType(recordType: String): Option[DeterminismRule] =
    rules.find(_.recordType == recordType)

  def forFamily(family: String): Option[DeterminismRule] = rules.find(_.family == family)

  /** Fixed marker written in place of a blanked run-specific value. */
  val Blanked: ujson.Value = ujson.Null

  /** The record as JSON with every run-specific field set to JSON `null`, or an error when the
    * record type has no rule (a runtime record, or a type missing from [[rules]]).
    */
  def normalizeJson(family: String, json: ujson.Value): Validated[ujson.Value] =
    forFamily(family) match
      case None =>
        Left(
          List(
            ValidationError(
              "$",
              "determinism.unknown",
              s"no determinism rule for record family '$family'"
            )
          )
        )
      case Some(rule) =>
        val copy = ujson.read(ujson.write(json))
        rule.runSpecificFields.foreach(p => blankAt(copy, p.split('.').toList))
        Right(copy)

  /** The "logical form" of a record: its compact JSON with the run-specific fields blanked. Two
    * records are logically equivalent when their logical forms are equal.
    */
  def logicalForm[A](a: A)(using c: RecordContract[A]): Validated[String] =
    normalizeJson(c.family.name, ujson.read(Codec.write(a))).map(ujson.write(_))

  def logicallyEquivalent[A](x: A, y: A)(using RecordContract[A]): Boolean =
    (logicalForm(x), logicalForm(y)) match
      case (Right(a), Right(b)) => a == b
      case _ => false

  /** Logical form of one JSON Lines line, for readers that hold only text. */
  def logicalFormOfLine(family: String, line: String): Validated[String] =
    try normalizeJson(family, ujson.read(line)).map(ujson.write(_))
    catch
      case _: Exception =>
        Left(List(ValidationError("$", "wire.malformed", "not valid JSON")))

  private def blankAt(v: ujson.Value, segs: List[String]): Unit = segs match
    case Nil => ()
    case seg :: rest =>
      val isArray = seg.endsWith("[]")
      val name = if isArray then seg.dropRight(2) else seg
      v match
        case o: ujson.Obj =>
          o.value.get(name).foreach { child =>
            if isArray then
              child match
                case a: ujson.Arr => a.value.foreach(e => blankAt(e, rest))
                case _ => ()
            else if rest.isEmpty then o.value(name) = Blanked
            else blankAt(child, rest)
          }
        case _ => ()
