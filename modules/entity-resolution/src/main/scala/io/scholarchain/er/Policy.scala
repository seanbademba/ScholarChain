package io.scholarchain.er

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*

/** The weights of the additive log-odds score (policy family `er-policy-v1`).
  *
  * These are policy definition, versioned together with `er.policy-version` and the code version of
  * the run. They were set once, from reasoning about each signal, and were NOT fitted to the silver
  * labels (see the evaluation report). The THRESHOLDS are not here: they come only from the
  * configuration (`er.accept-threshold`, `er.reject-threshold`).
  */
final case class Weights(
    bias: Double,
    nameExact: Double,
    initialsCompatible: Double,
    nameSimilarityScale: Double,
    nameSimilarityFloor: Double,
    blockPenalty: Double,
    coauthorJaccard: Double,
    sharedCoauthor: Double,
    sharedCoauthorCap: Int,
    venueSame: Double,
    venueDiffer: Double,
    yearGapPenalty: Double,
    yearGapFree: Int,
    yearGapCap: Double,
    linkedWorkPosition: Double,
    institutionEqual: Double,
    institutionDiffer: Double,
    reliabilityScale: Double,
    reliabilityCentre: Double,
    exactOrcidConfidence: Double,
    exactDoiConfidence: Double,
    hardRejectConfidence: Double,
    conflictConfidence: Double,
    workAuthorOverlapMin: Double,
    workYearGapMax: Int,
    nameSimilarityCutoff: Double,
    unresolvedDoiUnverified: Double,
    unresolvedDoiMismatch: Double,
    unresolvedOrcidInvalid: Double,
    unresolvedMentionWithoutOrcid: Double,
    reasonCodeMinTerm: Double
)

/** The versioned decision policy: thresholds (from config), bounds and the scoring weights.
  *
  * @param maxAdjudications
  *   bound on the number of pairs sent to the adjudicator in one run. Pairs beyond it are left
  *   unresolved with `llm_unavailable`.
  * @param sourceReliability
  *   reliability of each source dataset in [0,1] (by `SourceType` wire value)
  */
final case class ErPolicy(
    version: String,
    acceptThreshold: Double,
    rejectThreshold: Double,
    maxCandidatesPerRecord: Int,
    maxAdjudications: Int,
    weights: Weights,
    sourceReliability: Map[String, Double],
    defaultReliability: Double,
    policyFileVersion: String,
    policyFileSha256: String
):
  def reliability(source: String): Double = sourceReliability.getOrElse(source, defaultReliability)

object ErPolicy:
  /** Thresholds, policy version and the candidate bound come from the loaded core configuration
    * (`er.*`). Every other number comes from the versioned policy file.
    */
  def fromConfig(c: ErConfig, file: PolicyFile): ErPolicy =
    ErPolicy(
      c.policyVersion,
      c.acceptThreshold,
      c.rejectThreshold,
      c.maxCandidatesPerRecord,
      file.adjudicationBudget,
      file.weights,
      file.sourceReliability,
      file.defaultReliability,
      file.fileVersion,
      file.sha256
    )

/** The outcome of the policy for one pair, before adjudication and bounding. */
final case class Verdict(
    outcome: MatchOutcome,
    confidence: Double,
    reasons: Vector[String],
    rules: Vector[String]
):
  /** Hard rules are decisive and never bounded or adjudicated. */
  def isHard: Boolean = rules.exists(_.startsWith("hard:"))

