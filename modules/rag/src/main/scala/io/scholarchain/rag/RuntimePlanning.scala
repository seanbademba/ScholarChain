package io.scholarchain.rag

import io.scholarchain.core.*
import io.scholarchain.storage.*

import java.text.Normalizer
import java.util.Locale

final case class CollaborationPlan(
    query: QueryPlan,
    scope: RuntimeScope,
    comparisonWindow: Option[GraphWindow],
    semanticIndex: Option[VectorIndex]
)

private[rag] object RuntimeBounds:
  val maxQuestionChars = 1600
  val maxTopK = 10
  val maxHops = 5
  val maxEvidence = 100
  val maxFacts = 32
  val maxLabelChars = 180
  val policy = "collaboration-runtime-v1"

  def invalid[A](detail: String): StorageResult[A] =
    Left(StorageFailure(FailureKind.Invalid, "collaboration-runtime", detail))

  def normalize(value: String): String =
    Normalizer
      .normalize(value, Normalizer.Form.NFKC)
      .strip()
      .replaceAll("\\s+", " ")
      .toLowerCase(Locale.ROOT)

  def safeLabel(value: String): String =
    value
      .replaceAll("[\\p{Cc}\\p{Cf}]", " ")
      .replaceAll("\\s+", " ")
      .strip()
      .replace("<", "‹")
      .replace(">", "›")
      .take(maxLabelChars)

  def scopeEquals(left: RuntimeScope, right: RuntimeScope): Boolean =
    def field(a: Option[String], b: Option[String]): Boolean = a.map(normalize) == b.map(normalize)
    field(left.topic, right.topic) && field(left.venue, right.venue) &&
    field(left.institution, right.institution)

