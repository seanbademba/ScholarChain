package io.scholarchain.er

import scala.collection.immutable.SortedMap

import io.scholarchain.core.*
import TestSupport.*

/** TEST DOUBLES for the adjudication port. They are scripted answers used to prove how the policy
  * treats a response; they are not model output and are never shipped.
  */
private final class ScriptedAdjudicator(f: AdjudicationRequest => AdjudicationResponse)
    extends Adjudicator:
  val modelVersion = "test-double/v0"
  def adjudicate(request: AdjudicationRequest): AdjudicationResponse = f(request)

class AdjudicationSuite extends munit.FunSuite:

  private val req = AdjudicationRequest.create(
    "er-policy-v1",
    "mention-to-mention",
    "mention:v1:a",
    "mention:v1:b",
    SortedMap("name_exact" -> 1.0),
    Vector("score_borderline")
  )

  private def resp(f: AdjudicationResponse => AdjudicationResponse) =
    f(
      AdjudicationResponse(
        req.requestId,
        req.promptSchemaVersion,
        req.sourceId,
        req.targetId,
        "accept",
        0.99,
        Vector("x"),
        "m"
      )
    )

  private val (borderline, _) = pairInputs("Ana Lucic", "Ana Lucic")

  test("the offline adjudicator ALWAYS abstains, with a valid response") {
    val r = OfflineAbstainAdjudicator.adjudicate(req)
    assertEquals(r.outcome, AdjudicationSchema.Abstain)
    assertEquals(r.reasonCodes, Vector("llm_abstained"))
    assertEquals(r.modelVersion, "offline-abstain/v1")
    assertEquals(r.promptSchemaVersion, "er-adjudication/v1")
    assertEquals(AdjudicationResponse.validate(req, r), Nil)
    // Whatever the request, the answer is an abstention.
    val other = req.copy(
      requestId = "adj:v1:other",
      features = SortedMap("name_exact" -> 0.0, "coauthor_jaccard" -> 1.0)
    )
    assertEquals(OfflineAbstainAdjudicator.adjudicate(other).outcome, "abstain")
  }

  test("request id and input hash are stable, and the cache key covers all four versions") {
    val again = AdjudicationRequest.create(
      "er-policy-v1",
      req.kind,
      req.sourceId,
      req.targetId,
      req.features,
      req.reasonCodes
    )
    assertEquals(again, req)
    val changed = AdjudicationRequest.create(
      "er-policy-v1",
      req.kind,
      req.sourceId,
      req.targetId,
      SortedMap("name_exact" -> 0.0),
      Vector.empty
    )
    assertNotEquals(changed.inputHash, req.inputHash)
    val k = AdjudicationCache.key(req, "m1")
    assertEquals(AdjudicationCache.key(req, "m1"), k)
    assertNotEquals(AdjudicationCache.key(req, "m2"), k)
    assertNotEquals(
      AdjudicationCache.key(req.copy(promptSchemaVersion = "er-adjudication/v2"), "m1"),
      k
    )
    assertNotEquals(AdjudicationCache.key(req.copy(policyVersion = "er-policy-v2"), "m1"), k)
    assertNotEquals(AdjudicationCache.key(changed, "m1"), k)
  }

  test("the strict schema rejects foreign identifiers, unknown outcomes and bad confidences") {
    assertEquals(AdjudicationResponse.validate(req, resp(identity)), Nil)
    assert(AdjudicationResponse.validate(req, resp(_.copy(targetId = "mention:v1:NEW"))).nonEmpty)
    assert(AdjudicationResponse.validate(req, resp(_.copy(outcome = "maybe"))).nonEmpty)
    assert(AdjudicationResponse.validate(req, resp(_.copy(confidence = 1.5))).nonEmpty)
    assert(AdjudicationResponse.validate(req, resp(_.copy(requestId = "adj:v1:zzz"))).nonEmpty)
    assert(AdjudicationResponse.validate(req, resp(_.copy(promptSchemaVersion = "old"))).nonEmpty)
    assert(AdjudicationResponse.validate(req, null).nonEmpty)
  }

  test("a decision that used the port records the prompt schema and the model version") {
    val d = decide(borderline).decisions.head
    assertEquals(d.outcome, MatchOutcome.Unresolved)
    assertEquals(d.modelVersion, Some("offline-abstain/v1"))
    assert(d.rules.contains("adjudication:er-adjudication/v1"))
    assert(d.reasons.contains("llm_abstained"))
    // A decision that did not use the port records neither.
    val (strong, _) = pairInputs("Ana Lucic", "Peter Novak")
    val s = decide(strong).decisions.head
    assertEquals(s.modelVersion, None)
    assert(!s.rules.exists(_.startsWith("adjudication")))
  }

  test("the adjudication budget is bounded: beyond it the pair is llm_unavailable") {
    val d = decide(borderline, policy.copy(maxAdjudications = 0)).decisions.head
    assertEquals(d.outcome, MatchOutcome.Unresolved)
    assert(d.reasons.contains("llm_unavailable"))
    assertEquals(d.modelVersion, None)
  }

  test("an accept needs a valid response and a confidence at or above the accept threshold") {
    val accept = ScriptedAdjudicator(r =>
      AdjudicationResponse(
        r.requestId,
        r.promptSchemaVersion,
        r.sourceId,
        r.targetId,
        "accept",
        0.95,
        Vector("ok"),
        "test-double/v0"
      )
    )
    val d = decide(borderline, adjudicator = accept).decisions.head
    assertEquals(d.outcome, MatchOutcome.Accepted)
    assert(d.reasons.contains("llm_accepted"))
    assertEquals(d.modelVersion, Some("test-double/v0"))
    val weak = ScriptedAdjudicator(r =>
      AdjudicationResponse(
        r.requestId,
        r.promptSchemaVersion,
        r.sourceId,
        r.targetId,
        "accept",
        0.6,
        Vector("ok"),
        "test-double/v0"
      )
    )
    val w = decide(borderline, adjudicator = weak).decisions.head
    assertEquals(w.outcome, MatchOutcome.Unresolved)
    assert(w.reasons.contains("llm_low_confidence"))
  }

  test("an invalid response (a new identifier) leaves the pair unresolved and changes nothing") {
    val forged = ScriptedAdjudicator(r =>
      AdjudicationResponse(
        r.requestId,
        r.promptSchemaVersion,
        r.sourceId,
        "mention:v1:forged",
        "accept",
        1.0,
        Vector("x"),
        "test-double/v0"
      )
    )
    val d = decide(borderline, adjudicator = forged).decisions.head
    assertEquals(d.outcome, MatchOutcome.Unresolved)
    assert(d.reasons.contains("llm_invalid_response"))
    assertEquals(d.candidate.rightId, borderline.candidates.head.rightId)
  }

  test("the adjudicator is never asked about hard decisions or conflicts") {
    var asked = 0
    val counting = ScriptedAdjudicator { r =>
      asked += 1
      AdjudicationResponse.abstain(r, "test-double/v0", "llm_abstained")
    }
    val (conflict, _) =
      pairInputs("Ana Lucic", "Ana Lucic", orcidA = Some(OrcidA), orcidB = Some(OrcidB))
    val (rejected, _) = pairInputs("Ana Lucic", "Peter Novak")
    decide(conflict, adjudicator = counting)
    decide(rejected, adjudicator = counting)
    assertEquals(asked, 0)
  }
