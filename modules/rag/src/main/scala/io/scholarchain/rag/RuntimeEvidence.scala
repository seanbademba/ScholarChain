package io.scholarchain.rag

import io.scholarchain.core.*
import io.scholarchain.storage.*

private[rag] final case class CertifiedFact(text: String, evidence: Vector[EvidenceItem]):
  val evidenceIds: Vector[String] = evidence.map(_.evidenceId).distinct.sorted
  val id: String = "fact-v1-" + SemanticText.hash(
    ujson.write(ujson.Arr(text, ujson.Arr.from(evidenceIds)))
  )

private[rag] final case class RetrievedFacts(
    facts: Vector[CertifiedFact] = Vector.empty,
    missing: Option[String] = None
)

private[rag] final class CollaborationEvidence(
    snapshot: RuntimeSnapshot,
    graph: RuntimeGraphRead,
    semantic: Option[RuntimeSemantic]
):
  import CollaborationMetric.*
  import QueryOperation.*

  private val directory = snapshot.researchers.map(p => p.researcherId -> p).toMap

  def lookup(
      plan: CollaborationPlan,
      people: Vector[CanonicalResearcher],
      record: WorkflowStage => Unit
  ): StorageResult[RetrievedFacts] =
    val query = plan.query
    val window = query.graphWindow.getOrElse(snapshot.window)
    val records = snapshot.metrics.filter(inWindow(_, window))
    val ids = people.map(_.researcherId)
    def traced(stage: WorkflowStage)(lookupResult: => StorageResult[RetrievedFacts]) =
      record(stage)
      lookupResult
    val result = query.operation match
      case RankResearchers =>
        traced(WorkflowStage.Metrics)(ranking(records, query.metric, query.topK))
      case BridgeAnalysis if ids.isEmpty =>
        traced(WorkflowStage.Metrics)(ranking(records, Some(BridgeScore), query.topK))
      case DirectCollaboration => traced(WorkflowStage.Direct)(direct(ids, window, query.topK))
      case ShortestPath => traced(WorkflowStage.Path)(shortest(ids, window))
      case TemporalTrend =>
        traced(WorkflowStage.Temporal)(temporal(records, ids, plan.comparisonWindow, query.metric))
      case EvidenceLookup => Right(RetrievedFacts())
      case CommunityMembership =>
        traced(WorkflowStage.Community)(metrics(records, ids, query.metric, true))
      case _ => traced(WorkflowStage.Metrics)(metrics(records, ids, query.metric, false))
    result.flatMap { exact =>
      val allowSemantic = query.operation == EvidenceLookup || exact.facts.nonEmpty
      if !allowSemantic || plan.semanticIndex.isEmpty then Right(exact)
      else
        semanticFacts(plan, ids, record) match
          case Right(rows) if rows.nonEmpty => Right(exact.copy(facts = exact.facts ++ rows))
          case _ =>
            Right(
              exact.copy(missing =
                exact.missing.orElse(
                  Some("Verified semantic context was unavailable for the requested scope.")
                )
              )
            )
    }

  def identityFacts(people: Vector[CanonicalResearcher]): Vector[CertifiedFact] =
    people.map { p =>
      val name = label(p.researcherId)
      val details = ujson.Obj(
        "researcherId" -> p.researcherId,
        "orcid" -> p.orcid.getOrElse(""),
        "institutionIds" -> ujson.Arr.from(p.institutionIds.sorted.take(8)),
        "confidence" -> p.confidence
      )
      CertifiedFact(
        s"$name was matched to canonical researcher ${p.researcherId} with stored confidence ${p.confidence}.",
        Vector(item(EvidenceType.IdentityMatch, p.researcherId, p.provenance, ujson.write(details)))
      )
    }

  private def ranking(
      records: Vector[ResearcherMetrics],
      requested: Option[CollaborationMetric],
      limit: Int
  ): StorageResult[RetrievedFacts] =
    val metric = requested.getOrElse(DistinctCoauthors)
    val rows = records
      .flatMap(r => number(r, metric).map(n => (r, n)))
      .sortBy { case (record, n) => (-n, record.researcherId) }
      .take(limit)
    if rows.isEmpty then
      missing("No bounded ranking is available for the requested metric and window.")
    else
      collect(rows.zipWithIndex) { case ((record, _), rank) =>
        metricFact(record, metric, Some(rank + 1))
      }.map(RetrievedFacts(_))

  private def metrics(
      records: Vector[ResearcherMetrics],
      ids: Vector[String],
      requested: Option[CollaborationMetric],
      community: Boolean
  ): StorageResult[RetrievedFacts] =
    val selected = ids.flatMap(id => records.find(_.researcherId == id))
    if ids.isEmpty || selected.size != ids.size then
      missing("A verified researcher metric is unavailable for the selected window.")
    else if community then
      val facts = selected.flatMap(r => communityFact(r))
      val partial = Option.when(facts.size != selected.size)(
        "Community summary data is missing for at least one researcher."
      )
      Right(RetrievedFacts(facts, partial))
    else
      val requestedMetrics = requested.toVector match
        case Vector() =>
          Vector(
            PublicationCount,
            DistinctCoauthors,
            TotalCoauthorOccurrences,
            AverageCoauthorsPerPaper,
            MaxCoauthorsOnPaper,
            WeightedDegree,
            Component,
            Community,
            BridgeScore,
            Coreness
          )
        case selected => selected
      val pairs = for
        record <- selected
        metric <- requestedMetrics if hasMetric(record, metric)
      yield (record, metric)
      val partial = Option.when(pairs.size != selected.size * requestedMetrics.size)(
        "Some requested metrics are absent from the verified snapshot."
      )
      collect(pairs) { case (r, m) => metricFact(r, m) }
        .map(facts => RetrievedFacts(facts, partial))

  private def temporal(
      records: Vector[ResearcherMetrics],
      ids: Vector[String],
      comparison: Option[GraphWindow],
      metric: Option[CollaborationMetric]
  ): StorageResult[RetrievedFacts] =
    val selectedMetric = metric.getOrElse(DistinctCoauthors)
    val pair = for
      id <- ids.headOption if ids.size == 1
      other <- comparison
      first <- records.find(_.researcherId == id)
      second <- snapshot.metrics.find(r => r.researcherId == id && inWindow(r, other))
      if first.policyVersion == second.policyVersion && hasMetric(first, selectedMetric) &&
        hasMetric(second, selectedMetric)
    yield (first, second)
    pair match
      case Some((first, second)) =>
        for
          previous <- metricFact(first, selectedMetric)
          later <- metricFact(second, selectedMetric)
        yield RetrievedFacts(Vector(previous, later))
      case None =>
        missing("Two compatible stored metric windows are required for a temporal comparison.")

  private def communityFact(record: ResearcherMetrics): Option[CertifiedFact] =
    val window = GraphWindow(record.windowStartYear, record.windowEndYear)
    snapshot.communities
      .find(c => record.communityId.contains(c.communityId) && c.window == window)
      .map { c =>
        val name = label(record.researcherId)
        val bridge = for
          n <- record.bridgeScore
          method <- record.bridgeMethod
        yield s" Its stored bridge score is $n using ${RuntimeBounds.safeLabel(method)}."
        val neighbors =
          if c.neighborIds.isEmpty then ""
          else
            s" Recorded neighboring communities: ${c.neighborIds.take(8).map(RuntimeBounds.safeLabel).mkString(", ")}."
        val text =
          s"$name is in community ${RuntimeBounds.safeLabel(c.communityId)} for ${years(window)}. " +
            s"The stored community size is ${c.size} with ${c.crossCommunityEdges} cross-community edges." +
            bridge.getOrElse("") + neighbors +
            " Direct collaboration degree and bridge importance are different measures."
        val context = ujson.Obj(
          "id" -> c.communityId,
          "size" -> c.size,
          "crossCommunityEdges" -> c.crossCommunityEdges,
          "neighbors" -> ujson.Arr.from(c.neighborIds.take(8)),
          "window" -> years(window)
        )
        CertifiedFact(
          text,
          Vector(
            metricItem(record),
            item(
              EvidenceType.ResearcherMetric,
              c.communityId + years(window),
              c.provenance,
              ujson.write(context)
            )
          )
        )
      }

  private def direct(
      ids: Vector[String],
      window: GraphWindow,
      limit: Int
  ): StorageResult[RetrievedFacts] =
    ids match
      case Vector(origin, target) =>
        graph.shortestPath(origin, target, window, 1).flatMap {
          case None => missing("No direct collaboration was verified for the requested pair.")
          case Some(Vector(hop))
              if hop.from == origin && hop.to == target && validHop(hop, window) =>
            directFacts(Vector(hop), window)
          case _ => RuntimeBounds.invalid("invalid direct pair result")
        }
      case Vector(origin) =>
        graph.coauthors(origin, window, limit).flatMap { hops =>
          if hops.size > limit || hops.map(_.edgeId).distinct.size != hops.size ||
            hops.exists(h => h.from != origin || !validHop(h, window))
          then RuntimeBounds.invalid("invalid direct collaborator result")
          else if hops.isEmpty then
            missing("No direct collaboration was verified in the bounded result.")
          else directFacts(hops, window)
        }
      case _ => missing("A verified researcher identity is required for direct collaboration.")

  private def directFacts(
      hops: Vector[RuntimeHop],
      window: GraphWindow
  ): StorageResult[RetrievedFacts] =
    collect(hops) { hop =>
      workItems(hop.workIds).map { support =>
        val text =
          s"Direct collaboration in ${years(window)}: ${describeHop(hop)}." + describeWorks(support)
        CertifiedFact(text, hopItem(hop) +: support)
      }
    }.map(RetrievedFacts(_))

  private def shortest(ids: Vector[String], window: GraphWindow): StorageResult[RetrievedFacts] =
    ids match
      case Vector(from, to) =>
        graph.shortestPath(from, to, window, RuntimeBounds.maxHops).flatMap {
          case None =>
            missing(
              s"No path was verified within ${RuntimeBounds.maxHops} hops in ${years(window)}."
            )
          case Some(hops) =>
            if hops.isEmpty || hops.size > RuntimeBounds.maxHops ||
              hops.head.from != from || hops.last.to != to ||
              hops.exists(h => !validHop(h, window)) ||
              hops.zip(hops.drop(1)).exists { case (first, second) => first.to != second.from }
            then RuntimeBounds.invalid("invalid bounded graph path")
            else
              val route = from +: hops.map(_.to)
              if route.distinct.size != route.size then
                RuntimeBounds.invalid("non-simple path result")
              else
                workItems(hops.flatMap(_.workIds).distinct).map { works =>
                  val graphEvidence = hops.map(hopItem)
                  val description = s"Verified shortest coauthorship path in ${years(window)} within the " +
                    s"${RuntimeBounds.maxHops}-hop search bound: ${route.map(label).mkString(" → ")} " +
                    s"(${hops.size} hops). ${hops.map(describeHop).mkString(". ")}." + describeWorks(
                      works
                    )
                  val provenance = hops.head.provenance
                  val pathId = SemanticText.hash(ujson.write(ujson.Arr.from(hops.map(_.edgeId))))
                  val path = item(
                    EvidenceType.GraphPath,
                    pathId,
                    provenance,
                    ujson.write(ujson.Arr.from(graphEvidence.map(_.evidenceId))),
                    graphPath = Some(route)
                  )
                  RetrievedFacts(
                    Vector(CertifiedFact(description, Vector(path) ++ graphEvidence ++ works))
                  )
                }
        }
      case _ => missing("Two distinct verified researchers are required for a bounded path.")

  private def metricFact(
      r: ResearcherMetrics,
      metric: CollaborationMetric,
      rank: Option[Int] = None
  ): StorageResult[CertifiedFact] =
    val value = metric match
      case Component => r.componentId
      case Community => r.communityId.getOrElse("")
      case _ => number(r, metric).map(_.bigDecimal.stripTrailingZeros.toPlainString).getOrElse("")
    val prefix = rank.fold("")(n => s"Rank $n: ")
    val meaning = metric match
      case DistinctCoauthors => " (collaboration breadth)"
      case TotalCoauthorOccurrences | WeightedDegree => " (collaboration intensity)"
      case MaxCoauthorsOnPaper | AverageCoauthorsPerPaper => " (team size)"
      case BridgeScore => r.bridgeMethod.fold("")(m => s" using ${RuntimeBounds.safeLabel(m)}")
      case _ => ""
    val window = years(GraphWindow(r.windowStartYear, r.windowEndYear))
    val name = label(r.researcherId)
    val field = metric.wire.replace('_', ' ')
    val safeValue = RuntimeBounds.safeLabel(value)
    val statement =
      s"$prefix$name has $field $safeValue$meaning in $window (metric policy ${RuntimeBounds.safeLabel(r.policyVersion)})."
    val refs =
      if metric == MaxCoauthorsOnPaper then r.maxTeamWorkIds.distinct.take(8) else Vector.empty
    if value.isEmpty then RuntimeBounds.invalid("unavailable metric")
    else if metric == MaxCoauthorsOnPaper && r.maximumCoauthorsOnOnePaper > 0 && refs.isEmpty then
      RuntimeBounds.invalid("maximum team metric is missing work evidence")
    else
      workItems(refs).map { supports =>
        CertifiedFact(statement + describeWorks(supports), metricItem(r) +: supports)
      }

  private def number(r: ResearcherMetrics, metric: CollaborationMetric): Option[BigDecimal] =
    metric match
      case PublicationCount => Some(BigDecimal(r.publicationCount))
      case DistinctCoauthors => Some(BigDecimal(r.distinctCoauthorCount))
      case TotalCoauthorOccurrences => Some(BigDecimal(r.totalCoauthorOccurrences))
      case AverageCoauthorsPerPaper => Some(BigDecimal(r.averageCoauthorsPerPaper))
      case MaxCoauthorsOnPaper => Some(BigDecimal(r.maximumCoauthorsOnOnePaper))
      case WeightedDegree => Some(BigDecimal(r.weightedDegree))
      case BridgeScore => r.bridgeScore.filter(_ => r.bridgeMethod.nonEmpty).map(n => BigDecimal(n))
      case Coreness => r.coreness.map(n => BigDecimal(n))
      case _ => None

  private def hasMetric(r: ResearcherMetrics, metric: CollaborationMetric): Boolean =
    metric == Component || metric == Community && r.communityId.nonEmpty || number(
      r,
      metric
    ).nonEmpty

  private def metricItem(r: ResearcherMetrics): EvidenceItem =
    val key =
      ujson.write(ujson.Arr(r.researcherId, r.windowStartYear, r.windowEndYear, r.policyVersion))
    item(EvidenceType.ResearcherMetric, key, r.provenance, Codec.write(r))

  private def describeHop(hop: RuntimeHop): String =
    val noun = if hop.jointPublicationCount == 1 then "publication" else "publications"
    s"${label(hop.from)} to ${label(hop.to)} has ${hop.jointPublicationCount} joint $noun " +
      s"(${hop.firstYear}–${hop.lastYear}), supported by work IDs ${hop.workIds.mkString(", ")}"

  private def describeWorks(works: Vector[EvidenceItem]): String =
    if works.isEmpty then ""
    else
      " Supporting publications: " + works
        .take(3)
        .map { work =>
          "«" + work.text.getOrElse("") + "» [" + work.workId.getOrElse("") + "]"
        }
        .mkString(", ") + "."

  private def validHop(hop: RuntimeHop, window: GraphWindow): Boolean =
    IdKinds.GraphEdge.isValid(hop.edgeId) && directory.contains(hop.from) && directory.contains(
      hop.to
    ) &&
      hop.from != hop.to && hop.window == window && hop.jointPublicationCount >= 1 &&
      hop.firstYear >= window.startYear && hop.lastYear <= window.endYear &&
      hop.firstYear <= hop.lastYear && hop.workIds.nonEmpty && hop.workIds.size <= 8 &&
      hop.workIds.distinct == hop.workIds && hop.workIds.size <= hop.jointPublicationCount &&
      hop.workIds.forall(IdKinds.Work.isValid) && validProvenance(hop.provenance) &&
      hop.provenance.runId == snapshot.runId

  private def hopItem(hop: RuntimeHop): EvidenceItem =
    val value = ujson.Obj(
      "from" -> hop.from,
      "to" -> hop.to,
      "edgeId" -> hop.edgeId,
      "jointPublicationCount" -> hop.jointPublicationCount.toString,
      "firstYear" -> hop.firstYear,
      "lastYear" -> hop.lastYear,
      "windowStartYear" -> hop.window.startYear,
      "windowEndYear" -> hop.window.endYear,
      "workIds" -> ujson.Arr.from(hop.workIds)
    )
    item(EvidenceType.CoauthorEdge, hop.edgeId, hop.provenance, ujson.write(value))

  private def workItems(ids: Vector[String]): StorageResult[Vector[EvidenceItem]] =
    if ids.isEmpty then Right(Vector.empty)
    else
      graph.works(ids).flatMap { works =>
        val byId = works.map(w => w.workId -> w).toMap
        if ids.size > 40 || works.size != ids.size || byId.keySet != ids.toSet ||
          works.exists(w =>
            !IdKinds.Work.isValid(w.workId) || w.title.isBlank ||
              w.title.length > 512 || !validProvenance(w.provenance) ||
              w.provenance.runId != snapshot.runId
          )
        then RuntimeBounds.invalid("supporting publication evidence could not be verified")
        else
          Right(ids.map { id =>
            val work = byId(id)
            item(
              EvidenceType.WorkRecord,
              id,
              work.provenance,
              RuntimeBounds.safeLabel(work.title),
              Some(id)
            )
          })
      }

  private def semanticFacts(
      plan: CollaborationPlan,
      ids: Vector[String],
      record: WorkflowStage => Unit
  ): StorageResult[Vector[CertifiedFact]] =
    val sourceFilters =
      Option.when(ids.size == 1)(ids.head).map(VectorFilterField.Researcher -> _).toMap
    val scopeFilters = plan.scope.topic.map(VectorFilterField.Topic -> _) ++
      plan.scope.institution.map(VectorFilterField.Institution -> _)
    val windowFilters = plan.query.graphWindow.toVector.flatMap(w =>
      Vector(
        VectorFilterField.StartYear -> w.startYear.toString,
        VectorFilterField.EndYear -> w.endYear.toString
      )
    )
    val filters = sourceFilters ++ scopeFilters ++ windowFilters
    if plan.scope.venue.nonEmpty || plan.comparisonWindow.nonEmpty then Right(Vector.empty)
    else
      (semantic, plan.semanticIndex) match
        case (Some(context), Some(index)) =>
          record(WorkflowStage.Semantic)
          context
            .search(index, plan.query.queryText, math.min(3, plan.query.topK), filters)
            .flatMap { hits =>
              if hits.size > 3 || hits.map(_.key).distinct.size != hits.size then
                RuntimeBounds.invalid("invalid semantic result count")
              else
                collect(hits) { hit =>
                  val meta = hit.metadata
                  val ref = hit.context.references.headOption
                  if meta.documentType != index.documentType || hit.context.kind != index.documentType ||
                    !hit.distance.isFinite || !ref.exists(_.dataset == meta.source) ||
                    hit.context.excerpt.length > 8192 || hit.context.schemaVersion != 1 ||
                    VectorMetadata.parse(meta.fields).isLeft || hit.key != Embedding(
                      meta,
                      Vector.empty
                    ).key ||
                    filters.exists((field, value) => !meta.fields.get(field.field).contains(value))
                  then RuntimeBounds.invalid("invalid descriptive context")
                  else
                    val primary = ref.get
                    val provenance = Provenance(
                      primary.dataset,
                      primary.recordId,
                      primary.snapshot,
                      meta.runId,
                      meta.modelVersion,
                      SchemaVersions.EvidenceItem.current
                    )
                    val descriptive = item(
                      EvidenceType.TextChunk,
                      hit.key,
                      provenance,
                      upickle.default.write(hit.context),
                      explicitUri = Some("s3-object:" + meta.textKey.value),
                      score = hit.distance
                    )
                    val title = RuntimeBounds.safeLabel(hit.context.title)
                    Right(
                      CertifiedFact(
                        s"Descriptive source context «$title» was retrieved. Its excerpt is available in the evidence and does not establish graph facts.",
                        Vector(descriptive)
                      )
                    )
                }
            }
        case _ => Right(Vector.empty)

  private def item(
      kind: EvidenceType,
      recordKey: String,
      provenance: Provenance,
      text: String,
      workId: Option[String] = None,
      graphPath: Option[Vector[String]] = None,
      explicitUri: Option[String] = None,
      score: Double = 1.0
  ): EvidenceItem =
    val uri = explicitUri.getOrElse {
      val key = ujson.write(
        ujson.Arr(
          recordKey,
          provenance.runId,
          provenance.sourceRecordId,
          provenance.sourceSnapshot,
          provenance.codeVersion
        )
      )
      s"urn:scholarchain:${kind.wire}:${SemanticText.hash(key)}"
    }
    val id = EvidenceId
      .of(kind, workId, uri, None, graphPath)
      .fold(
        _ => throw new IllegalStateException("invalid derived evidence identity"),
        identity
      )
    EvidenceItem(
      id,
      kind,
      workId,
      uri,
      None,
      graphPath,
      score,
      Some(text),
      provenance.copy(schemaVersion = SchemaVersions.EvidenceItem.current)
    )

  private def label(id: String): String =
    directory
      .get(id)
      .map(p => RuntimeBounds.safeLabel(p.displayName) + " [" + id + "]")
      .getOrElse(id)

  private def validProvenance(value: Provenance): Boolean =
    IdKinds.Run.isValid(
      value.runId
    ) && value.sourceDataset.nonEmpty && value.sourceRecordId.nonEmpty &&
      value.sourceSnapshot.nonEmpty && value.codeVersion.nonEmpty && value.schemaVersion > 0

  private def inWindow(r: ResearcherMetrics, window: GraphWindow): Boolean =
    r.windowStartYear == window.startYear && r.windowEndYear == window.endYear

  private def years(window: GraphWindow): String = s"${window.startYear}–${window.endYear}"

  private def missing(message: String): StorageResult[RetrievedFacts] =
    Right(RetrievedFacts(missing = Some(message)))

  private def collect[A, B](values: Vector[A])(f: A => StorageResult[B]): StorageResult[Vector[B]] =
    values.foldLeft[StorageResult[Vector[B]]](Right(Vector.empty)) { (acc, next) =>
      acc.flatMap(all => f(next).map(all :+ _))
    }
