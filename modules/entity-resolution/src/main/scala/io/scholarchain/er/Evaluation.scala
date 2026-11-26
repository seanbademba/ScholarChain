package io.scholarchain.er

import io.scholarchain.core.*

/** A labeled mention pair.
  *
  * @param label
  *   true when both mentions carry the same ORCID, false when they carry different ORCIDs
  * @param category
  *   `orcid-equal`, `orcid-differ-same-name` (a same-name homonym) or `orcid-differ-variant-name`
  */
final case class SilverPair(
    candidateId: String,
    left: String,
    right: String,
    label: Boolean,
    category: String
)

/** Confusion counts of a labeled set. Columns are the policy outcomes. */
final case class Confusion(
    posAccepted: Int,
    posRejected: Int,
    posUnresolved: Int,
    posConflict: Int,
    negAccepted: Int,
    negRejected: Int,
    negUnresolved: Int,
    negConflict: Int
):
  def total: Int =
    posAccepted + posRejected + posUnresolved + posConflict + negAccepted + negRejected +
      negUnresolved + negConflict
  def positives: Int = posAccepted + posRejected + posUnresolved + posConflict
  def negatives: Int = total - positives

  /** Of the pairs called a match, the share that are matches. UNDEFINED (None) when nothing was
    * accepted: it is not 0.
    */
  def precision: Option[Double] =
    if posAccepted + negAccepted == 0 then None
    else Some(posAccepted.toDouble / (posAccepted + negAccepted))

  /** Of all true matches, the share accepted. Abstentions count as misses. None without positives.
    */
  def recall: Option[Double] =
    if positives == 0 then None else Some(posAccepted.toDouble / positives)

  /** Recall over the positives that were decided (accepted or rejected). */
  def recallOnDecided: Option[Double] =
    if posAccepted + posRejected == 0 then None
    else Some(posAccepted.toDouble / (posAccepted + posRejected))

  def f1: Option[Double] =
    for p <- precision; r <- recall if p + r > 0.0 yield 2 * p * r / (p + r)

  /** Share of pairs left unresolved. */
  def abstentionRate: Double =
    if total == 0 then 0.0 else (posUnresolved + negUnresolved).toDouble / total

  /** Share of the true non-matches that were accepted (false-positive rate). None without
    * negatives.
    */
  def falsePositiveRate: Option[Double] =
    if negatives == 0 then None else Some(negAccepted.toDouble / negatives)

  /** Share of the pairs that are true matches. */
  def positiveRate: Option[Double] =
    if total == 0 then None else Some(positives.toDouble / total)

/** One row of the human review queue. Labels are never filled by the system. */
final case class ReviewRow(
    pairId: String,
    candidateId: String,
    kind: String,
    leftId: String,
    rightId: String,
    leftName: String,
    rightName: String,
    leftWorkId: String,
    rightWorkId: String,
    leftSource: String,
    rightSource: String,
    leftSourceRecord: String,
    rightSourceRecord: String,
    stratum: String,
    systemDecision: String,
    systemConfidence: Double,
    matchPath: String,
    heldOutDecision: String
)

/** Gold metrics computed from a human-labeled review queue (weights frozen). */
final case class GoldResult(
    labeled: Int,
    skipped: Int,
    unknown: Int,
    devProduction: Confusion,
    devHeldOut: Confusion,
    testProduction: Confusion,
    testHeldOut: Confusion,
    report: String
)

