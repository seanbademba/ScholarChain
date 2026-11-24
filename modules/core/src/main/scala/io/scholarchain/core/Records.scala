package io.scholarchain.core

import scala.collection.immutable.SortedMap

import ScholarJson.*
import Validation as V

// =================================================================================================
// Shared value types
// =================================================================================================

/** Where a derived value came from. Every data record carries one.
  *
  * @param sourceDataset
  *   logical dataset name of the source (for example `dblp`, or the upstream dataset for derived
  *   data)
  * @param sourceRecordId
  *   ID of the source record in that dataset (for rejects without a key: `<file>@<byteOffset>`)
  * @param sourceSnapshot
  *   snapshot identifier of the source dataset (as in the dataset manifest)
  * @param runId
  *   run ID of the pipeline run that wrote this record (`run:v1:...`)
  * @param codeVersion
  *   version of the code that wrote this record (for example a git commit)
  * @param schemaVersion
  *   schema version of the record family that carries this provenance (see [[SchemaVersions]])
  */
final case class Provenance(
    sourceDataset: String,
    sourceRecordId: String,
    sourceSnapshot: String,
    runId: String,
    codeVersion: String,
    schemaVersion: Int
)

object Provenance:
  given rw: ReadWriter[Provenance] = macroRW

/** An inclusive range of publication years. Valid when `startYear <= endYear`. */
final case class GraphWindow(startYear: Int, endYear: Int)

object GraphWindow:
  given rw: ReadWriter[GraphWindow] = macroRW

  def validate(path: String, w: GraphWindow): List[ValidationError] =
    if w == null then List(ValidationError(path, "required", "window is required"))
    else V.window(path, w.startYear, w.endYear)

/** One immutable input of a run: a dataset snapshot and the SHA-256 of its content. */
final case class InputSnapshot(dataset: String, snapshot: String, checksumSha256: String)

object InputSnapshot:
  given rw: ReadWriter[InputSnapshot] = macroRW

private def under(prefix: String, errs: List[ValidationError]): List[ValidationError] =
  errs.map(e => e.copy(path = s"$prefix.${e.path}"))

private def orcidOpt(path: String, v: Option[String]): List[ValidationError] =
  v.toList.flatMap { o =>
    if Orcid.hasValidChecksum(o) then Nil
    else
      List(
        ValidationError(path, "orcid.malformed", s"not a canonical ORCID iD: '${V.abbreviate(o)}'")
      )
  }

private def sameAs(
    path: String,
    a: String,
    other: String,
    otherPath: String
): List[ValidationError] =
  if a == other then Nil
  else
    List(ValidationError(path, "inconsistent", s"must equal $otherPath ('${V.abbreviate(other)}')"))

private def provOf(p: Provenance): Option[Provenance] = Option(p)

/** `provenance.sourceDataset` of a source-bound record must be a known source wire value (for
  * example `dblp`, `semantic-scholar`), the same string as the dataset manifest id.
  */
private def knownSource(path: String, p: Provenance): List[ValidationError] =
  provOf(p).toList.flatMap { pv =>
    if pv.sourceDataset == null || SourceType.fromWire(pv.sourceDataset).isDefined then Nil
    else
      List(
        ValidationError(
          path,
          "source.unknown",
          s"not a known source dataset id: '${V.abbreviate(pv.sourceDataset)}'"
        )
      )
  }

/** `provenance.sourceDataset` must equal `source.wire`. */
private def sourceMatches(path: String, source: SourceType, p: Provenance): List[ValidationError] =
  if source == null then Nil
  else
    provOf(p).toList.flatMap(pv =>
      if pv.sourceDataset == null || pv.sourceDataset == source.wire then Nil
      else
        List(
          ValidationError(
            path,
            "inconsistent",
            s"must equal source ('${source.wire}'), but was '${V.abbreviate(pv.sourceDataset)}'"
          )
        )
    )

// =================================================================================================
// Works and authors
// =================================================================================================

/** One author position on a work, as stated by a source (before entity resolution). */
final case class AuthorMention(
    mentionId: String,
    workId: String,
    position: Int,
    rawName: String,
    normalizedName: String,
    orcid: Option[String] = None,
    sourceAuthorId: Option[String] = None,
    affiliationRaw: Option[String] = None,
    institutionId: Option[String] = None,
    provenance: Provenance
)

object AuthorMention:
  given rw: ReadWriter[AuthorMention] = macroRW
  given contract: RecordContract[AuthorMention] =
    RecordContract(SchemaVersions.AuthorMention, validate)

  def validate(m: AuthorMention): List[ValidationError] =
    V.provenance(m.provenance, SchemaVersions.AuthorMention) ++
      knownSource("provenance.sourceDataset", m.provenance) ++
      V.id("workId", IdKinds.Work, m.workId) ++
      V.id("mentionId", IdKinds.Mention, m.mentionId) ++
      (if m.position < 1 then List(ValidationError("position", "number.range", "must be >= 1"))
       else Nil) ++
      (if MentionId.of(m.workId, m.position) == Right(m.mentionId) then Nil
       else
         List(
           ValidationError("mentionId", "inconsistent", "must equal MentionId.of(workId, position)")
         )) ++
      V.nonBlank("rawName", m.rawName) ++
      V.nonBlank("normalizedName", m.normalizedName) ++
      orcidOpt("orcid", m.orcid) ++
      V.nonBlankOpt("sourceAuthorId", m.sourceAuthorId) ++
      V.idOpt("institutionId", IdKinds.Institution, m.institutionId)

/** A normalized publication from one source. `authors` is the ordered author sequence. */
final case class WorkRecord(
    workId: String,
    source: SourceType,
    sourceRecordId: String,
    title: String,
    normalizedTitle: String,
    year: Option[Int] = None,
    venueId: Option[String] = None,
    venueName: Option[String] = None,
    workType: Option[String] = None,
    doi: Option[String] = None,
    arxivId: Option[String] = None,
    links: Vector[String] = Vector.empty,
    topicIds: Vector[String] = Vector.empty,
    authors: Vector[AuthorMention],
    abstractTextRef: Option[String] = None,
    provenance: Provenance
)

