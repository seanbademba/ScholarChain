package io.scholarchain.rag

import io.scholarchain.core.*
import io.scholarchain.storage.*

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import scala.util.Try

final case class CollaborationRequest(
    queryId: String,
    attemptId: String,
    question: String,
    createdAt: String
)

final case class CollaborationResult(
    plan: CollaborationPlan,
    candidates: Vector[IdentityCandidate],
    evidence: EvidenceBundle,
    answer: AnswerResponse
)

object RuntimeAuditKeys:
  val bundleKeyVersion = 2

  /** Bundle IDs remain stable across attempts, while each attempt retains its own evidence. */
  def evidenceBundle(bundleId: String, attemptId: String): TableKey =
    TableKey(bundleId, s"attempt#$attemptId")

private[rag] enum WorkflowStage(val wire: String):
  case Plan extends WorkflowStage("QUERY_PLAN")
  case Identity extends WorkflowStage("IDENTITY_RESOLUTION")
  case Metrics extends WorkflowStage("METRIC_RETRIEVAL")
  case Direct extends WorkflowStage("DIRECT_COLLABORATION")
  case Path extends WorkflowStage("SHORTEST_PATH")
  case Temporal extends WorkflowStage("TEMPORAL_COMPARISON")
  case Community extends WorkflowStage("COMMUNITY_RETRIEVAL")
  case Semantic extends WorkflowStage("SEMANTIC_RETRIEVAL")
  case Bundle extends WorkflowStage("EVIDENCE_BUNDLE")
  case Synthesis extends WorkflowStage("SYNTHESIS")
  case Verification extends WorkflowStage("CLAIM_VERIFICATION")
  case Audit extends WorkflowStage("AUDIT")

/** Phase 9 query execution for one verified graph snapshot. Service transport is a separate
  * concern.
  */
