package io.scholarchain.er

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*
import io.scholarchain.core.ScholarJson.*

/** Versions and reason codes of the adjudication port.
  *
  *   - [[PromptSchemaVersion]] versions the request and response schema (and the prompt a real
  *     adapter would send). Change it whenever [[AdjudicationRequest]] or [[AdjudicationResponse]]
  *     change shape or meaning.
  *   - [[OfflineModelVersion]] is the version label of the shipped offline adjudicator. It always
  *     abstains. It is NOT a language model and calls nothing.
  *
  * Both are recorded on every decision that used the port (`modelVersion` and a `rulesFired`
  * entry), so a decision can be traced to the schema it was adjudicated under.
  */
object AdjudicationSchema:
  /** Prompt and schema version of the adjudication contract. */
  val PromptSchemaVersion = "er-adjudication/v1"

  /** Version label of the offline, always-abstaining adjudicator. */
  val OfflineModelVersion = "offline-abstain/v1"

  val Accept = "accept"
  val Reject = "reject"
  val Abstain = "abstain"
  val Outcomes: Vector[String] = Vector(Accept, Reject, Abstain)

  val ReasonAbstained = "llm_abstained"
  val ReasonUnavailable = "llm_unavailable"
  val ReasonInvalid = "llm_invalid_response"
  val ReasonLowConfidence = "llm_low_confidence"

/** What an adjudicator sees about one unresolved pair: the two IDs and the computed evidence. It
  * carries no source text and no secrets. `inputHash` identifies the evidence for caching.
  */
final case class AdjudicationRequest(
    requestId: String,
    promptSchemaVersion: String,
    policyVersion: String,
    kind: String,
    sourceId: String,
    targetId: String,
    features: SortedMap[String, Double],
    reasonCodes: Vector[String],
    allowedOutcomes: Vector[String],
    inputHash: String
)

object AdjudicationRequest:
  given rw: ReadWriter[AdjudicationRequest] = macroRW

  /** Build a request. The ID and the input hash are pure functions of the content. */
  def create(
      policyVersion: String,
      kind: String,
      sourceId: String,
      targetId: String,
      features: SortedMap[String, Double],
      reasonCodes: Vector[String]
  ): AdjudicationRequest =
    val featureText = features.toList.map((k, v) => s"$k=$v").mkString(";")
    val hash = Hashing.idHash(
      "er-adjudication-input/v1",
      Seq(policyVersion, kind, sourceId, targetId, featureText)
    )
    AdjudicationRequest(
      s"adj:v1:$hash",
      AdjudicationSchema.PromptSchemaVersion,
      policyVersion,
      kind,
      sourceId,
      targetId,
      features,
      reasonCodes,
      AdjudicationSchema.Outcomes,
      hash
    )

/** The strict response schema: one of accept, reject or abstain. A response may only echo the two
  * IDs of the request. It has no field that could introduce a new identifier.
  */
final case class AdjudicationResponse(
    requestId: String,
    promptSchemaVersion: String,
    sourceId: String,
    targetId: String,
    outcome: String,
    confidence: Double,
    reasonCodes: Vector[String],
    modelVersion: String
)

object AdjudicationResponse:
  given rw: ReadWriter[AdjudicationResponse] = macroRW

  def abstain(
      req: AdjudicationRequest,
      modelVersion: String,
      reason: String
  ): AdjudicationResponse =
    AdjudicationResponse(
      req.requestId,
      req.promptSchemaVersion,
      req.sourceId,
      req.targetId,
      AdjudicationSchema.Abstain,
      0.0,
      Vector(reason),
      modelVersion
    )

  /** Check a response against its request. Empty means valid. A response that fails is treated as
    * an abstention by the policy (`llm_invalid_response`), never as an outcome.
    */
  def validate(req: AdjudicationRequest, resp: AdjudicationResponse): List[String] =
    if resp == null then List("response is null")
    else
      (if resp.requestId != req.requestId then List("requestId does not match the request")
       else Nil) ++
        (if resp.promptSchemaVersion != req.promptSchemaVersion then
           List("promptSchemaVersion does not match the request")
         else Nil) ++
        (if resp.sourceId != req.sourceId || resp.targetId != req.targetId then
           List("response names an identifier that is not in the request")
         else Nil) ++
        (if !req.allowedOutcomes.contains(resp.outcome) then
           List(s"outcome '${resp.outcome}' is not one of ${req.allowedOutcomes.mkString(",")}")
         else Nil) ++
        (if resp.confidence.isNaN || resp.confidence < 0.0 || resp.confidence > 1.0 then
           List("confidence is outside [0,1]")
         else Nil) ++
        (if resp.reasonCodes.isEmpty then List("reasonCodes is empty") else Nil) ++
        (if resp.modelVersion == null || resp.modelVersion.trim.isEmpty then
           List("modelVersion is blank")
         else Nil)

/** The port to an adjudicator of borderline pairs. A real adapter (a later phase) must stay inside
  * the contract: answer only about the request's own IDs, never alter source records, and be free
  * to abstain.
  */
trait Adjudicator:
  /** Version label of the model behind this adjudicator, recorded on decisions that used it. */
  def modelVersion: String

  def adjudicate(request: AdjudicationRequest): AdjudicationResponse

/** The only adjudicator shipped in Phase 5. It ALWAYS abstains with `llm_abstained`. It makes no
  * network call and never produces an accept or reject.
  */
object OfflineAbstainAdjudicator extends Adjudicator:
  val modelVersion: String = AdjudicationSchema.OfflineModelVersion

  def adjudicate(request: AdjudicationRequest): AdjudicationResponse =
    AdjudicationResponse.abstain(request, modelVersion, AdjudicationSchema.ReasonAbstained)

/** Cache key of an adjudication: input hash, prompt version, model version and policy version
  * (README Phase 5). Two requests with the same key may share one response.
  */
object AdjudicationCache:
  def key(req: AdjudicationRequest, modelVersion: String): String =
    Hashing.idHash(
      "er-adjudication-cache/v1",
      Seq(req.inputHash, req.promptSchemaVersion, modelVersion, req.policyVersion)
    )

/** An in-memory cache in front of an adjudicator. The key is [[AdjudicationCache.key]]: input hash,
  * prompt schema version, model version and policy version. A repeated request is answered from the
  * cache without calling the wrapped adjudicator. It lives for one run (no persistence).
  */
final class CachingAdjudicator(inner: Adjudicator) extends Adjudicator:
  private val cache = scala.collection.mutable.Map.empty[String, AdjudicationResponse]
  private var hitCount = 0
  private var missCount = 0

  def modelVersion: String = inner.modelVersion
  def hits: Int = hitCount
  def misses: Int = missCount

  def adjudicate(request: AdjudicationRequest): AdjudicationResponse =
    val k = AdjudicationCache.key(request, inner.modelVersion)
    cache.get(k) match
      case Some(r) =>
        hitCount += 1
        r
      case None =>
        missCount += 1
        val r = inner.adjudicate(request)
        cache(k) = r
        r