object WorkRecord:
  given rw: ReadWriter[WorkRecord] = macroRW
  given contract: RecordContract[WorkRecord] = RecordContract(SchemaVersions.Work, validate)

  /** `workId` must be derivable from the record: `work:<source.wire>:<sourceRecordId>`, the hash
    * form `work:sc:v1:...` of (source.wire, sourceRecordId), or `work:doi:<doi>` of the record's
    * own DOI.
    */
  private def workIdErrors(w: WorkRecord): List[ValidationError] =
    if w.workId == null || w.source == null || w.sourceRecordId == null then Nil
    else
      val id = Right(w.workId)
      val viaSource = WorkId.of(w.source.wire, w.sourceRecordId)
      val viaHash = WorkId.scholarChain(w.source.wire, w.sourceRecordId)
      val viaDoi = w.doi.fold[Validated[String]](Left(Nil))(WorkId.doi)
      if id == viaSource || id == viaHash || id == viaDoi then Nil
      else
        List(
          ValidationError(
            "workId",
            "inconsistent",
            "must equal work:<source>:<sourceRecordId>, its work:sc:v1 hash form, or work:doi:<doi> of the record's DOI"
          )
        )

  def validate(w: WorkRecord): List[ValidationError] =
    V.provenance(w.provenance, SchemaVersions.Work) ++
      sourceMatches("provenance.sourceDataset", w.source, w.provenance) ++
      V.id("workId", IdKinds.Work, w.workId) ++
      workIdErrors(w) ++
      V.nonBlank("sourceRecordId", w.sourceRecordId) ++
      provOf(w.provenance).toList.flatMap(p =>
        sameAs("sourceRecordId", w.sourceRecordId, p.sourceRecordId, "provenance.sourceRecordId")
      ) ++
      V.nonBlank("title", w.title) ++
      V.nonBlank("normalizedTitle", w.normalizedTitle) ++
      V.yearOpt("year", w.year) ++
      V.idOpt("venueId", IdKinds.Venue, w.venueId) ++
      w.doi.toList.flatMap(d =>
        WorkId.normalizeDoi(d) match
          case Right(n) if n == d => Nil
          case _ =>
            List(
              ValidationError(
                "doi",
                "doi.malformed",
                s"must be a normalized lowercase DOI: '${V.abbreviate(d)}'"
              )
            )
      ) ++
      w.topicIds.zipWithIndex.flatMap((t, i) => V.id(s"topicIds[$i]", IdKinds.Topic, t)) ++
      w.authors.zipWithIndex.flatMap { (a, i) =>
        under(s"authors[$i]", AuthorMention.validate(a)) ++
          (if a != null then
             sourceMatches(s"authors[$i].provenance.sourceDataset", w.source, a.provenance)
           else Nil) ++
          (if a != null && a.workId != w.workId then
             List(ValidationError(s"authors[$i].workId", "inconsistent", "must equal workId"))
           else Nil) ++
          (if a != null && a.position != i + 1 then
             List(
               ValidationError(
                 s"authors[$i].position",
                 "inconsistent",
                 s"must be ${i + 1} (1-based author order)"
               )
             )
           else Nil)
      }

/** One author slot of a publication team (a mention reference, not the full mention). */
final case class TeamAuthor(
    position: Int,
    mentionId: String,
    normalizedName: String,
    orcid: Option[String] = None
)

object TeamAuthor:
  given rw: ReadWriter[TeamAuthor] = macroRW

/** The ordered author mentions of one retained work. One record per work. */
final case class PublicationTeam(
    workId: String,
    year: Option[Int] = None,
    venueId: Option[String] = None,
    teamSize: Int,
    authors: Vector[TeamAuthor],
    provenance: Provenance
)

object PublicationTeam:
  given rw: ReadWriter[PublicationTeam] = macroRW
  given contract: RecordContract[PublicationTeam] =
    RecordContract(SchemaVersions.PublicationTeam, validate)

  def validate(t: PublicationTeam): List[ValidationError] =
    V.provenance(t.provenance, SchemaVersions.PublicationTeam) ++
      V.id("workId", IdKinds.Work, t.workId) ++
      V.yearOpt("year", t.year) ++
      V.idOpt("venueId", IdKinds.Venue, t.venueId) ++
      (if t.authors.isEmpty then
         List(ValidationError("authors", "required", "a team has at least one author"))
       else Nil) ++
      (if t.teamSize != t.authors.size then
         List(
           ValidationError(
             "teamSize",
             "inconsistent",
             s"must equal authors.size (${t.authors.size})"
           )
         )
       else Nil) ++
      t.authors.zipWithIndex.flatMap { (a, i) =>
        V.id(s"authors[$i].mentionId", IdKinds.Mention, a.mentionId) ++
          (if a.position != i + 1 then
             List(ValidationError(s"authors[$i].position", "inconsistent", s"must be ${i + 1}"))
           else if MentionId.of(t.workId, a.position) != Right(a.mentionId) then
             List(
               ValidationError(
                 s"authors[$i].mentionId",
                 "inconsistent",
                 "must equal MentionId.of(workId, position)"
               )
             )
           else Nil) ++
          orcidOpt(s"authors[$i].orcid", a.orcid)
      }

/** An unordered coauthor pair of one work, between two author mentions, before entity resolution.
  * `mentionA` sorts before `mentionB` in [[PairOrder]] (strictly: self-pairs are invalid).
  */
final case class CoauthorPairCandidate(
    workId: String,
    year: Option[Int] = None,
    mentionA: String,
    mentionB: String,
    positionA: Int,
    positionB: Int,
    teamSize: Int,
    provenance: Provenance
)

object CoauthorPairCandidate:
  given rw: ReadWriter[CoauthorPairCandidate] = macroRW
  given contract: RecordContract[CoauthorPairCandidate] =
    RecordContract(SchemaVersions.CoauthorPair, validate)

  def validate(c: CoauthorPairCandidate): List[ValidationError] =
    V.provenance(c.provenance, SchemaVersions.CoauthorPair) ++
      V.id("workId", IdKinds.Work, c.workId) ++
      V.yearOpt("year", c.year) ++
      V.id("mentionA", IdKinds.Mention, c.mentionA) ++
      V.id("mentionB", IdKinds.Mention, c.mentionB) ++
      CanonicalPair.orderErrors("mentionA", c.mentionA, c.mentionB) ++
      (if c.positionA < 1 || c.positionB < 1 || c.positionA == c.positionB then
         List(ValidationError("positionA", "number.range", "positions must be >= 1 and distinct"))
       else Nil) ++
      (if c.teamSize < 2 || c.positionA > c.teamSize || c.positionB > c.teamSize then
         List(ValidationError("teamSize", "number.range", "must be >= 2 and >= both positions"))
       else Nil) ++
      (if MentionId.of(c.workId, c.positionA) != Right(c.mentionA) then
         List(
           ValidationError("mentionA", "inconsistent", "must equal MentionId.of(workId, positionA)")
         )
       else Nil) ++
      (if MentionId.of(c.workId, c.positionB) != Right(c.mentionB) then
         List(
           ValidationError("mentionB", "inconsistent", "must equal MentionId.of(workId, positionB)")
         )
       else Nil)

