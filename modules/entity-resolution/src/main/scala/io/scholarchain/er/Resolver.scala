package io.scholarchain.er

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*

/** The persisted Hadoop datasets that entity resolution reads, in memory. */
final case class ErInputs(
    candidates: Vector[MatchCandidate],
    mentions: Vector[AuthorMention],
    teams: Vector[PublicationTeam],
    works: Vector[WorkRecord]
)

/** Lookup structures over the inputs. */
final class Evidence(inputs: ErInputs):
  val mentions: Map[String, AuthorMention] = inputs.mentions.map(m => m.mentionId -> m).toMap
  val teams: Map[String, PublicationTeam] = inputs.teams.map(t => t.workId -> t).toMap
  val works: Map[String, WorkRecord] = inputs.works.map(w => w.workId -> w).toMap

  /** Coauthor key of a name: family name plus first initial, so "L. Le" and "Linh Le" agree. */
  def nameKey(name: String): String =
    val t = Text.tokens(name)
    if t.isEmpty then ""
    else if t.size == 1 then t.head
    else s"${t.last}|${t.head.take(1)}"

  /** Keys of the other authors on the work of `m`. Names only: no ORCID is used. */
  def coauthorKeys(m: AuthorMention): Set[String] =
    teams.get(m.workId).fold(Set.empty[String]) { t =>
      t.authors.filter(_.mentionId != m.mentionId).map(a => nameKey(a.normalizedName)).toSet
    }

  def authorKeys(workId: String): Set[String] =
    teams.get(workId).fold(Set.empty[String])(_.authors.map(a => nameKey(a.normalizedName)).toSet)

object PairKey:
  /** Unordered pair of IDs in the canonical (UTF-8 byte) order. */
  def of(a: String, b: String): (String, String) = if PairOrder.lt(a, b) then (a, b) else (b, a)

/** One decision before it becomes a `MatchDecision`: the verdict plus how it was reached. */
final case class Decided(
    candidate: MatchCandidate,
    features: SortedMap[String, Double],
    outcome: MatchOutcome,
    confidence: Double,
    reasons: Vector[String],
    rules: Vector[String],
    modelVersion: Option[String]
)

/** How big blocks were bounded: one entry per blocking key. */
final case class BlockReport(
    blockingKey: String,
    blockingKeyType: String,
    blockSize: Int,
    pairs: Int,
    capped: Int
)

final case class Resolved(
    decisions: Vector[Decided],
    blocks: Vector[BlockReport],
    duplicateCandidates: Int,
    adjudicated: Int,
    adjudicationSkipped: Int
)

object Features:

  /** Features of a mention pair. With `useOrcid = false` no ORCID information enters, which is the
    * held-out setting used to evaluate the name-based evidence against ORCID-derived labels.
    */
  def mentionPair(
      cand: MatchCandidate,
      a: AuthorMention,
      b: AuthorMention,
      ev: Evidence,
      linkedWorks: Set[(String, String)],
      policy: ErPolicy,
      useOrcid: Boolean
  ): SortedMap[String, Double] =
    val f = scala.collection.mutable.Map.empty[String, Double]
    def b01(x: Boolean): Double = if x then 1.0 else 0.0
    val ta = ev.teams.get(a.workId)
    val tb = ev.teams.get(b.workId)
    f("name_exact") = b01(Text.tokens(a.normalizedName) == Text.tokens(b.normalizedName))
    f("name_similarity") = Text.nameSimilarity(a.normalizedName, b.normalizedName)
    f("initials_compatible") = b01(Text.initialsCompatible(a.normalizedName, b.normalizedName))
    f("same_work") = b01(a.workId == b.workId)
    val ca = ev.coauthorKeys(a)
    val cb = ev.coauthorKeys(b)
    f("coauthor_jaccard") = Text.jaccard(ca, cb)
    f("shared_coauthors") = ca.intersect(cb).size.toDouble
    for x <- ta; y <- tb do
      for ya <- x.year; yb <- y.year do f("year_distance") = math.abs(ya - yb).toDouble
      for va <- x.venueId; vb <- y.venueId do f("venue_overlap") = b01(va == vb)
    for ia <- a.institutionId; ib <- b.institutionId do f("institution_equal") = b01(ia == ib)
    val linked = linkedWorks.contains(PairKey.of(a.workId, b.workId)) &&
      a.position == b.position && ta.map(_.teamSize) == tb.map(_.teamSize)
    f("linked_work_position") = b01(linked)
    f("source_reliability") = math.min(
      policy.reliability(a.provenance.sourceDataset),
      policy.reliability(b.provenance.sourceDataset)
    )
    f("block_size") = cand.candidateBlockSize.toDouble
    f("dblp_suffix_conflict") = cand.features.getOrElse("dblp_suffix_conflict", 0.0)
    if useOrcid then
      for oa <- a.orcid; ob <- b.orcid do
        f("orcid_both_present") = 1.0
        f("orcid_equal") = b01(oa == ob)
        f("orcid_conflict") = b01(oa != ob)
    SortedMap.from(f)

  /** Features of a work pair that shares a DOI. */
  def workPair(
      cand: MatchCandidate,
      a: Option[WorkRecord],
      b: Option[WorkRecord],
      ev: Evidence
  ): SortedMap[String, Double] =
    val f = scala.collection.mutable.Map.empty[String, Double]
    val evidenceDoi = cand.exactIdentifierEvidence.get("doi")
    val verified = (for wa <- a; wb <- b; da <- wa.doi; db <- wb.doi; e <- evidenceDoi
    yield da == db && da == e).getOrElse(false)
    f("doi_equal") = if verified then 1.0 else 0.0
    for wa <- a; wb <- b do
      f("title_similarity") = Text.jaroWinkler(wa.normalizedTitle, wb.normalizedTitle)
      for ya <- wa.year; yb <- wb.year do f("year_distance") = math.abs(ya - yb).toDouble
      f("author_overlap") = Text.jaccard(ev.authorKeys(wa.workId), ev.authorKeys(wb.workId))
    SortedMap.from(f)

  /** Features of a mention against the external researcher named by an ORCID. */
  def mentionToOrcid(
      cand: MatchCandidate,
      m: Option[AuthorMention]
  ): SortedMap[String, Double] =
    val f = scala.collection.mutable.Map.empty[String, Double]
    val evidence = cand.exactIdentifierEvidence.get("orcid")
    f("orcid_checksum_valid") = if evidence.exists(Orcid.hasValidChecksum) then 1.0 else 0.0
    f("mention_orcid_present") = if m.exists(_.orcid.isDefined) then 1.0 else 0.0
    f("orcid_equal") = if m.flatMap(_.orcid).exists(o => evidence.contains(o)) then 1.0 else 0.0
    f("orcid_registry_present") = cand.exactIdentifierEvidence.get("orcid_registry") match
      case Some("true") => 1.0
      case _ => 0.0
    SortedMap.from(f)