object Policy:

  private def clamp(x: Double): Double = math.max(0.0, math.min(1.0, x))
  private def sigmoid(x: Double): Double = 1.0 / (1.0 + math.exp(-x))

  /** Threshold boundaries: accepted at or above the accept threshold, rejected at or below the
    * reject threshold, otherwise unresolved.
    */
  def classify(p: Double, policy: ErPolicy): MatchOutcome =
    if p >= policy.acceptThreshold then MatchOutcome.Accepted
    else if p <= policy.rejectThreshold then MatchOutcome.Rejected
    else MatchOutcome.Unresolved

  /** The additive score, with the reason codes of the terms that moved it. */
  def score(f: Map[String, Double], policy: ErPolicy): (Double, Vector[String]) =
    val w = policy.weights
    val terms = Vector.newBuilder[(String, Double)]
    def term(code: String, v: Double): Unit = if v != 0.0 then terms += (code -> v)
    def has(k: String) = f.contains(k)
    val exact = f.getOrElse("name_exact", 0.0) == 1.0
    if exact then term("name_exact", w.nameExact)
    else
      if f.getOrElse("initials_compatible", 0.0) == 1.0 then
        term("initials_compatible", w.initialsCompatible)
      val sim = f.getOrElse("name_similarity", 0.0)
      term(
        "name_similar",
        w.nameSimilarityScale * math.max(
          0.0,
          (sim - w.nameSimilarityFloor) / (1.0 - w.nameSimilarityFloor)
        )
      )
    val block = f.getOrElse("block_size", 2.0)
    term("large_block", -w.blockPenalty * math.log(math.max(block, 2.0) / 2.0))
    term("coauthor_overlap", w.coauthorJaccard * f.getOrElse("coauthor_jaccard", 0.0))
    term(
      "shared_coauthor",
      w.sharedCoauthor * math.min(
        f.getOrElse("shared_coauthors", 0.0),
        w.sharedCoauthorCap.toDouble
      )
    )
    if has("venue_overlap") then
      term(
        if f("venue_overlap") == 1.0 then "venue_overlap" else "venue_differs",
        if f("venue_overlap") == 1.0 then w.venueSame else w.venueDiffer
      )
    if has("year_distance") then
      term(
        "year_gap",
        -math.min(
          w.yearGapCap,
          w.yearGapPenalty * math.max(0.0, f("year_distance") - w.yearGapFree)
        )
      )
    term("linked_work_position", w.linkedWorkPosition * f.getOrElse("linked_work_position", 0.0))
    if has("institution_equal") then
      term(
        if f("institution_equal") == 1.0 then "institution_equal" else "institution_differs",
        if f("institution_equal") == 1.0 then w.institutionEqual else w.institutionDiffer
      )
    term(
      "source_reliability",
      w.reliabilityScale * (f
        .getOrElse("source_reliability", w.reliabilityCentre) - w.reliabilityCentre)
    )
    val ts = terms.result()
    val logit = w.bias + ts.map(_._2).sum
    // Only terms that matter enough to explain the score become reason codes.
    val codes = ts.filter((_, v) => math.abs(v) >= w.reasonCodeMinTerm).map(_._1)
    (sigmoid(logit), codes)

  /** Decide one mention pair from its features. Hard rules first, then the score. */
  def decideMentionPair(f: SortedMap[String, Double], policy: ErPolicy): Verdict =
    val w = policy.weights
    def hard(o: MatchOutcome, conf: Double, reason: String, rule: String) =
      Verdict(o, conf, Vector(reason), Vector(s"hard:$rule"))
    if f.getOrElse("same_work", 0.0) == 1.0 then
      hard(
        MatchOutcome.Rejected,
        w.hardRejectConfidence,
        "same_work_distinct_positions",
        "same-work"
      )
    else if f.getOrElse("orcid_both_present", 0.0) == 1.0 then
      if f.getOrElse("orcid_equal", 0.0) == 1.0 then
        hard(MatchOutcome.Accepted, w.exactOrcidConfidence, "exact_orcid_match", "orcid-equal")
      else hard(MatchOutcome.Conflict, w.conflictConfidence, "orcid_conflict", "orcid-conflict")
    else if f.getOrElse("dblp_suffix_conflict", 0.0) == 1.0 then
      hard(MatchOutcome.Rejected, w.hardRejectConfidence, "dblp_homonym_suffix", "dblp-suffix")
    else if f.getOrElse("initials_compatible", 0.0) == 0.0 &&
      f.getOrElse("name_similarity", 0.0) < w.nameSimilarityCutoff
    then hard(MatchOutcome.Rejected, w.hardRejectConfidence, "name_incompatible", "name")
    else
      val (p, codes) = score(f, policy)
      val outcome = classify(p, policy)
      val tail = outcome match
        case MatchOutcome.Accepted => "score_above_accept"
        case MatchOutcome.Rejected => "score_below_reject"
        case _ => "score_borderline"
      Verdict(outcome, clamp(p), codes :+ tail, Vector(s"score:${policy.version}"))

  /** Decide a work pair that shares a DOI. The DOI must be verified on both works, and the works
    * must agree on year and authors, or the pair stays unresolved.
    */
  def decideWorkPair(f: SortedMap[String, Double], policy: ErPolicy): Verdict =
    val w = policy.weights
    if f.getOrElse("doi_equal", 0.0) != 1.0 then
      Verdict(
        MatchOutcome.Unresolved,
        w.unresolvedDoiUnverified,
        Vector("doi_not_verified"),
        Vector("hard:doi-unverified")
      )
    else if f.get("year_distance").exists(_ > w.workYearGapMax) ||
      f.getOrElse("author_overlap", 0.0) < w.workAuthorOverlapMin
    then
      Verdict(
        MatchOutcome.Unresolved,
        w.unresolvedDoiMismatch,
        Vector("doi_equal_but_content_mismatch"),
        Vector("hard:doi-mismatch")
      )
    else
      Verdict(
        MatchOutcome.Accepted,
        w.exactDoiConfidence,
        Vector("exact_doi"),
        Vector("hard:doi-equal")
      )

  /** Decide a mention against the external researcher named by an ORCID. */
  def decideMentionToOrcid(f: SortedMap[String, Double], policy: ErPolicy): Verdict =
    val w = policy.weights
    if f.getOrElse("orcid_checksum_valid", 0.0) != 1.0 then
      Verdict(
        MatchOutcome.Unresolved,
        w.unresolvedOrcidInvalid,
        Vector("orcid_invalid_checksum"),
        Vector("hard:orcid-checksum")
      )
    else if f.getOrElse("mention_orcid_present", 0.0) != 1.0 then
      Verdict(
        MatchOutcome.Unresolved,
        w.unresolvedMentionWithoutOrcid,
        Vector("mention_without_orcid"),
        Vector("hard:orcid-missing")
      )
    else if f.getOrElse("orcid_equal", 0.0) == 1.0 then
      val reg =
        if f.getOrElse("orcid_registry_present", 0.0) == 1.0 then "orcid_in_registry"
        else "orcid_not_in_registry"
      Verdict(
        MatchOutcome.Accepted,
        w.exactOrcidConfidence,
        Vector("exact_orcid_match", reg),
        Vector("hard:orcid-equal")
      )
    else
      Verdict(
        MatchOutcome.Conflict,
        w.conflictConfidence,
        Vector("orcid_conflict"),
        Vector("hard:orcid-conflict")
      )