// =================================================================================================
// Resolved identities
// =================================================================================================

/** A resolved researcher. `orcid` present means `researcherId` is `researcher:orcid:<orcid>`. */
final case class CanonicalResearcher(
    researcherId: String,
    displayName: String,
    orcid: Option[String] = None,
    nameVariants: Vector[String] = Vector.empty,
    institutionIds: Vector[String] = Vector.empty,
    mentionCount: Long,
    resolutionPolicyVersion: String,
    confidence: Double,
    provenance: Provenance
)

object CanonicalResearcher:
  given rw: ReadWriter[CanonicalResearcher] = macroRW
  given contract: RecordContract[CanonicalResearcher] =
    RecordContract(SchemaVersions.CanonicalResearcher, validate)

  def validate(r: CanonicalResearcher): List[ValidationError] =
    V.provenance(r.provenance, SchemaVersions.CanonicalResearcher) ++
      V.id("researcherId", IdKinds.Researcher, r.researcherId) ++
      V.nonBlank("displayName", r.displayName) ++
      orcidOpt("orcid", r.orcid) ++
      (r.orcid match
        case Some(o) if ResearcherId.fromOrcid(o) != Right(r.researcherId) =>
          List(
            ValidationError(
              "researcherId",
              "inconsistent",
              "an ORCID researcher must use researcher:orcid:<orcid>"
            )
          )
        case None if r.researcherId != null && r.researcherId.startsWith("researcher:orcid:") =>
          List(
            ValidationError("orcid", "inconsistent", "researcher:orcid IDs require the orcid field")
          )
        case _ => Nil) ++
      r.institutionIds.zipWithIndex.flatMap((x, i) =>
        V.id(s"institutionIds[$i]", IdKinds.Institution, x)
      ) ++
      V.nonNegative("mentionCount", r.mentionCount) ++
      V.nonBlank("resolutionPolicyVersion", r.resolutionPolicyVersion) ++
      V.confidence("confidence", r.confidence)

/** Links a resolved researcher to one author position of one work. */
final case class AuthorshipRecord(
    workId: String,
    researcherId: String,
    mentionId: String,
    position: Int,
    year: Option[Int] = None,
    matchConfidence: Double,
    provenance: Provenance
)

object AuthorshipRecord:
  given rw: ReadWriter[AuthorshipRecord] = macroRW
  given contract: RecordContract[AuthorshipRecord] =
    RecordContract(SchemaVersions.Authorship, validate)

  def validate(a: AuthorshipRecord): List[ValidationError] =
    V.provenance(a.provenance, SchemaVersions.Authorship) ++
      V.id("workId", IdKinds.Work, a.workId) ++
      V.id("researcherId", IdKinds.Researcher, a.researcherId) ++
      V.id("mentionId", IdKinds.Mention, a.mentionId) ++
      (if a.position < 1 then List(ValidationError("position", "number.range", "must be >= 1"))
       else Nil) ++
      V.yearOpt("year", a.year) ++
      V.confidence("matchConfidence", a.matchConfidence)

/** A pair that a Hadoop blocking job proposes and entity resolution decides on (README Phase 4 job
  * 5: candidates, not final guesses). It carries no decision.
  *
  * @param candidateId
  *   `mcand:v1:` + hash of (kind, canonical pair, blockingKey, policyVersion), see
  *   [[MatchCandidateId]]
  * @param kind
  *   what is paired. For a symmetric kind `leftId` sorts strictly before `rightId` ([[PairOrder]])
  * @param blockingKey
  *   the shared key that put the two in one block (for example the DOI, the ORCID, a name block)
  * @param blockingKeyType
  *   the rule that made the key, lowercase with hyphens (see [[BlockingKeyTypes]])
  * @param exactIdentifierEvidence
  *   exact identifiers that both sides share or that were matched, by identifier name (for example
  *   `doi` -> `10.1000/x`, `orcid` -> `0000-0002-1825-0097`); empty for name blocks
  * @param sourceDatasets
  *   source dataset ids of the two sides, [[PairOrder]]-sorted and distinct (known [[SourceType]]
  *   wire values)
  * @param features
  *   cheap features Hadoop chose to compute; may be empty, entity resolution computes the rest
  * @param candidateBlockSize
  *   number of members in the block this pair came from (at least 2), so that oversized blocks are
  *   visible downstream
  * @param policyVersion
  *   version of the blocking policy that produced the candidate
  */
final case class MatchCandidate(
    candidateId: String,
    kind: MatchCandidateKind,
    leftId: String,
    rightId: String,
    blockingKey: String,
    blockingKeyType: String,
    exactIdentifierEvidence: SortedMap[String, String],
    sourceDatasets: Vector[String],
    features: SortedMap[String, Double],
    candidateBlockSize: Int,
    policyVersion: String,
    provenance: Provenance
)

/** Known blocking key types. The field accepts any `[a-z][a-z0-9-]{0,63}` value; these are the ones
  * Phase 4 defines.
  */
object BlockingKeyTypes:
  val ExactDoi = "exact-doi"
  val ExactOrcid = "exact-orcid"
  val NameBlock = "name-block"
  val all: List[String] = List(ExactDoi, ExactOrcid, NameBlock)