object CollaborationPlanner:
  private val quote = """["“]([^"“”]{1,180})["”]""".r
  private val filter = """(?i)\b(topic|venue|institution)\s*(?::|=)?\s*["“]([^"“”]{1,180})["”]""".r
  private val containsFilter =
    """(?iu)\b(?:topic|venue|institution)\b(?:\s*[:=]|\s+(?!(?:descriptions?|summaries|summary|overview)\b)[\p{L}\p{N}])""".r
  private val implicitScope = """(?iu)\b(?:in|at|within|from|during|since)\s+[\p{L}\p{N}]""".r
  private val rankingScope = """(?iu)\bfor\s+[\p{L}\p{N}]""".r
  private val dates = """(?i)(?<![0-9])([0-9]{4})\s*(?:-|–|to|through)\s*([0-9]{4})(?![0-9])""".r
  private val since = """(?i)\bsince\s+([0-9]{4})(?![0-9])""".r
  private val singleYear = """(?i)\b(?:in|during)\s+([0-9]{4})(?![0-9])""".r
  private val top = """(?i)\btop\s+([0-9]+)\b""".r
  private val pair = """(?iu)\bbetween\s+([^?;\r\n]{1,150}?)\s+and\s+([^?;\r\n]{1,150})""".r
  private val one = """(?iu)\b(?:for|of|about)\s+([^?;\r\n]{1,150})""".r
  private val modifiers = """(?iu)\s+(?:from|since|during|between|in)\s+[0-9]{4}(?:\D|$).*$""".r

  def parse(question: String, defaultWindow: GraphWindow): StorageResult[CollaborationPlan] =
    if question.isBlank || question.length > RuntimeBounds.maxQuestionChars ||
      question.codePoints().anyMatch(c => Character.isISOControl(c) && c != '\n' && c != '\t') ||
      GraphWindow.validate("defaultWindow", defaultWindow).nonEmpty
    then RuntimeBounds.invalid("invalid question or default graph window")
    else
      val qualifiers = filter.findAllMatchIn(question).toVector
      val stripped = filter.replaceAllIn(question, " ")
      val options =
        qualifiers.groupMap(m => m.group(1).toLowerCase(Locale.ROOT))(_.group(2).strip())
      val scopeGrammar = quote.replaceAllIn(stripped, " quoted-value ")
      val outsideWindows = singleYear.replaceAllIn(
        since.replaceAllIn(dates.replaceAllIn(scopeGrammar, " # "), " # "),
        " # "
      )
      if options.values.exists(v => v.size != 1 || v.head.isBlank) ||
        containsFilter.findFirstIn(scopeGrammar).nonEmpty ||
        implicitScope.findFirstIn(outsideWindows).nonEmpty
      then RuntimeBounds.invalid("use a single quoted value for each graph filter")
      else
        val namesInQuotes = quote.findAllMatchIn(stripped).map(_.group(1).strip()).toVector
        val grammarText = quote.replaceAllIn(stripped, " ")
        val lower = RuntimeBounds.normalize(grammarText)
        val datesFound = dates
          .findAllMatchIn(grammarText)
          .map(m => GraphWindow(m.group(1).toInt, m.group(2).toInt))
          .toVector
        val sinceFound = since
          .findAllMatchIn(grammarText)
          .map(m => GraphWindow(m.group(1).toInt, defaultWindow.endYear))
          .toVector
        val withoutRanges = dates.replaceAllIn(grammarText, " ")
        val single = singleYear
          .findAllMatchIn(withoutRanges)
          .map(m => GraphWindow(m.group(1).toInt, m.group(1).toInt))
          .toVector
        val windows = (datesFound ++ sinceFound ++ single).distinct
        val operation = classify(lower, windows.size)
        val selectedMetric = metric(lower, operation)
        val exactNames = namesInQuotes.filter(_.nonEmpty)
        val names =
          if exactNames.nonEmpty then exactNames
          else if operation == QueryOperation.ShortestPath ||
            operation == QueryOperation.DirectCollaboration ||
            operation == QueryOperation.CommunityMembership
          then
            pair
              .findFirstMatchIn(stripped)
              .map(m => Vector(cleanName(m.group(1)), cleanName(m.group(2))))
              .orElse(one.findFirstMatchIn(stripped).map(m => Vector(cleanName(m.group(1)))))
              .getOrElse(Vector.empty)
          else if operation != QueryOperation.RankResearchers && operation != QueryOperation.EvidenceLookup &&
            !requiresRanking(operation, lower)
          then
            one
              .findFirstMatchIn(stripped)
              .map(m => Vector(cleanName(m.group(1))))
              .getOrElse(Vector.empty)
          else Vector.empty
        val topK = top.findFirstMatchIn(lower).fold[Option[Int]](Some(5))(_.group(1).toIntOption)
        val scope = RuntimeScope(
          options.get("topic").map(_.head),
          options.get("venue").map(_.head),
          options.get("institution").map(_.head)
        )
        val ranksResearchers = operation == QueryOperation.RankResearchers ||
          operation == QueryOperation.BridgeAnalysis &&
          (names.isEmpty || requiresRanking(operation, lower))
        if ranksResearchers &&
          (names.nonEmpty || rankingScope.findFirstIn(outsideWindows).nonEmpty)
        then RuntimeBounds.invalid("use explicit quoted scope filters for researcher rankings")
        else if windows.size > 2 || windows.exists(
            GraphWindow.validate("queryWindow", _).nonEmpty
          ) ||
          windows.size == 2 && operation != QueryOperation.TemporalTrend ||
          names.size > 2 || names.exists(n =>
            n.isBlank || n.length > RuntimeBounds.maxLabelChars
          ) ||
          topK.forall(n => n < 1 || n > RuntimeBounds.maxTopK)
        then RuntimeBounds.invalid("question exceeds the supported field, date, or result bounds")
        else
          val window = windows.headOption.orElse(
            Option.when(operation != QueryOperation.EvidenceLookup)(defaultWindow)
          )
          val index = semantic(lower, operation, scope)
          val query = QueryPlan(
            planId = "plan-v1-" + SemanticText.hash(
              ujson.write(
                ujson.Arr(
                  question,
                  defaultWindow.startYear,
                  defaultWindow.endYear,
                  RuntimeBounds.policy
                )
              )
            ),
            queryText = question,
            operation = operation,
            metric = selectedMetric,
            researcherNames = names,
            graphWindow = window,
            topic = scope.topic,
            topK = topK.get,
            policyVersion = RuntimeBounds.policy,
            schemaVersion = SchemaVersions.QueryPlan.current
          )
          if QueryPlan.validate(query).nonEmpty then
            RuntimeBounds.invalid("invalid typed query plan")
          else Right(CollaborationPlan(query, scope, windows.drop(1).headOption, index))

  private def cleanName(value: String): String =
    modifiers.replaceFirstIn(value.strip(), "").strip().stripSuffix(".").strip()

  private def requiresRanking(op: QueryOperation, text: String): Boolean =
    op == QueryOperation.BridgeAnalysis && Vector("top", "rank", "most", "highest")
      .exists(text.contains)

  private def classify(text: String, windows: Int): QueryOperation =
    import QueryOperation.*
    if text.contains("shortest") || text.contains("connection path") then ShortestPath
    else if text.contains("direct collabor") || text.contains("coauthored with") ||
      text.startsWith("coauthors for")
    then DirectCollaboration
    else if Vector("trend", "over time", "temporal").exists(text.contains) then TemporalTrend
    else if text.contains("bridge") then BridgeAnalysis
    else if text.contains("community") || text.contains("communities") then CommunityMembership
    else if text.startsWith("top ") || text.contains("rank") ||
      text.contains("most distinct coauthors") || text.contains("most publications")
    then RankResearchers
    else if text.contains("team size") || text.contains("largest team") ||
      text.contains("maximum coauthor")
    then TeamSizeStatistics
    else if Vector("semantic", "abstract", "papers about", "topic description", "describe")
        .exists(text.contains)
    then EvidenceLookup
    else if windows > 1 then TemporalTrend
    else ResearcherProfile

  private def metric(text: String, operation: QueryOperation): Option[CollaborationMetric] =
    import CollaborationMetric.*
    if text.contains("component") then Some(Component)
    else if text.contains("average team") || text.contains("average coauthor") then
      Some(AverageCoauthorsPerPaper)
    else if text.contains("team size") || text.contains("largest team") ||
      text.contains("maximum coauthor")
    then Some(MaxCoauthorsOnPaper)
    else if text.contains("total coauthor") then Some(TotalCoauthorOccurrences)
    else if text.contains("weighted") || text.contains("strongest repeated") then
      Some(WeightedDegree)
    else if text.contains("publication count") || text.contains("most publications") then
      Some(PublicationCount)
    else if text.contains("coreness") then Some(Coreness)
    else if operation == QueryOperation.BridgeAnalysis then Some(BridgeScore)
    else if operation == QueryOperation.CommunityMembership then Some(Community)
    else if operation == QueryOperation.RankResearchers || operation == QueryOperation.TemporalTrend
    then Some(DistinctCoauthors)
    else None

  private def semantic(
      text: String,
      operation: QueryOperation,
      scope: RuntimeScope
  ): Option[VectorIndex] =
    if operation != QueryOperation.EvidenceLookup && !text.contains("semantic") then None
    else if text.contains("abstract") || text.contains("papers about") then
      Some(VectorIndex.PaperAbstract)
    else if text.contains("community") then Some(VectorIndex.CollaborationCommunity)
    else if text.contains("path") then Some(VectorIndex.CollaborationPath)
    else if text.contains("topic") || text.contains("institution") || scope.topic.nonEmpty ||
      scope.institution.nonEmpty
    then Some(VectorIndex.TopicInstitutionSummary)
    else Some(VectorIndex.ResearcherProfile)