object Resolver:

  private val OrcidPrefix = "researcher:orcid:"

  /** Decide every candidate. Pure and deterministic: no clock, no I/O, no network.
    *
    * Order: work pairs (their accepted links feed the mention features), mention against ORCID
    * pairs (only with `useOrcid`), then mention pairs. Mention pairs that need the score are
    * bounded per mention by `er.max-candidates-per-record` (reported in `blocks`), and the
    * unresolved band is sent to the adjudicator up to `policy.maxAdjudications` pairs.
    */
  def decideAll(
      inputs: ErInputs,
      policy: ErPolicy,
      adjudicator: Adjudicator,
      useOrcid: Boolean
  ): Resolved =
    val ev = Evidence(inputs)
    // One decision per (kind, pair): keep the smallest candidateId when a pair has several.
    val byPair = inputs.candidates
      .groupBy(c => (c.kind.wire, c.leftId, c.rightId))
      .toVector
      .sortBy(_._1)(using
        Ordering.Tuple3(PairOrder.ordering, PairOrder.ordering, PairOrder.ordering)
      )
    val deduped = byPair.map((_, cs) => cs.minBy(_.candidateId)(using PairOrder.ordering))
    val duplicates = inputs.candidates.size - deduped.size

    val workDecided = deduped
      .filter(_.kind == MatchCandidateKind.WorkToWork)
      .map { c =>
        val f = Features.workPair(c, ev.works.get(c.leftId), ev.works.get(c.rightId), ev)
        val v = Policy.decideWorkPair(f, policy)
        Decided(c, f, v.outcome, v.confidence, v.reasons, v.rules, None)
      }
    val linked: Set[(String, String)] =
      workDecided
        .filter(_.outcome == MatchOutcome.Accepted)
        .map(d => PairKey.of(d.candidate.leftId, d.candidate.rightId))
        .toSet

    val orcidDecided =
      if !useOrcid then Vector.empty
      else
        deduped
          .filter(_.kind == MatchCandidateKind.MentionToExternalResearcher)
          .map { c =>
            val f = Features.mentionToOrcid(c, ev.mentions.get(c.leftId))
            val v = Policy.decideMentionToOrcid(f, policy)
            Decided(c, f, v.outcome, v.confidence, v.reasons, v.rules, None)
          }

    // Mention pairs: features and verdict first, then bounding and adjudication.
    val pairs = deduped.filter(_.kind == MatchCandidateKind.MentionToMention).flatMap { c =>
      for a <- ev.mentions.get(c.leftId); b <- ev.mentions.get(c.rightId) yield
        val f = Features.mentionPair(c, a, b, ev, linked, policy, useOrcid)
        (c, f, Policy.decideMentionPair(f, policy))
    }
    val scored = pairs.filter(!_._3.isHard)
    val kept = keptByCap(scored.map((c, _, v) => (c, v.confidence)), policy.maxCandidatesPerRecord)

    var budget = policy.maxAdjudications
    var adjudicated = 0
    var skipped = 0
    val mentionDecided = pairs.map { (c, f, v) =>
      if v.isHard then Decided(c, f, v.outcome, v.confidence, v.reasons, v.rules, None)
      else if !kept.contains(c.candidateId) then
        Decided(
          c,
          f,
          MatchOutcome.Unresolved,
          v.confidence,
          "candidate_cap_exceeded" +: v.reasons,
          v.rules :+ "bound:max-candidates-per-record",
          None
        )
      else if v.outcome != MatchOutcome.Unresolved then
        Decided(c, f, v.outcome, v.confidence, v.reasons, v.rules, None)
      else if budget <= 0 then
        skipped += 1
        Decided(
          c,
          f,
          MatchOutcome.Unresolved,
          v.confidence,
          v.reasons :+ AdjudicationSchema.ReasonUnavailable,
          v.rules :+ "bound:max-adjudications",
          None
        )
      else
        budget -= 1
        adjudicated += 1
        adjudicate(c, f, v, policy, adjudicator)
    }

    val all = (workDecided ++ orcidDecided ++ mentionDecided)
      .sortBy(d => (d.candidate.kind.wire, d.candidate.leftId, d.candidate.rightId))(using
        Ordering.Tuple3(PairOrder.ordering, PairOrder.ordering, PairOrder.ordering)
      )
    Resolved(all, blockReport(scored, kept), duplicates, adjudicated, skipped)

  /** Candidate IDs kept after bounding each mention to its best `cap` pairs by score (ties by
    * candidate ID). A pair is kept when either side keeps it.
    */
  private def keptByCap(scored: Vector[(MatchCandidate, Double)], cap: Int): Set[String] =
    val ord =
      Ordering.by[(MatchCandidate, Double), (Double, String)](x => (-x._2, x._1.candidateId))(using
        Ordering.Tuple2(Ordering.Double.TotalOrdering, PairOrder.ordering)
      )
    val perMention = scored
      .flatMap(s => Vector(s._1.leftId -> s, s._1.rightId -> s))
      .groupBy(_._1)
    perMention.values.flatMap { xs =>
      xs.map(_._2).sorted(using ord).take(cap).map(_._1.candidateId)
    }.toSet

  private def blockReport(
      scored: Vector[(MatchCandidate, SortedMap[String, Double], Verdict)],
      kept: Set[String]
  ): Vector[BlockReport] =
    scored
      .groupBy(s => (s._1.blockingKey, s._1.blockingKeyType))
      .toVector
      .map { case ((key, tpe), xs) =>
        BlockReport(
          key,
          tpe,
          xs.map(_._1.candidateBlockSize).max,
          xs.size,
          xs.count(x => !kept.contains(x._1.candidateId))
        )
      }
      .sortBy(b => (-b.blockSize, b.blockingKey))

  /** Send one borderline pair through the port and fold the response into the decision. Anything
    * invalid, or an abstention, leaves the pair unresolved. An LLM never decides a conflict (it is
    * only asked about the unresolved band) and an accept or reject needs a confidence at or above
    * the accept threshold.
    */
  private def adjudicate(
      c: MatchCandidate,
      f: SortedMap[String, Double],
      v: Verdict,
      policy: ErPolicy,
      adjudicator: Adjudicator
  ): Decided =
    val req =
      AdjudicationRequest.create(policy.version, c.kind.wire, c.leftId, c.rightId, f, v.reasons)
    val resp = adjudicator.adjudicate(req)
    val problems = AdjudicationResponse.validate(req, resp)
    val rules = v.rules :+ s"adjudication:${AdjudicationSchema.PromptSchemaVersion}"
    val model = Some(adjudicator.modelVersion)
    def unresolved(extra: Vector[String]) =
      Decided(c, f, MatchOutcome.Unresolved, v.confidence, v.reasons ++ extra, rules, model)
    if problems.nonEmpty then unresolved(Vector(AdjudicationSchema.ReasonInvalid))
    else
      resp.outcome match
        case AdjudicationSchema.Accept if resp.confidence >= policy.acceptThreshold =>
          Decided(
            c,
            f,
            MatchOutcome.Accepted,
            resp.confidence,
            v.reasons ++ resp.reasonCodes :+ "llm_accepted",
            rules,
            model
          )
        case AdjudicationSchema.Reject if resp.confidence >= policy.acceptThreshold =>
          Decided(
            c,
            f,
            MatchOutcome.Rejected,
            1.0 - resp.confidence,
            v.reasons ++ resp.reasonCodes :+ "llm_rejected",
            rules,
            model
          )
        case AdjudicationSchema.Abstain => unresolved(resp.reasonCodes)
        case _ => unresolved(Vector(AdjudicationSchema.ReasonLowConfidence))

  /** The ORCID node ID used by clustering for an ORCID researcher. */
  def orcidNode(orcid: String): String = OrcidPrefix + orcid