object MatchCandidate:
  given rw: ReadWriter[MatchCandidate] = macroRW
  given contract: RecordContract[MatchCandidate] =
    RecordContract(SchemaVersions.MatchCandidate, validate)

  val MaxBlockingKeyChars = 512
  private val TypePattern = "[a-z][a-z0-9-]{0,63}"
  private val EvidenceKeyPattern = "[a-z][a-z0-9_]{0,31}"

  def validate(c: MatchCandidate): List[ValidationError] =
    V.provenance(c.provenance, SchemaVersions.MatchCandidate) ++
      (if c.kind == null then List(ValidationError("kind", "required", "kind is required"))
       else
         MatchCandidateId
           .ordered(c.kind, c.leftId, c.rightId)
           .fold(
             errs =>
               errs.map(e =>
                 e.copy(path = if e.path == "id" || e.path == "pair" then "leftId" else e.path)
               ),
             _ =>
               if c.kind.symmetric then CanonicalPair.orderErrors("leftId", c.leftId, c.rightId)
               else Nil
           ) ++
           (if MatchCandidateId.of(
                c.kind,
                c.leftId,
                c.rightId,
                c.blockingKey,
                c.policyVersion
              ) == Right(c.candidateId)
            then Nil
            else
              List(
                ValidationError(
                  "candidateId",
                  "inconsistent",
                  "must equal MatchCandidateId.of(kind, leftId, rightId, blockingKey, policyVersion)"
                )
              ))) ++
      V.id("candidateId", IdKinds.MatchCandidate, c.candidateId) ++
      V.nonBlank("blockingKey", c.blockingKey) ++
      (if c.blockingKey != null && !Utf8.wellFormed(c.blockingKey) then
         List(
           ValidationError("blockingKey", "id.encoding", "not well-formed Unicode (lone surrogate)")
         )
       else if c.blockingKey != null && c.blockingKey.length > MaxBlockingKeyChars then
         List(
           ValidationError(
             "blockingKey",
             "too.long",
             s"longer than $MaxBlockingKeyChars characters"
           )
         )
       else Nil) ++
      (if c.blockingKeyType != null && c.blockingKeyType.matches(TypePattern) then Nil
       else
         List(ValidationError("blockingKeyType", "blocking.type", s"must match $TypePattern"))) ++
      c.exactIdentifierEvidence.toList.flatMap { (k, v) =>
        (if k.matches(EvidenceKeyPattern) then Nil
         else
           List(
             ValidationError(
               s"exactIdentifierEvidence.$k",
               "evidence.key",
               s"key must match $EvidenceKeyPattern"
             )
           )
        ) ++ V.nonBlank(s"exactIdentifierEvidence.$k", v) ++
          (if v != null && !Utf8.wellFormed(v) then
             List(
               ValidationError(
                 s"exactIdentifierEvidence.$k",
                 "id.encoding",
                 "not well-formed Unicode (lone surrogate)"
               )
             )
           else Nil)
      } ++
      sourceErrors(c) ++
      c.features.toList.flatMap((k, v) =>
        V.nonBlank(s"features.$k", k) ++ V.finite(s"features.$k", v)
      ) ++
      (if c.candidateBlockSize < 2 then
         List(
           ValidationError(
             "candidateBlockSize",
             "number.range",
             "must be >= 2 (a block is a pair at least)"
           )
         )
       else Nil) ++
      V.nonBlank("policyVersion", c.policyVersion)

  private def sourceErrors(c: MatchCandidate): List[ValidationError] =
    val ss = c.sourceDatasets
    (if ss.isEmpty then
       List(ValidationError("sourceDatasets", "required", "at least one source dataset"))
     else Nil) ++
      ss.zipWithIndex.flatMap { (s, i) =>
        if s != null && SourceType.fromWire(s).isDefined then Nil
        else
          List(
            ValidationError(
              s"sourceDatasets[$i]",
              "source.unknown",
              s"not a known source dataset id: '${V.abbreviate(s)}'"
            )
          )
      } ++
      (if ss.distinct.size != ss.size then
         List(ValidationError("sourceDatasets", "duplicate", "source datasets must be distinct"))
       else if ss.forall(_ != null) && ss != ss.sorted(using PairOrder.ordering) then
         List(
           ValidationError(
             "sourceDatasets",
             "order",
             "source datasets must be sorted (UTF-8 byte order)"
           )
         )
       else Nil) ++
      (provOf(c.provenance).toList.flatMap { p =>
        if p.sourceDataset == null || ss.isEmpty then Nil
        else if ss.size == 1 then
          if ss.head == p.sourceDataset then Nil
          else
            List(
              ValidationError(
                "provenance.sourceDataset",
                "inconsistent",
                s"must equal the single source dataset '${ss.head}'"
              )
            )
        else if ss.contains(p.sourceDataset) || p.sourceDataset == SourceType.Derived.wire then Nil
        else
          List(
            ValidationError(
              "provenance.sourceDataset",
              "inconsistent",
              "must be one of sourceDatasets or 'derived'"
            )
          )
      })

  /** Build a candidate: puts a symmetric pair in canonical order, sorts and de-duplicates the
    * source datasets, derives the ID, and validates. Either argument order gives the same record.
    */
  def create(
      kind: MatchCandidateKind,
      leftId: String,
      rightId: String,
      blockingKey: String,
      blockingKeyType: String,
      exactIdentifierEvidence: SortedMap[String, String],
      sourceDatasets: Seq[String],
      features: SortedMap[String, Double],
      candidateBlockSize: Int,
      policyVersion: String,
      provenance: Provenance
  ): Validated[MatchCandidate] =
    for
      pair <- MatchCandidateId.ordered(kind, leftId, rightId)
      id <- MatchCandidateId.of(kind, leftId, rightId, blockingKey, policyVersion)
      c = MatchCandidate(
        id,
        kind,
        pair.a,
        pair.b,
        blockingKey,
        blockingKeyType,
        exactIdentifierEvidence,
        sourceDatasets.distinct.sorted(using PairOrder.ordering).toVector,
        features,
        candidateBlockSize,
        policyVersion,
        provenance
      )
      ok <- V.toValidated(c, validate(c))
    yield ok

/** One entity-resolution decision. Features are written in key order.
  *
  * `decidedAt` is NOT a wall-clock time. It is the `createdAt` of the [[RunManifest]] of the
  * producing run, so a rerun with the same manifest content writes the same bytes. Build decisions
  * with [[MatchDecision.forRun]] and check stored ones with [[MatchDecision.validateAgainst]]. See
  * [[DeterminismContract]] for which fields are run-specific.
  */
final case class MatchDecision(
    sourceId: String,
    targetId: String,
    features: SortedMap[String, Double],
    rulesFired: Vector[String] = Vector.empty,
    decision: MatchOutcome,
    confidence: Double,
    reasonCodes: Vector[String],
    policyVersion: String,
    modelVersion: Option[String] = None,
    runId: String,
    decidedAt: String,
    provenance: Provenance
)