object Evaluation:

  val LabelNote: String =
    "SILVER labels derived from ORCID evidence; human-reviewed gold labels PENDING"

  val QueueHeader: Vector[String] = Vector(
    "pair_id",
    "candidate_id",
    "kind",
    "left_id",
    "right_id",
    "left_name",
    "right_name",
    "left_work_id",
    "right_work_id",
    "left_source",
    "right_source",
    "left_source_record",
    "right_source_record",
    "stratum",
    "system_decision",
    "system_confidence",
    "match_path",
    "heldout_decision",
    "human_label",
    "reviewer",
    "notes"
  )

  // Evaluation-only parameters (not policy): the review-queue size, the work-proxy rule, the
  // sensitivity grid and the dev/test split.
  private val QueueTarget = 210
  private val ProxyTitleSimilarity = 0.9
  private val ProxyYearGap = 1
  private val AcceptGrid = Vector(0.80, 0.85, 0.90, 0.92, 0.95, 0.98)
  private val RejectGrid = Vector(0.10, 0.20, 0.35, 0.50)
  private val DevBuckets = 3
  private val SplitBuckets = 10

  // ---------------------------------------------------------------------------------------------
  // Silver labels and confusion
  // ---------------------------------------------------------------------------------------------

  /** Silver pairs: mention pairs from the name blocks where both mentions carry an ORCID. */
  def silverPairs(inputs: ErInputs): Vector[SilverPair] =
    val m = inputs.mentions.map(x => x.mentionId -> x).toMap
    inputs.candidates
      .filter(_.kind == MatchCandidateKind.MentionToMention)
      .groupBy(c => (c.leftId, c.rightId))
      .values
      .map(_.minBy(_.candidateId)(using PairOrder.ordering))
      .toVector
      .flatMap { c =>
        for
          a <- m.get(c.leftId)
          b <- m.get(c.rightId)
          oa <- a.orcid
          ob <- b.orcid
        yield
          val same = Text.tokens(a.normalizedName) == Text.tokens(b.normalizedName)
          val cat =
            if oa == ob then "orcid-equal"
            else if same then "orcid-differ-same-name"
            else "orcid-differ-variant-name"
          SilverPair(c.candidateId, c.leftId, c.rightId, oa == ob, cat)
      }
      .sortBy(_.candidateId)(using PairOrder.ordering)

  def confusionOf(items: Seq[(Boolean, MatchOutcome)]): Confusion =
    def n(label: Boolean, o: MatchOutcome): Int = items.count(_ == ((label, o)))
    Confusion(
      n(true, MatchOutcome.Accepted),
      n(true, MatchOutcome.Rejected),
      n(true, MatchOutcome.Unresolved),
      n(true, MatchOutcome.Conflict),
      n(false, MatchOutcome.Accepted),
      n(false, MatchOutcome.Rejected),
      n(false, MatchOutcome.Unresolved),
      n(false, MatchOutcome.Conflict)
    )

  def confusion(pairs: Vector[SilverPair], decided: Map[String, Decided]): Confusion =
    confusionOf(pairs.flatMap(p => decided.get(p.candidateId).map(d => (p.label, d.outcome))))

  /** The match path of a decision, from its rules and reason codes. `llm_unavailable` (budget
    * exhausted) is kept apart from `llm_abstained` (the adjudicator was asked and abstained).
    */
  def pathOf(d: Decided): String =
    if d.rules.exists(r => r == "hard:orcid-equal" || r == "hard:doi-equal") then "exact-id"
    else if d.rules.exists(_.startsWith("hard:")) then "hard-rule"
    else if d.reasons.contains("candidate_cap_exceeded") then "bounded-candidate-cap"
    else if d.rules.exists(_.startsWith("adjudication:")) then "adjudication (llm_abstained)"
    else if d.reasons.contains(AdjudicationSchema.ReasonUnavailable) then
      "score (llm_unavailable: budget exhausted)"
    else "score"

  // ---------------------------------------------------------------------------------------------
  // Formatting helpers
  // ---------------------------------------------------------------------------------------------

  private def f3(x: Double): String = f"$x%.3f"
  private def opt(x: Option[Double]): String = x.fold("undefined")(f3)
  private def pct(n: Int, d: Int): String = if d == 0 then "n/a" else f"${100.0 * n / d}%.1f%%"

  private def matrix(c: Confusion): String =
    Vector(
      "| | accepted | rejected | unresolved | conflict |",
      "| --- | --- | --- | --- | --- |",
      s"| true match | ${c.posAccepted} | ${c.posRejected} | ${c.posUnresolved} | ${c.posConflict} |",
      s"| true non-match | ${c.negAccepted} | ${c.negRejected} | ${c.negUnresolved} | ${c.negConflict} |"
    ).mkString("\n")

  /** The matrix for text that is passed through `stripMargin` afterwards: every line gets one extra
    * leading `|` that `stripMargin` consumes.
    */
  private def matrixM(c: Confusion): String = matrix(c).linesIterator.map("|" + _).mkString("\n")

  private def metricLine(c: Confusion): String =
    s"pairs ${c.total}; precision ${opt(c.precision)}, recall ${opt(c.recall)} " +
      s"(on decided ${opt(c.recallOnDecided)}), F1 ${opt(c.f1)}, " +
      s"abstention rate ${f3(c.abstentionRate)}"

  // ---------------------------------------------------------------------------------------------
  // Threshold sensitivity
  // ---------------------------------------------------------------------------------------------

  /** Outcome of a decision under other thresholds. Hard rules and bounded pairs keep theirs. */
  private def reclassify(
      d: Decided,
      policy: ErPolicy,
      accept: Double,
      reject: Double
  ): MatchOutcome =
    if d.rules.exists(_.startsWith("hard:")) || d.reasons.contains("candidate_cap_exceeded") then
      d.outcome
    else
      Policy.classify(d.confidence, policy.copy(acceptThreshold = accept, rejectThreshold = reject))

  private def sensitivity(
      silver: Vector[SilverPair],
      held: Map[String, Decided],
      policy: ErPolicy
  ): String =
    val rows = for
      a <- AcceptGrid
      r <- RejectGrid if r < a
    yield
      val c = confusionOf(
        silver.flatMap(p =>
          held.get(p.candidateId).map(d => (p.label, reclassify(d, policy, a, r)))
        )
      )
      f"| $a%.2f | $r%.2f | ${c.posAccepted + c.negAccepted} | ${opt(c.precision)} | ${opt(c.recall)} | ${f3(c.abstentionRate)} | ${c.negAccepted} |"
    (Vector(
      "| accept | reject | accepted | precision | recall | abstention | false positives |",
      "| --- | --- | --- | --- | --- | --- | --- |"
    ) ++ rows).mkString("\n")

  // ---------------------------------------------------------------------------------------------
  // Work-resolution proxy
  // ---------------------------------------------------------------------------------------------

  /** PROXY work-resolution evaluation. Positives are the DOI-linked work pairs; negatives are, for
    * each positive, the most title-similar work of another source with the same year and a
    * different DOI. The rule under test is title similarity and year only (the DOI is hidden). It
    * measures how well DOI-free evidence would recover DOI links. It is NOT a quality estimate of
    * the shipped DOI rule and has no human labels.
    */
  def workProxy(inputs: ErInputs): String =
    val works = inputs.works.sortBy(_.workId)(using PairOrder.ordering)
    val byId = works.map(w => w.workId -> w).toMap
    val positives = inputs.candidates
      .filter(_.kind == MatchCandidateKind.WorkToWork)
      .flatMap(c => for a <- byId.get(c.leftId); b <- byId.get(c.rightId) yield (a, b))
    def rule(a: WorkRecord, b: WorkRecord): Boolean =
      Text.jaroWinkler(a.normalizedTitle, b.normalizedTitle) >= ProxyTitleSimilarity &&
        (for ya <- a.year; yb <- b.year yield math.abs(ya - yb) <= ProxyYearGap).getOrElse(false)
    val negatives = positives.flatMap { (a, _) =>
      val cands = works.filter(c =>
        c.workId != a.workId && c.source != a.source && c.year == a.year && a.year.isDefined &&
          c.doi.isDefined && a.doi.isDefined && c.doi != a.doi
      )
      if cands.isEmpty then None
      else Some((a, cands.maxBy(c => Text.jaroWinkler(a.normalizedTitle, c.normalizedTitle))))
    }.distinct
    val tp = positives.count(rule(_, _))
    val fp = negatives.count(rule(_, _))
    val fn = positives.size - tp
    val prec = if tp + fp == 0 then None else Some(tp.toDouble / (tp + fp))
    val rec = if positives.isEmpty then None else Some(tp.toDouble / positives.size)
    s"""|PROXY (not human-labeled; DOI-derived silver). Positives: ${positives.size} DOI-linked work
        |pairs. Negatives: ${negatives.size} hardest same-year different-DOI work pairs of another
        |source. Rule under test: title similarity >= $ProxyTitleSimilarity and year gap <= $ProxyYearGap
        |(DOI hidden).
        |
        |TP $tp, FP $fp, FN $fn; precision ${opt(prec)}, recall ${opt(rec)}.
        |The shipped work rule (exact DOI plus year and author gates) accepts all DOI-verified
        |pairs by construction, so this proxy only shows how far DOI-free evidence would get.""".stripMargin

  // ---------------------------------------------------------------------------------------------
  // Review queue
  // ---------------------------------------------------------------------------------------------

  private def csvField(s: String): String =
    if s.exists(ch => ch == ',' || ch == '"' || ch == '\n' || ch == '\r') then
      "\"" + s.replace("\"", "\"\"") + "\""
    else s

  def csvLine(fields: Seq[String]): String = fields.map(csvField).mkString(",")

  def queueCsv(rows: Vector[ReviewRow]): String =
    val lines = csvLine(QueueHeader) +: rows.map { r =>
      csvLine(
        Seq(
          r.pairId,
          r.candidateId,
          r.kind,
          r.leftId,
          r.rightId,
          r.leftName,
          r.rightName,
          r.leftWorkId,
          r.rightWorkId,
          r.leftSource,
          r.rightSource,
          r.leftSourceRecord,
          r.rightSourceRecord,
          r.stratum,
          r.systemDecision,
          f3(r.systemConfidence),
          r.matchPath,
          r.heldOutDecision,
          "",
          "",
          ""
        )
      )
    }
    lines.mkString("", "\n", "\n")

  private def stableKey(id: String): String = Hashing.idHash("er-review-queue/v1", Seq(id))

  /** Build the stratified review queue. Deterministic: ties and random-like choices use a hash of
    * the candidate ID. Labels, reviewer and notes are left blank.
    */
  def buildQueue(
      inputs: ErInputs,
      silver: Vector[SilverPair],
      held: Map[String, Decided],
      production: Map[String, Decided]
  ): Vector[ReviewRow] =
    val men = inputs.mentions.map(m => m.mentionId -> m).toMap
    val works = inputs.works.map(w => w.workId -> w).toMap
    val cands = inputs.candidates
      .groupBy(c => (c.kind.wire, c.leftId, c.rightId))
      .values
      .map(_.minBy(_.candidateId)(using PairOrder.ordering))
      .toVector
      .sortBy(c => stableKey(c.candidateId))
    val silverBy = silver.map(s => s.candidateId -> s).toMap
    val mm = cands.filter(c =>
      c.kind == MatchCandidateKind.MentionToMention && held.contains(c.candidateId)
    )
    def heldOf(c: MatchCandidate) = held(c.candidateId)
    val chosen =
      scala.collection.mutable.LinkedHashMap.empty[String, String] // candidateId -> stratum
    def take(stratum: String, pool: Seq[MatchCandidate], n: Int): Unit =
      pool
        .filterNot(c => chosen.contains(c.candidateId))
        .take(n)
        .foreach(c => chosen(c.candidateId) = stratum)
    def silverIds(f: SilverPair => Boolean) = silver.filter(f).map(_.candidateId).toSet
    val byId = cands.map(c => c.candidateId -> c).toMap
    def ofIds(ids: Seq[String]) = ids.flatMap(byId.get)

    val fp = ofIds(
      silver
        .filter(s => !s.label && held.get(s.candidateId).exists(_.outcome == MatchOutcome.Accepted))
        .sortBy(s => -held(s.candidateId).confidence)
        .map(_.candidateId)
    )
    val fn = ofIds(
      silver
        .filter(s => s.label && held.get(s.candidateId).exists(_.outcome == MatchOutcome.Rejected))
        .sortBy(s => held(s.candidateId).confidence)
        .map(_.candidateId)
    )
    val abstain = mm
      .filter(c => heldOf(c).outcome == MatchOutcome.Unresolved)
      .sortBy(c => (-heldOf(c).confidence, c.candidateId))
    val homonymSilver = silverIds(s => !s.label && s.category == "orcid-differ-same-name")
    val variantSilver = silverIds(s => s.category == "orcid-differ-variant-name")
    val unlabeled = mm.filterNot(c => silverBy.contains(c.candidateId))
    def exactName(c: MatchCandidate) = heldOf(c).features.getOrElse("name_exact", 0.0) == 1.0
    def crossSource(c: MatchCandidate) =
      (for a <- men.get(c.leftId); b <- men.get(c.rightId)
      yield a.provenance.sourceDataset != b.provenance.sourceDataset).getOrElse(false)
    val homonymPool =
      mm.filter(c => homonymSilver.contains(c.candidateId)) ++
        unlabeled.filter(c => exactName(c) && c.candidateBlockSize >= 50)
    val variantPool =
      mm.filter(c => variantSilver.contains(c.candidateId)) ++
        mm.filter(c => silverBy.get(c.candidateId).exists(s => s.label && !exactName(c))) ++
        unlabeled.filter(c => !exactName(c))
    val workPool = cands.filter(_.kind == MatchCandidateKind.WorkToWork)

    take("false-positive (held-out)", fp, 20)
    take("false-negative (held-out)", fn, 20)
    take("high-confidence abstention", abstain, 25)
    take("homonym-risk name block", homonymPool, 30)
    take("name variant", variantPool, 30)
    take("cross-source mention pair", unlabeled.filter(crossSource), 30)
    take("same-source mention pair", unlabeled.filterNot(crossSource), 30)
    take("work-to-work (DOI)", workPool, 25)
    if chosen.size < QueueTarget then take("backfill mention pair", mm, QueueTarget - chosen.size)

    chosen.toVector.zipWithIndex.map { case ((id, stratum), i) =>
      val c = byId(id)
      val prod = production.get(id)
      val hd = held.get(id)
      def side(x: String): (String, String, String, String, String) =
        if c.kind == MatchCandidateKind.WorkToWork then
          val w = works.get(x)
          (
            w.fold("")(_.title.take(40)),
            x,
            w.fold("")(_.provenance.sourceDataset),
            w.fold("")(_.provenance.sourceRecordId),
            x
          )
        else
          val m = men.get(x)
          (
            m.fold("")(_.rawName),
            m.fold("")(_.workId),
            m.fold("")(_.provenance.sourceDataset),
            m.fold("")(_.provenance.sourceRecordId),
            x
          )
      val (ln, lw, ls, lr, _) = side(c.leftId)
      val (rn, rw, rs, rr, _) = side(c.rightId)
      ReviewRow(
        f"rq-${i + 1}%04d",
        id,
        c.kind.wire,
        c.leftId,
        c.rightId,
        ln,
        rn,
        lw,
        rw,
        ls,
        rs,
        lr,
        rr,
        stratum,
        prod.fold("")(_.outcome.wire),
        prod.fold(0.0)(_.confidence),
        prod.fold("")(pathOf),
        hd.fold("")(_.outcome.wire)
      )
    }

  // ---------------------------------------------------------------------------------------------
  // Gold evaluation from a human-labeled queue
  // ---------------------------------------------------------------------------------------------

  /** Parse CSV text (RFC 4180 quoting). Lines that start with `#` and blank lines are ignored. */
  def parseCsv(text: String): Vector[Vector[String]] =
    val rows = Vector.newBuilder[Vector[String]]
    var fields = Vector.newBuilder[String]
    val cur = new StringBuilder
    var inQuotes = false
    var atLineStart = true
    var skipLine = false
    var i = 0
    def endField(): Unit =
      fields += cur.toString
      cur.clear()
    def endRow(): Unit =
      endField()
      val r = fields.result()
      if !(r.size == 1 && r.head.isEmpty) then rows += r
      fields = Vector.newBuilder[String]
    while i < text.length do
      val ch = text(i)
      if skipLine then
        if ch == '\n' then
          skipLine = false
          atLineStart = true
      else if inQuotes then
        if ch == '"' && i + 1 < text.length && text(i + 1) == '"' then
          cur += '"'
          i += 1
        else if ch == '"' then inQuotes = false
        else cur += ch
      else if atLineStart && ch == '#' then skipLine = true
      else
        atLineStart = false
        ch match
          case '"' => inQuotes = true
          case ',' => endField()
          case '\r' => ()
          case '\n' =>
            endRow()
            atLineStart = true
          case _ => cur += ch
      i += 1
    if cur.nonEmpty || fields.result().nonEmpty then endRow()
    rows.result()

  /** Split bucket of a candidate: the first byte of its hash. Buckets below `DevBuckets` are the
    * dev split, the rest is the held-out test split. The weights are frozen: nothing is fitted.
    */
  private def isDev(candidateId: String): Boolean =
    Integer.parseInt(stableKey(candidateId).take(2), 16) % SplitBuckets < DevBuckets

  private[er] final class InvalidGoldLabels(message: String)
      extends IllegalArgumentException(message)

  private case class GoldLabels(labeled: Vector[(String, Boolean)], skipped: Int)

  private def parseGoldLabels(csvText: String): GoldLabels =
    val rows = parseCsv(csvText)
    val header = rows.headOption.map(_.map(_.trim.toLowerCase)).getOrElse(Vector.empty)
    val idCol = header.indexOf("candidate_id")
    val labelCol = header.indexOf("human_label")
    val body = if idCol < 0 || labelCol < 0 then Vector.empty else rows.tail
    val seen = scala.collection.mutable.HashSet.empty[String]
    body.iterator.zipWithIndex.foreach { (row, index) =>
      row.lift(idCol).map(_.trim).filter(_.nonEmpty).foreach { id =>
        if !seen.add(id) then
          throw new InvalidGoldLabels(
            s"duplicate candidate_id in gold labels at data row ${index + 1}"
          )
      }
    }
    val labeled = body.flatMap { r =>
      if r.size <= math.max(idCol, labelCol) then None
      else
        r(labelCol).trim.toLowerCase match
          case "match" => Some((r(idCol).trim, true))
          case "non-match" => Some((r(idCol).trim, false))
          case _ => None
    }
    GoldLabels(labeled, body.size - labeled.size)

  def gold(
      csvText: String,
      production: Map[String, Decided],
      heldOut: Map[String, Decided]
  ): GoldResult =
    summarizeGold(parseGoldLabels(csvText), production, heldOut)

  private def summarizeGold(
      labels: GoldLabels,
      production: Map[String, Decided],
      heldOut: Map[String, Decided]
  ): GoldResult =
    val GoldLabels(labeled, skipped) = labels
    val known = labeled.filter((id, _) => production.contains(id) || heldOut.contains(id))
    val unknown = labeled.size - known.size
    def conf(items: Vector[(String, Boolean)], by: Map[String, Decided]) =
      confusionOf(items.flatMap((id, l) => by.get(id).map(d => (l, d.outcome))))
    val dev = known.filter((id, _) => isDev(id))
    val test = known.filterNot((id, _) => isDev(id))
    val (dp, dh, tp, th) =
      (conf(dev, production), conf(dev, heldOut), conf(test, production), conf(test, heldOut))
    val report =
      s"""|## Gold evaluation (human labels, weights frozen)
          |
          |Labeled pairs used: ${known.size} (dev ${dev.size}, held-out test ${test.size}); skipped
          |(unsure or blank): $skipped; unknown candidate IDs: $unknown. The split is by a hash of the
          |candidate ID (dev = $DevBuckets of $SplitBuckets buckets). Nothing is fitted on either split.
          |
          |### Held-out test split, production decisions (ORCID visible)
          |${metricLine(tp)}
          ${matrixM(tp)}
          |
          |### Held-out test split, ORCID-hidden decisions
          |${metricLine(th)}
          ${matrixM(th)}
          |
          |### Dev split (for inspection only), production decisions
          |${metricLine(dp)}
          |
          |### Dev split, ORCID-hidden decisions
          |${metricLine(dh)}""".stripMargin
    GoldResult(known.size, skipped, unknown, dp, dh, tp, th, report)

  // ---------------------------------------------------------------------------------------------
  // The evaluation
  // ---------------------------------------------------------------------------------------------

  final case class Result(
      silver: Vector[SilverPair],
      heldOut: Confusion,
      orcidVisible: Confusion,
      byCategory: Vector[(String, Confusion)],
      report: String,
      queue: Vector[ReviewRow],
      queueCsv: String,
      queueStrata: Vector[(String, Int)],
      gold: Option[GoldResult]
  )

  /** Run the evaluation. ORCID is hidden from the features of the held-out run (`useOrcid =
    * false`); the ORCID-visible run is reported only to show that it is trivially perfect.
    */
  def evaluate(
      inputs: ErInputs,
      policy: ErPolicy,
      adjudicator: Adjudicator,
      goldCsv: Option[String] = None
  ): Result =
    val goldLabels = goldCsv.map(parseGoldLabels)
    val silver = silverPairs(inputs)
    val masked = Resolver.decideAll(inputs, policy, adjudicator, useOrcid = false)
    val visible = Resolver.decideAll(inputs, policy, adjudicator, useOrcid = true)
    val maskedBy = masked.decisions.map(d => d.candidate.candidateId -> d).toMap
    val visibleBy = visible.decisions.map(d => d.candidate.candidateId -> d).toMap
    val held = confusion(silver, maskedBy)
    val vis = confusion(silver, visibleBy)
    val categories = silver.map(_.category).distinct.sorted
    val cats = categories.map(k => k -> confusion(silver.filter(_.category == k), maskedBy))
    val names = inputs.mentions.map(m => m.mentionId -> m.normalizedName).toMap
    def line(p: SilverPair): String =
      val d = maskedBy(p.candidateId)
      s"- ${names(p.left)} | ${names(p.right)} [${p.category}] ${d.outcome.wire} " +
        s"conf ${f3(d.confidence)} reasons ${d.reasons.mkString(",")} candidate ${p.candidateId}"
    val labeled = silver.filter(p => maskedBy.contains(p.candidateId))
    val fps = labeled
      .filter(p => !p.label && maskedBy(p.candidateId).outcome == MatchOutcome.Accepted)
      .sortBy(p => -maskedBy(p.candidateId).confidence)
    val fns = labeled
      .filter(p => p.label && maskedBy(p.candidateId).outcome == MatchOutcome.Rejected)
      .sortBy(p => maskedBy(p.candidateId).confidence)
    val missed = labeled
      .filter(p => p.label && maskedBy(p.candidateId).outcome == MatchOutcome.Unresolved)
      .sortBy(p => -maskedBy(p.candidateId).confidence)
    val scored = labeled.filter(p => !maskedBy(p.candidateId).rules.exists(_.startsWith("hard:")))
    val bins = (0 until 10).map { i =>
      val xs = scored.filter(p => math.min((maskedBy(p.candidateId).confidence * 10).toInt, 9) == i)
      val rate = if xs.isEmpty then "n/a" else f3(xs.count(_.label).toDouble / xs.size)
      f"- [${i / 10.0}%.1f, ${(i + 1) / 10.0}%.1f): ${xs.size} pairs, observed match rate $rate"
    }

    // Headline: false-positive rates on the negative categories.
    val negCats = cats.filter(_._2.negatives > 0)
    val fpLines = negCats.map { (k, c) =>
      s"- $k: ${c.negatives} negatives; accepted (false positives) ${c.negAccepted} = ${pct(c.negAccepted, c.negatives)}; " +
        s"rejected ${c.negRejected}; unresolved ${c.negUnresolved}; conflict ${c.negConflict}"
    }
    val allNeg =
      s"- all negatives: ${held.negatives}; accepted (false positives) ${held.negAccepted} = ${pct(held.negAccepted, held.negatives)}"

    // Per-path metrics (held-out decisions, silver pairs).
    def pathTable(by: Map[String, Decided]): String =
      val rows = labeled.flatMap(p => by.get(p.candidateId).map(d => (pathOf(d), p, d)))
      val lines = rows.groupBy(_._1).toVector.sortBy(_._1).map { (path, xs) =>
        val c = confusionOf(xs.map(x => (x._2.label, x._3.outcome)))
        s"| $path | ${c.total} | ${c.posAccepted} | ${c.negAccepted} | ${c.posRejected + c.negRejected} | ${c.posUnresolved + c.negUnresolved} | ${c.posConflict + c.negConflict} | ${opt(c.precision)} |"
      }
      (Vector(
        "| path | pairs | TP | FP | rejected | unresolved | conflict | precision |",
        "| --- | --- | --- | --- | --- | --- | --- | --- |"
      ) ++ lines).mkString("\n")

    val queue = buildQueue(inputs, silver, maskedBy, visibleBy)
    val strata = queue.groupBy(_.stratum).toVector.map((k, v) => k -> v.size).sortBy(_._1)
    val goldRes = goldLabels.map(summarizeGold(_, visibleBy, maskedBy))

    val sections = Vector(
      s"# Entity-resolution evaluation (policy ${policy.version}, policy file ${policy.policyFileVersion})",
      s"""|LABELS: $LabelNote. Positives: mention pairs with the same ORCID. Negatives: mention pairs
          |with different ORCIDs (same-name homonyms and variant names). Pairs come from the Hadoop
          |name blocks. Thresholds: accept ${policy.acceptThreshold}, reject ${policy.rejectThreshold} (from
          |configuration). Policy file sha256 ${policy.policyFileSha256}.""".stripMargin,
      s"""|## 1. Headline: false-positive rates on the negatives (ORCID hidden from the features)
          |${fpLines.mkString("\n")}
          |$allNeg
          |
          |A false positive is a pair of DIFFERENT people (different ORCIDs) that the policy accepted
          |as the same person. These rates, not the aggregate precision below, measure the merge
          |risk. The negative sets are small (counts above), so each rate has a wide interval.""".stripMargin,
      "## 2. Confusion per category (ORCID hidden)\n" +
        cats.map((k, c) => s"### $k\n${metricLine(c)}\n\n${matrix(c)}").mkString("\n\n"),
      s"""|## 3. Aggregate metrics (ORCID hidden)
          |${metricLine(held)}
          |
          ${matrixM(held)}
          |
          |BASE-RATE CAVEAT: ${pct(
          held.positives,
          held.total
        )} of the silver pairs are positives. A policy that
          |accepted every pair would score precision ${opt(held.positiveRate)} here, so a high precision
          |says little. Recall counts every rejected or unresolved true match as a miss. Precision is
          |"undefined" when nothing is accepted (it is not 0). The silver set is cross-source
          |same-person pairs of ORCID-carrying authors, not a sample of all candidate pairs.""".stripMargin,
      s"""|## 4. Leakage disclosure
          |The rules, the weights, the 0.8 name-similarity cutoff and the `initialsCompatible` change
          |(first given name compared when token counts differ) were set or adjusted with the
          |ORCID-labeled silver data in view. Hiding ORCID from the features removes the decisive
          |evidence but NOT this design-time exposure. The figures above are therefore NOT a clean
          |held-out estimate. Only human gold labels on a split that was frozen before tuning can give
          |one (see the review queue and the gold evaluation path).""".stripMargin,
      s"""|## 5. ORCID-visible run (NOT a quality estimate: the labels and the decisive evidence coincide)
          |${metricLine(vis)}
          |
          ${matrixM(vis)}""".stripMargin,
      "## 6. Threshold sensitivity (ORCID hidden; hard rules and bounded pairs unchanged; the adjudicator abstains)\n" +
        sensitivity(silver, maskedBy, policy),
      "## 7. Metrics by match path\n### ORCID hidden\n" + pathTable(maskedBy) +
        "\n\n### ORCID visible (production)\n" + pathTable(visibleBy) +
        "\n\nThe adjudication path only abstains (offline adjudicator). LLM-adjudicated accuracy cannot be measured without a real model adapter.",
      "## 8. Work resolution (proxy)\n" + workProxy(inputs),
      "## 9. Calibration of the held-out score (score-decided pairs only)\n" + bins.mkString("\n"),
      s"""|## 10. Error analysis (held-out)
          |### False positives (accepted, true non-match): ${fps.size}
          |${if fps.isEmpty then "- none" else fps.take(20).map(line).mkString("\n")}
          |### False negatives (rejected, true match): ${fns.size}
          |${if fns.isEmpty then "- none" else fns.take(20).map(line).mkString("\n")}
          |### Highest-confidence unresolved true matches: ${missed.size} unresolved in total
          |${
          if missed.isEmpty then "- none" else missed.take(10).map(line).mkString("\n")
        }""".stripMargin,
      s"""|## 11. Review queue
          |${queue.size} pairs for human labeling, strata: ${strata
          .map((k, n) => s"$k $n")
          .mkString("; ")}.
          |Labels are blank: no label is filled by the system.""".stripMargin,
      s"""|## 12. Limits
          |- The candidate cap (`er.max-candidates-per-record`) is applied per side: a pair is kept
          |  when either mention keeps it in its top-N, so a mention can end with more than N pairs.
          |  Dropped pairs stay unresolved (`candidate_cap_exceeded`) and are counted per block.
          |- Everything runs in memory on one JVM: the sample scale only. A full corpus needs a
          |  partitioned (Spark) implementation of the same policy.
          |- Citation-neighbourhood evidence is not available in the Phase 4 datasets and is not used.""".stripMargin
    ) ++ goldRes.map(_.report)
    Result(
      silver,
      held,
      vis,
      cats,
      sections.mkString("\n\n"),
      queue,
      queueCsv(queue),
      strata,
      goldRes
    )