final case class IdentityCandidate(
    researcherId: String,
    displayName: String,
    orcid: Option[String],
    affiliations: Vector[String],
    sourceRecordId: String,
    confidence: Double,
    directCoauthorIds: Vector[String] = Vector.empty
)

private[rag] final case class IdentitySelection(
    people: Vector[CanonicalResearcher],
    candidates: Vector[IdentityCandidate],
    abstention: Option[String]
)

private[rag] object ResearcherResolver:
  def identify(names: Vector[String], directory: Vector[CanonicalResearcher]): IdentitySelection =
    val matches = names.map { name =>
      val normalized = RuntimeBounds.normalize(name)
      directory
        .filter { person =>
          person.researcherId == name || person.orcid.contains(name) ||
          (person.displayName +: person.nameVariants)
            .exists(n => RuntimeBounds.normalize(n) == normalized)
        }
        .sortBy(_.researcherId)
    }
    val candidates = matches.flatten.distinctBy(_.researcherId).take(10).map { person =>
      IdentityCandidate(
        person.researcherId,
        RuntimeBounds.safeLabel(person.displayName),
        person.orcid,
        person.institutionIds.sorted.take(8),
        person.provenance.sourceRecordId,
        person.confidence
      )
    }
    val issue =
      if matches.exists(_.isEmpty) then Some("A researcher name had no verified exact match.")
      else if matches.exists(_.size > 1) then Some("A researcher name had multiple exact matches.")
      else if matches.exists(_.head.confidence < 0.75) then
        Some("A researcher match had low stored confidence.")
      else if matches.flatten.map(_.researcherId).distinct.size != names.size then
        Some("The requested names resolve to the same researcher.")
      else None
    IdentitySelection(if issue.isEmpty then matches.flatten else Vector.empty, candidates, issue)

trait RuntimeSemantic:
  def search(
      index: VectorIndex,
      question: String,
      limit: Int,
      filters: Map[VectorFilterField, String]
  ): StorageResult[Vector[SemanticHit]]