object MatchDecision:
  given rw: ReadWriter[MatchDecision] = macroRW
  given contract: RecordContract[MatchDecision] =
    RecordContract(SchemaVersions.MatchDecision, validate)

  def validate(d: MatchDecision): List[ValidationError] =
    V.provenance(d.provenance, SchemaVersions.MatchDecision) ++
      V.nonBlank("sourceId", d.sourceId) ++
      V.nonBlank("targetId", d.targetId) ++
      d.features.toList.flatMap((k, v) => V.finite(s"features.$k", v)) ++
      V.confidence("confidence", d.confidence) ++
      (if d.reasonCodes.isEmpty then
         List(ValidationError("reasonCodes", "required", "at least one reason code is required"))
       else d.reasonCodes.zipWithIndex.flatMap((c, i) => V.nonBlank(s"reasonCodes[$i]", c))) ++
      V.nonBlank("policyVersion", d.policyVersion) ++
      V.nonBlankOpt("modelVersion", d.modelVersion) ++
      V.id("runId", IdKinds.Run, d.runId) ++
      provOf(d.provenance).toList.flatMap(p =>
        sameAs("runId", d.runId, p.runId, "provenance.runId")
      ) ++
      V.instant("decidedAt", d.decidedAt)

  /** The deterministic decision time of a run: the manifest's `createdAt`. */
  def decidedAtFor(manifest: RunManifest): String = manifest.createdAt

  /** [[validate]] plus the run rules: `runId` and `provenance.runId` equal the manifest's run ID,
    * and `decidedAt` equals the manifest's `createdAt` (never the wall clock).
    */
  def validateAgainst(d: MatchDecision, manifest: RunManifest): List[ValidationError] =
    validate(d) ++
      sameAs("runId", d.runId, manifest.runId, "manifest.runId") ++
      provOf(d.provenance).toList.flatMap(p =>
        sameAs("provenance.runId", p.runId, manifest.runId, "manifest.runId")
      ) ++
      (if d.decidedAt == manifest.createdAt then Nil
       else
         List(
           ValidationError(
             "decidedAt",
             "decided.at",
             s"must equal the producing run's manifest createdAt '${V.abbreviate(manifest.createdAt)}' but was '${V.abbreviate(d.decidedAt)}'"
           )
         ))

  /** Build a decision for the run described by `manifest`: `runId`, `provenance.runId` and
    * `decidedAt` come from the manifest. The result is validated with [[validateAgainst]].
    */
  def forRun(
      manifest: RunManifest,
      sourceId: String,
      targetId: String,
      features: SortedMap[String, Double],
      rulesFired: Vector[String],
      decision: MatchOutcome,
      confidence: Double,
      reasonCodes: Vector[String],
      policyVersion: String,
      modelVersion: Option[String],
      provenance: Provenance
  ): Validated[MatchDecision] =
    val d = MatchDecision(
      sourceId,
      targetId,
      features,
      rulesFired,
      decision,
      confidence,
      reasonCodes,
      policyVersion,
      modelVersion,
      manifest.runId,
      decidedAtFor(manifest),
      if provenance == null then null else provenance.copy(runId = manifest.runId)
    )
    V.toValidated(d, validateAgainst(d, manifest))

// =================================================================================================
// Graph outputs
// =================================================================================================

/** An undirected collaboration relationship between two researchers in one graph window.
  * `researcherA` sorts strictly before `researcherB` in [[PairOrder]].
  */
final case class CoauthorEdge(
    edgeId: String,
    researcherA: String,
    researcherB: String,
    jointPublicationCount: Long,
    firstCollaborationYear: Int,
    lastCollaborationYear: Int,
    representativeWorkIds: Vector[String],
    windowStartYear: Int,
    windowEndYear: Int,
    policyVersion: String,
    minMatchConfidence: Option[Double] = None,
    provenance: Provenance
)

object CoauthorEdge:
  given rw: ReadWriter[CoauthorEdge] = macroRW
  given contract: RecordContract[CoauthorEdge] =
    RecordContract(SchemaVersions.CoauthorEdge, validate)

  def validate(e: CoauthorEdge): List[ValidationError] =
    V.provenance(e.provenance, SchemaVersions.CoauthorEdge) ++
      V.id("researcherA", IdKinds.Researcher, e.researcherA) ++
      V.id("researcherB", IdKinds.Researcher, e.researcherB) ++
      CanonicalPair.orderErrors("researcherA", e.researcherA, e.researcherB) ++
      V.id("edgeId", IdKinds.CoauthorEdge, e.edgeId) ++
      (if CoauthorEdgeId.of(
           e.researcherA,
           e.researcherB,
           e.windowStartYear,
           e.windowEndYear,
           e.policyVersion
         ) == Right(e.edgeId)
       then Nil
       else
         List(
           ValidationError(
             "edgeId",
             "inconsistent",
             "must equal CoauthorEdgeId.of(researcherA, researcherB, window, policyVersion)"
           )
         )) ++
      V.window("window", e.windowStartYear, e.windowEndYear) ++
      V.window("collaborationYears", e.firstCollaborationYear, e.lastCollaborationYear) ++
      (if e.firstCollaborationYear < e.windowStartYear || e.lastCollaborationYear > e.windowEndYear
       then
         List(
           ValidationError(
             "collaborationYears",
             "window.outside",
             "collaboration years must lie inside the graph window"
           )
         )
       else Nil) ++
      (if e.jointPublicationCount < 1 then
         List(ValidationError("jointPublicationCount", "number.range", "must be >= 1"))
       else if e.representativeWorkIds.size > e.jointPublicationCount then
         List(
           ValidationError(
             "representativeWorkIds",
             "inconsistent",
             "cannot exceed jointPublicationCount"
           )
         )
       else Nil) ++
      e.representativeWorkIds.zipWithIndex.flatMap((w, i) =>
        V.id(s"representativeWorkIds[$i]", IdKinds.Work, w)
      ) ++
      V.nonBlank("policyVersion", e.policyVersion) ++
      e.minMatchConfidence.toList.flatMap(V.confidence("minMatchConfidence", _))

/** Collaboration measures of one researcher in one graph window. Every component stays visible. */
final case class ResearcherMetrics(
    researcherId: String,
    publicationCount: Long,
    distinctCoauthorCount: Long,
    totalCoauthorOccurrences: Long,
    averageCoauthorsPerPaper: Double,
    maximumCoauthorsOnOnePaper: Long,
    maxTeamWorkIds: Vector[String] = Vector.empty,
    weightedDegree: Double,
    componentId: String,
    communityId: Option[String] = None,
    distinctCommunitiesConnected: Option[Long] = None,
    bridgeScore: Option[Double] = None,
    bridgeMethod: Option[String] = None,
    coreness: Option[Int] = None,
    windowStartYear: Int,
    windowEndYear: Int,
    policyVersion: String,
    provenance: Provenance
)