final class CollaborationWorkflow(
    snapshot: RuntimeSnapshot,
    graph: RuntimeGraphRead,
    semantic: Option[RuntimeSemantic],
    model: CollaborationSynthesizer,
    persistence: OperationalLoader
):
  private val evidence = new CollaborationEvidence(snapshot, graph, semantic)
  private val identifier = "[A-Za-z0-9][A-Za-z0-9._:-]{0,127}".r
  private val modelIdentifier = "[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,255}".r
  private val maxBundleBytes = 192 * 1024

  def run(request: CollaborationRequest): StorageResult[CollaborationResult] =
    val started = System.nanoTime()
    if !identifier.matches(request.queryId) || !identifier.matches(request.attemptId) ||
      request.createdAt.length > 64 || Try(Instant.parse(request.createdAt)).isFailure ||
      !modelIdentifier.matches(model.modelId)
    then RuntimeBounds.invalid("invalid runtime request identity, model, or timestamp")
    else
      val stages = Vector.newBuilder[WorkflowStage]
      def record(stage: WorkflowStage): Unit =
        stages.addOne(stage)
        ()
      for
        _ <- validateSnapshot()
        plan <- {
          record(WorkflowStage.Plan)
          CollaborationPlanner.parse(request.question, snapshot.window)
        }
        selection = {
          record(WorkflowStage.Identity)
          ResearcherResolver.identify(plan.query.researcherNames, snapshot.researchers)
        }
        effectivePlan = plan.copy(query =
          plan.query.copy(researcherIds = selection.people.map(_.researcherId))
        )
        retrieved = selection.abstention.orElse(scopeIssue(effectivePlan)) match
          case Some(reason) => RetrievedFacts(missing = Some(reason))
          case None =>
            evidence.lookup(effectivePlan, selection.people, record) match
              case Right(found) => found
              case Left(_) =>
                RetrievedFacts(missing = Some("The bounded evidence lookup could not be verified."))
        facts =
          if retrieved.facts.isEmpty then Vector.empty
          else (retrieved.facts ++ evidence.identityFacts(selection.people)).distinctBy(_.id)
        result <- finish(
          request,
          effectivePlan,
          selection.candidates,
          retrieved,
          facts,
          stages.result(),
          started
        )
      yield result

  private def scopeIssue(plan: CollaborationPlan): Option[String] =
    val operation = plan.query.operation
    if operation == QueryOperation.EvidenceLookup then None
    else if !RuntimeBounds.scopeEquals(plan.scope, snapshot.scope) ||
      !RuntimeBounds.scopeEquals(plan.scope, RuntimeScope()) &&
      Set(QueryOperation.DirectCollaboration, QueryOperation.ShortestPath).contains(operation)
    then Some("Verified graph evidence is unavailable for the exact requested filter scope.")
    else None

  private def validateSnapshot(): StorageResult[Unit] =
    val people = snapshot.researchers
    val metrics = snapshot.metrics
    val communities = snapshot.communities
    val personIds = people.map(_.researcherId).toSet
    val metricKeys = metrics.map(r => (r.researcherId, r.windowStartYear, r.windowEndYear)).toSet
    val communityKeys = communities.map(r => (r.communityId, r.window)).toSet
    val mixedPolicies = metrics
      .groupBy(r => (r.windowStartYear, r.windowEndYear))
      .values
      .exists(rows => rows.map(_.policyVersion).distinct.size > 1)
    if !IdKinds.Run
        .isValid(snapshot.runId) || GraphWindow.validate("window", snapshot.window).nonEmpty ||
      people.size > 20000 || metrics.size > 100000 || communities.size > 20000 ||
      personIds.size != people.size || metricKeys.size != metrics.size || communityKeys.size != communities.size ||
      mixedPolicies ||
      people.exists(p =>
        CanonicalResearcher.validate(p).nonEmpty || p.nameVariants.size > 50 ||
          p.institutionIds.size > 50 || p.displayName.length > 512 || p.nameVariants.exists(
            _.length > 512
          )
      ) ||
      metrics.exists(r =>
        !personIds(r.researcherId) || r.provenance.runId != snapshot.runId ||
          ResearcherMetrics.validate(r).nonEmpty ||
          r.bridgeScore.nonEmpty && !r.bridgeMethod.contains("participation-coefficient")
      ) ||
      communities.exists(c =>
        c.communityId.isBlank || c.size < 1 || c.crossCommunityEdges < 0 ||
          c.neighborIds.size > 100 || GraphWindow.validate("communityWindow", c.window).nonEmpty ||
          c.provenance.runId != snapshot.runId
      )
    then RuntimeBounds.invalid("invalid or unbounded verified graph snapshot")
    else Right(())

  private def finish(
      request: CollaborationRequest,
      plan: CollaborationPlan,
      candidates: Vector[IdentityCandidate],
      retrieved: RetrievedFacts,
      verifiedFacts: Vector[CertifiedFact],
      retrievalStages: Vector[WorkflowStage],
      started: Long
  ): StorageResult[CollaborationResult] =
    val allItems = verifiedFacts.flatMap(_.evidence)
    val items = allItems.distinctBy(_.evidenceId).sortBy(_.evidenceId)
    val collision = allItems.distinct.size != items.size
    val tooLarge = items.size > RuntimeBounds.maxEvidence ||
      items.iterator.map(e => e.text.fold(0L)(_.getBytes(UTF_8).length.toLong)).sum > maxBundleBytes
    val usable = !collision && !tooLarge
    val chosenItems = if usable then items else Vector.empty
    val issue = if usable then retrieved.missing
    else Some("The evidence violated the bundle bounds or identity constraints.")
    val synthesis = if usable && verifiedFacts.nonEmpty then
      AnswerSynthesis.run(plan.query.operation, verifiedFacts, model)
    else VerifiedSynthesis()
    val stages = (retrievalStages :+ WorkflowStage.Bundle) ++
      Option.when(synthesis.attempts > 0)(WorkflowStage.Synthesis) ++
      Option.when(synthesis.verificationAttempted)(
        WorkflowStage.Verification
      ) :+ WorkflowStage.Audit
    val clarification = issue.orElse(synthesis.issue)
    val runs = (snapshot.runId +: chosenItems.map(_.provenance.runId)).distinct.sorted
    val enriched = candidateContext(candidates, chosenItems)
    for
      bundle <- EvidenceBundle
        .create(
          request.queryId,
          chosenItems,
          runs,
          plan.query.graphWindow,
          RuntimeBounds.policy,
          request.createdAt
        )
        .left
        .map(_ =>
          StorageFailure(FailureKind.Invalid, "collaboration-evidence", "invalid assembled bundle")
        )
      answer <- buildAnswer(request, bundle, synthesis.claims, clarification)
      _ <- persist(request, plan, bundle, answer, synthesis, stages, started)
    yield CollaborationResult(plan, enriched, bundle, answer)

  private def candidateContext(
      candidates: Vector[IdentityCandidate],
      items: Vector[EvidenceItem]
  ): Vector[IdentityCandidate] =
    val relations = items
      .filter(_.evidenceType == EvidenceType.CoauthorEdge)
      .flatMap(_.text)
      .flatMap { json =>
        Try {
          val row = ujson.read(json)
          (row("from").str, row("to").str)
        }.toOption
      }
    candidates.map { c =>
      val neighbors = relations.collect {
        case (from, to) if from == c.researcherId => to
        case (from, to) if to == c.researcherId => from
      }
      c.copy(directCoauthorIds = neighbors.distinct.sorted.take(8))
    }

  private def buildAnswer(
      request: CollaborationRequest,
      bundle: EvidenceBundle,
      claims: Vector[AnswerClaim],
      problem: Option[String]
  ): StorageResult[AnswerResponse] =
    val issue = if claims.nonEmpty then problem
    else problem.orElse(Some("There is insufficient verified evidence to answer this question."))
    val rendered = if claims.nonEmpty then
      claims.map(c => c.text + " [" + c.evidenceIds.mkString(", ") + "]").mkString("\n") + issue
        .fold("")("\n" + _)
    else "I cannot give a verified answer. " + issue.get
    val answer = AnswerResponse(
      "answer-v1-" + SemanticText.hash(
        ujson.write(
          ujson.Arr(
            request.queryId,
            bundle.bundleId,
            rendered,
            model.modelId,
            AnswerSynthesis.version
          )
        )
      ),
      request.queryId,
      rendered,
      claims,
      bundle.bundleId,
      issue,
      model.modelId,
      AnswerSynthesis.version,
      request.createdAt,
      SchemaVersions.AnswerResponse.current
    )
    if AnswerResponse
        .validate(answer)
        .nonEmpty || AnswerResponse.validateAgainst(answer, bundle).nonEmpty
    then RuntimeBounds.invalid("answer violated the claim and evidence contract")
    else Right(answer)

  private def persist(
      request: CollaborationRequest,
      plan: CollaborationPlan,
      bundle: EvidenceBundle,
      answer: AnswerResponse,
      synthesis: VerifiedSynthesis,
      stages: Vector[WorkflowStage],
      started: Long
  ): StorageResult[Unit] =
    val exact = plan.query
    def window(value: Option[GraphWindow]): ujson.Value =
      value.fold[ujson.Value](ujson.Null)(w => ujson.Arr(w.startYear, w.endYear))
    def hashValue(opt: Option[String]): ujson.Value =
      opt.fold[ujson.Value](ujson.Null)(raw => ujson.Str(SemanticText.hash(raw)))
    val storedPlan = ujson.Obj(
      "id" -> exact.planId,
      "schemaVersion" -> exact.schemaVersion,
      "operation" -> exact.operation.wire,
      "metric" -> exact.metric.fold[ujson.Value](ujson.Null)(m => ujson.Str(m.wire)),
      "window" -> window(exact.graphWindow),
      "comparisonWindow" -> window(plan.comparisonWindow),
      "policyVersion" -> exact.policyVersion,
      "topK" -> exact.topK,
      "semanticIndex" -> plan.semanticIndex.fold[ujson.Value](ujson.Null)(i =>
        ujson.Str(i.indexName)
      ),
      "topicHash" -> hashValue(plan.scope.topic),
      "venueHash" -> hashValue(plan.scope.venue),
      "institutionHash" -> hashValue(plan.scope.institution)
    )
    val verification = synthesis.decisions.map(entry =>
      ujson.Obj("claimId" -> entry.claimId, "status" -> entry.status.wire)
    )
    val elapsed = math.max(0L, (System.nanoTime() - started) / 1000000L)
    val audit = ujson.Obj(
      "schemaVersion" -> 1,
      "queryHash" -> SemanticText.hash(request.question),
      "plan" -> storedPlan,
      "stages" -> ujson.Arr.from(stages.map(_.wire)),
      "resolvedResearcherIds" -> ujson.Arr.from(exact.researcherIds),
      "graphRunId" -> snapshot.runId,
      "bundleId" -> bundle.bundleId,
      "bundleKeyVersion" -> RuntimeAuditKeys.bundleKeyVersion,
      "evidenceIds" -> ujson.Arr.from(bundle.items.map(_.evidenceId)),
      "metricVersions" -> ujson.Arr.from(
        snapshot.metrics.iterator
          .filter(r =>
            exact.graphWindow.contains(GraphWindow(r.windowStartYear, r.windowEndYear)) ||
              plan.comparisonWindow.contains(GraphWindow(r.windowStartYear, r.windowEndYear))
          )
          .map(_.policyVersion)
          .toSet
          .toVector
          .sorted
          .take(20)
      ),
      "modelId" -> answer.modelId,
      "promptVersion" -> answer.promptVersion,
      "inputTokens" -> synthesis.inputTokens.fold[ujson.Value](ujson.Null)(v =>
        ujson.Num(v.toDouble)
      ),
      "outputTokens" -> synthesis.outputTokens.fold[ujson.Value](ujson.Null)(v =>
        ujson.Num(v.toDouble)
      ),
      "synthesisAttempts" -> synthesis.attempts,
      "latencyMillis" -> ujson.Num(elapsed.toDouble),
      "verification" -> ujson.Arr.from(verification),
      "outcome" -> (if answer.claims.isEmpty then "abstained" else "verified"),
      "answerHash" -> SemanticText.hash(Codec.write(answer))
    )
    for
      _ <- persistence.put(
        OperationalTable.EvidenceBundle,
        OperationalRecord(
          RuntimeAuditKeys.evidenceBundle(bundle.bundleId, request.attemptId),
          Codec.write(bundle)
        )
      )
      _ <- persistence.put(
        OperationalTable.QuerySession,
        OperationalRecord(
          TableKey.querySession(request.queryId, "runtime-v1-" + request.attemptId),
          ujson.write(audit)
        )
      )
    yield ()