object ResearcherMetrics:
  given rw: ReadWriter[ResearcherMetrics] = macroRW
  given contract: RecordContract[ResearcherMetrics] =
    RecordContract(SchemaVersions.ResearcherMetrics, validate)

  def validate(m: ResearcherMetrics): List[ValidationError] =
    V.provenance(m.provenance, SchemaVersions.ResearcherMetrics) ++
      V.id("researcherId", IdKinds.Researcher, m.researcherId) ++
      V.nonNegative("publicationCount", m.publicationCount) ++
      V.nonNegative("distinctCoauthorCount", m.distinctCoauthorCount) ++
      V.nonNegative("totalCoauthorOccurrences", m.totalCoauthorOccurrences) ++
      (if m.distinctCoauthorCount > m.totalCoauthorOccurrences then
         List(
           ValidationError(
             "distinctCoauthorCount",
             "inconsistent",
             "cannot exceed totalCoauthorOccurrences"
           )
         )
       else Nil) ++
      V.nonNegativeD("averageCoauthorsPerPaper", m.averageCoauthorsPerPaper) ++
      V.nonNegative("maximumCoauthorsOnOnePaper", m.maximumCoauthorsOnOnePaper) ++
      m.maxTeamWorkIds.zipWithIndex.flatMap((w, i) =>
        V.id(s"maxTeamWorkIds[$i]", IdKinds.Work, w)
      ) ++
      V.nonNegativeD("weightedDegree", m.weightedDegree) ++
      V.nonBlank("componentId", m.componentId) ++
      m.bridgeScore.toList.flatMap(V.nonNegativeD("bridgeScore", _)) ++
      m.coreness.toList.flatMap(c => V.nonNegative("coreness", c.toLong)) ++
      m.distinctCommunitiesConnected.toList.flatMap(
        V.nonNegative("distinctCommunitiesConnected", _)
      ) ++
      V.window("window", m.windowStartYear, m.windowEndYear) ++
      V.nonBlank("policyVersion", m.policyVersion)

// =================================================================================================
// Enrichment entities
// =================================================================================================

final case class Venue(
    venueId: String,
    name: String,
    normalizedName: String,
    acronym: Option[String] = None,
    venueType: Option[String] = None,
    provenance: Provenance
)

object Venue:
  given rw: ReadWriter[Venue] = macroRW
  given contract: RecordContract[Venue] = RecordContract(SchemaVersions.Venue, validate)

  def validate(v: Venue): List[ValidationError] =
    V.provenance(v.provenance, SchemaVersions.Venue) ++
      V.id("venueId", IdKinds.Venue, v.venueId) ++
      V.nonBlank("name", v.name) ++
      V.nonBlank("normalizedName", v.normalizedName)

final case class Institution(
    institutionId: String,
    name: String,
    normalizedName: String,
    countryCode: Option[String] = None,
    externalIds: SortedMap[String, String],
    provenance: Provenance
)

object Institution:
  given rw: ReadWriter[Institution] = macroRW
  given contract: RecordContract[Institution] = RecordContract(SchemaVersions.Institution, validate)

  def validate(i: Institution): List[ValidationError] =
    V.provenance(i.provenance, SchemaVersions.Institution) ++
      V.id("institutionId", IdKinds.Institution, i.institutionId) ++
      V.nonBlank("name", i.name) ++
      V.nonBlank("normalizedName", i.normalizedName)

final case class Topic(
    topicId: String,
    name: String,
    normalizedName: String,
    parentTopicId: Option[String] = None,
    provenance: Provenance
)

object Topic:
  given rw: ReadWriter[Topic] = macroRW
  given contract: RecordContract[Topic] = RecordContract(SchemaVersions.Topic, validate)

  def validate(t: Topic): List[ValidationError] =
    V.provenance(t.provenance, SchemaVersions.Topic) ++
      V.id("topicId", IdKinds.Topic, t.topicId) ++
      V.nonBlank("name", t.name) ++
      V.nonBlank("normalizedName", t.normalizedName) ++
      V.idOpt("parentTopicId", IdKinds.Topic, t.parentTopicId)

// =================================================================================================
// Graph elements (loaded into graph stores)
// =================================================================================================

final case class GraphNode(
    nodeId: String,
    nodeType: NodeClass,
    label: String,
    properties: SortedMap[String, String],
    provenance: Provenance
)

object GraphNode:
  given rw: ReadWriter[GraphNode] = macroRW
  given contract: RecordContract[GraphNode] = RecordContract(SchemaVersions.GraphNode, validate)

  def validate(n: GraphNode): List[ValidationError] =
    V.provenance(n.provenance, SchemaVersions.GraphNode) ++
      (if n.nodeType != null && !IdKinds.forNode(n.nodeType).exists(_.isValid(n.nodeId)) then
         List(
           ValidationError(
             "nodeId",
             "id.malformed",
             s"not a valid ID for node class ${n.nodeType.wire}: '${V.abbreviate(n.nodeId)}'"
           )
         )
       else Nil) ++
      V.nonBlank("label", n.label)

/** A graph edge. For an undirected class (`coauthored_with`) the endpoints are in canonical order.
  */
final case class GraphEdge(
    edgeId: String,
    fromId: String,
    edgeType: EdgeClass,
    toId: String,
    properties: SortedMap[String, String],
    windowStartYear: Option[Int] = None,
    windowEndYear: Option[Int] = None,
    provenance: Provenance
)

object GraphEdge:
  given rw: ReadWriter[GraphEdge] = macroRW
  given contract: RecordContract[GraphEdge] = RecordContract(SchemaVersions.GraphEdge, validate)

  def validate(e: GraphEdge): List[ValidationError] =
    V.provenance(e.provenance, SchemaVersions.GraphEdge) ++
      V.id("edgeId", IdKinds.GraphEdge, e.edgeId) ++
      V.nonBlank("fromId", e.fromId) ++
      V.nonBlank("toId", e.toId) ++
      (if e.edgeType != null && e.edgeType.undirected then
         CanonicalPair.orderErrors("fromId", e.fromId, e.toId)
       else if e.fromId == e.toId then
         List(ValidationError("toId", "pair.self", "an edge cannot connect an ID to itself"))
       else Nil) ++
      ((e.windowStartYear, e.windowEndYear) match
        case (Some(s), Some(t)) => V.window("window", s, t)
        case (None, None) => Nil
        case _ =>
          List(
            ValidationError(
              "window",
              "window.partial",
              "windowStartYear and windowEndYear must both be set or both be absent"
            )
          ))

  /** Build an edge with its canonical endpoint order and its stable ID. */
  def create(
      edgeType: EdgeClass,
      fromId: String,
      toId: String,
      properties: SortedMap[String, String],
      window: Option[GraphWindow],
      policyVersion: String,
      evidenceRefs: Seq[String],
      provenance: Provenance
  ): Validated[GraphEdge] =
    GraphEdgeId.of(edgeType, fromId, toId, policyVersion, evidenceRefs).flatMap { id =>
      val (f, t) =
        if edgeType.undirected && PairOrder.lt(toId, fromId) then (toId, fromId) else (fromId, toId)
      val edge = GraphEdge(
        id,
        f,
        edgeType,
        t,
        properties,
        window.map(_.startYear),
        window.map(_.endYear),
        provenance
      )
      V.toValidated(edge, validate(edge))
    }

// =================================================================================================
// Batch plumbing: rejects and run manifests
// =================================================================================================

/** A record a pipeline stage could not accept. Written to the versioned reject output. */
final case class RejectRecord(
    stage: String,
    reasonCode: String,
    reasonDetail: String,
    rawSnippet: Option[String] = None,
    provenance: Provenance
)

object RejectRecord:
  val MaxSnippetChars = 2000
  private val ReasonCode = "[a-z][a-z0-9_]{0,63}"
  given rw: ReadWriter[RejectRecord] = macroRW
  given contract: RecordContract[RejectRecord] = RecordContract(SchemaVersions.Reject, validate)

  def validate(r: RejectRecord): List[ValidationError] =
    V.provenance(r.provenance, SchemaVersions.Reject) ++
      V.nonBlank("stage", r.stage) ++
      (if r.reasonCode != null && r.reasonCode.matches(ReasonCode) then Nil
       else List(ValidationError("reasonCode", "reject.reason", s"must match $ReasonCode"))) ++
      V.nonBlank("reasonDetail", r.reasonDetail) ++
      (if r.rawSnippet.exists(_.length > MaxSnippetChars) then
         List(
           ValidationError(
             "rawSnippet",
             "reject.snippet",
             s"longer than $MaxSnippetChars characters"
           )
         )
       else Nil)

/** The immutable description of one pipeline run. `runId` is derived from the content, see
  * [[RunId]]. `createdAt` is informational and is not part of the ID.
  */
final case class RunManifest(
    runId: String,
    stage: String,
    codeVersion: String,
    configHash: String,
    nonce: String,
    inputs: Vector[InputSnapshot],
    createdAt: String,
    schemaVersion: Int
)

object RunManifest:
  given rw: ReadWriter[RunManifest] = macroRW
  given contract: RecordContract[RunManifest] = RecordContract(SchemaVersions.RunManifest, validate)

  def create(
      stage: String,
      codeVersion: String,
      configHash: String,
      nonce: String,
      inputs: Vector[InputSnapshot],
      createdAt: String
  ): Validated[RunManifest] =
    RunId.of(codeVersion, configHash, nonce, inputs).flatMap { id =>
      val m = RunManifest(
        id,
        stage,
        codeVersion,
        configHash,
        nonce,
        inputs,
        createdAt,
        SchemaVersions.RunManifest.current
      )
      V.toValidated(m, validate(m))
    }

  def validate(m: RunManifest): List[ValidationError] =
    V.schemaVersion("schemaVersion", SchemaVersions.RunManifest, m.schemaVersion) ++
      V.id("runId", IdKinds.Run, m.runId) ++
      V.nonBlank("stage", m.stage) ++
      V.nonBlank("codeVersion", m.codeVersion) ++
      V.nonBlank("configHash", m.configHash) ++
      V.nonBlank("nonce", m.nonce) ++
      V.instant("createdAt", m.createdAt) ++
      (if m.inputs.isEmpty then
         List(ValidationError("inputs", "required", "a run needs at least one input snapshot"))
       else Nil) ++
      m.inputs.zipWithIndex.flatMap { (in, i) =>
        V.nonBlank(s"inputs[$i].dataset", in.dataset) ++
          V.nonBlank(s"inputs[$i].snapshot", in.snapshot) ++
          (if in.checksumSha256 != null && in.checksumSha256.matches("[0-9a-f]{64}") then Nil
           else
             List(
               ValidationError(
                 s"inputs[$i].checksumSha256",
                 "checksum.malformed",
                 "must be 64 lowercase hex characters"
               )
             ))
      } ++
      (if m.inputs.map(i => (i.dataset, i.snapshot)).distinct.size != m.inputs.size then
         List(ValidationError("inputs", "duplicate", "each (dataset, snapshot) may appear once"))
       else Nil) ++
      (if m.runId != null && RunId.of(m.codeVersion, m.configHash, m.nonce, m.inputs) != Right(
           m.runId
         )
       then
         List(
           ValidationError(
             "runId",
             "inconsistent",
             "must equal RunId.of(codeVersion, configHash, nonce, inputs)"
           )
         )
       else Nil)

// =================================================================================================
// Runtime records (query, evidence, answer)
// =================================================================================================

final case class EvidenceItem(
    evidenceId: String,
    evidenceType: EvidenceType,
    workId: Option[String] = None,
    sourceUri: String,
    chunkId: Option[String] = None,
    graphPath: Option[Vector[String]] = None,
    score: Double,
    text: Option[String] = None,
    provenance: Provenance
)

object EvidenceItem:
  given rw: ReadWriter[EvidenceItem] = macroRW
  given contract: RecordContract[EvidenceItem] =
    RecordContract(SchemaVersions.EvidenceItem, validate)

  def validate(e: EvidenceItem): List[ValidationError] =
    V.provenance(e.provenance, SchemaVersions.EvidenceItem) ++
      V.id("evidenceId", IdKinds.Evidence, e.evidenceId) ++
      V.idOpt("workId", IdKinds.Work, e.workId) ++
      V.nonBlank("sourceUri", e.sourceUri) ++
      e.chunkId.toList.flatMap(c =>
        if IdKinds.Chunk.isValid(c) || IdKinds.Profile.isValid(c) then Nil
        else
          List(
            ValidationError(
              "chunkId",
              "id.malformed",
              s"not a chunk or profile ID: '${V.abbreviate(c)}'"
            )
          )
      ) ++
      V.finite("score", e.score) ++
      (if e.evidenceType != null && e.evidenceId != null &&
         EvidenceId.of(e.evidenceType, e.workId, e.sourceUri, e.chunkId, e.graphPath) != Right(
           e.evidenceId
         )
       then
         List(
           ValidationError(
             "evidenceId",
             "inconsistent",
             "must equal EvidenceId.of(type, workId, sourceUri, chunkId, graphPath)"
           )
         )
       else Nil)

/** The evidence retrieved for one query. `bundleId` is `BundleId.of(queryId, evidenceIds)`. */
final case class EvidenceBundle(
    bundleId: String,
    queryId: String,
    items: Vector[EvidenceItem],
    dataRunIds: Vector[String],
    graphWindow: Option[GraphWindow] = None,
    policyVersion: String,
    createdAt: String,
    schemaVersion: Int
)

object EvidenceBundle:
  given rw: ReadWriter[EvidenceBundle] = macroRW
  given contract: RecordContract[EvidenceBundle] =
    RecordContract(SchemaVersions.EvidenceBundle, validate)

  def validate(b: EvidenceBundle): List[ValidationError] =
    V.schemaVersion("schemaVersion", SchemaVersions.EvidenceBundle, b.schemaVersion) ++
      V.nonBlank("queryId", b.queryId) ++
      V.nonBlank("policyVersion", b.policyVersion) ++
      V.instant("createdAt", b.createdAt) ++
      b.dataRunIds.zipWithIndex.flatMap((r, i) => V.id(s"dataRunIds[$i]", IdKinds.Run, r)) ++
      b.graphWindow.toList.flatMap(GraphWindow.validate("graphWindow", _)) ++
      b.items.zipWithIndex.flatMap((it, i) => under(s"items[$i]", EvidenceItem.validate(it))) ++
      (if b.items.map(_.evidenceId).distinct.size != b.items.size then
         List(ValidationError("items", "duplicate", "evidence IDs must be unique within a bundle"))
       else Nil) ++
      V.id("bundleId", IdKinds.Bundle, b.bundleId) ++
      (if BundleId.of(b.queryId, b.items.map(_.evidenceId)) != Right(b.bundleId) then
         List(
           ValidationError(
             "bundleId",
             "inconsistent",
             "must equal BundleId.of(queryId, evidenceIds)"
           )
         )
       else Nil)

  def create(
      queryId: String,
      items: Vector[EvidenceItem],
      dataRunIds: Vector[String],
      graphWindow: Option[GraphWindow],
      policyVersion: String,
      createdAt: String
  ): Validated[EvidenceBundle] =
    BundleId.of(queryId, items.map(_.evidenceId)).flatMap { id =>
      val b = EvidenceBundle(
        id,
        queryId,
        items,
        dataRunIds,
        graphWindow,
        policyVersion,
        createdAt,
        SchemaVersions.EvidenceBundle.current
      )
      V.toValidated(b, validate(b))
    }

final case class QueryPlan(
    planId: String,
    queryText: String,
    operation: QueryOperation,
    metric: Option[CollaborationMetric] = None,
    researcherIds: Vector[String] = Vector.empty,
    researcherNames: Vector[String] = Vector.empty,
    graphWindow: Option[GraphWindow] = None,
    topic: Option[String] = None,
    topK: Int,
    policyVersion: String,
    schemaVersion: Int
)

object QueryPlan:
  given rw: ReadWriter[QueryPlan] = macroRW
  given contract: RecordContract[QueryPlan] = RecordContract(SchemaVersions.QueryPlan, validate)

  def validate(q: QueryPlan): List[ValidationError] =
    V.schemaVersion("schemaVersion", SchemaVersions.QueryPlan, q.schemaVersion) ++
      V.nonBlank("planId", q.planId) ++
      V.nonBlank("queryText", q.queryText) ++
      q.researcherIds.zipWithIndex.flatMap((r, i) =>
        V.id(s"researcherIds[$i]", IdKinds.Researcher, r)
      ) ++
      q.graphWindow.toList.flatMap(GraphWindow.validate("graphWindow", _)) ++
      (if q.topK < 1 then List(ValidationError("topK", "number.range", "must be >= 1")) else Nil) ++
      V.nonBlank("policyVersion", q.policyVersion)

/** One claim of an answer. A claim that is supported (fully or partly) must cite evidence. */
final case class AnswerClaim(
    claimId: String,
    text: String,
    evidenceIds: Vector[String],
    verificationStatus: VerificationStatus,
    uncertainty: Option[String] = None
)

object AnswerClaim:
  given rw: ReadWriter[AnswerClaim] = macroRW

  def validate(c: AnswerClaim): List[ValidationError] =
    V.nonBlank("claimId", c.claimId) ++
      V.nonBlank("text", c.text) ++
      c.evidenceIds.zipWithIndex.flatMap((e, i) => V.id(s"evidenceIds[$i]", IdKinds.Evidence, e)) ++
      (c.verificationStatus match
        case VerificationStatus.Supported | VerificationStatus.PartiallySupported
            if c.evidenceIds.isEmpty =>
          List(
            ValidationError("evidenceIds", "claim.uncited", "a supported claim must cite evidence")
          )
        case _ => Nil)

final case class AnswerResponse(
    answerId: String,
    queryId: String,
    answerText: String,
    claims: Vector[AnswerClaim],
    evidenceBundleId: String,
    uncertainty: Option[String] = None,
    modelId: String,
    promptVersion: String,
    generatedAt: String,
    schemaVersion: Int
)

object AnswerResponse:
  given rw: ReadWriter[AnswerResponse] = macroRW
  given contract: RecordContract[AnswerResponse] =
    RecordContract(SchemaVersions.AnswerResponse, validate)

  def validate(a: AnswerResponse): List[ValidationError] =
    V.schemaVersion("schemaVersion", SchemaVersions.AnswerResponse, a.schemaVersion) ++
      V.nonBlank("answerId", a.answerId) ++
      V.nonBlank("queryId", a.queryId) ++
      V.nonBlank("answerText", a.answerText) ++
      V.id("evidenceBundleId", IdKinds.Bundle, a.evidenceBundleId) ++
      V.nonBlank("modelId", a.modelId) ++
      V.nonBlank("promptVersion", a.promptVersion) ++
      V.instant("generatedAt", a.generatedAt) ++
      a.claims.zipWithIndex.flatMap((c, i) => under(s"claims[$i]", AnswerClaim.validate(c))) ++
      (if a.claims.map(_.claimId).distinct.size != a.claims.size then
         List(ValidationError("claims", "duplicate", "claim IDs must be unique"))
       else Nil)

  /** Every cited evidence ID must exist in the bundle the answer names. */
  def validateAgainst(a: AnswerResponse, bundle: EvidenceBundle): List[ValidationError] =
    (if a.evidenceBundleId != bundle.bundleId then
       List(
         ValidationError("evidenceBundleId", "inconsistent", "does not match the supplied bundle")
       )
     else Nil) ++
      {
        val known = bundle.items.map(_.evidenceId).toSet
        a.claims.zipWithIndex.flatMap { (c, i) =>
          c.evidenceIds
            .filterNot(known.contains)
            .map(e =>
              ValidationError(
                s"claims[$i].evidenceIds",
                "evidence.unknown",
                s"cites '${V.abbreviate(e)}' which is not in the bundle"
              )
            )
        }
      }
