# Phase 5 review report (code-reviewer, round 1)

**VERDICT: REQUEST_CHANGES.** The engineering is sound: deterministic, fail-closed and honestly labeled. The **gate is not met**: there are no human-reviewed gold labels and no review of at least 200 pairs (self-declared by the agent). The reviewer would approve the code once the MEDIUM items are fixed; the phase needs gold labels or an explicit human-accepted deviation.

## Confirmed
- Ownership is clean (only `modules/entity-resolution`); the marker is fresh; there are no global vars.
- `MatchDecision.forRun` is the only construction path. The manifest is persisted before any decision. `createdAt` comes from the argument or the input manifest only, never the clock. Every record is validated.
- Input requires the dataset and run-level `_SUCCESS`; output marker order is correct; stale parts are cleaned.
- The offline adjudicator always abstains; the versions are recorded; invalid responses become abstentions; `ScriptedAdjudicator` is test-only.

## Findings

| # | Severity | Finding | Owner |
|---|---|---|---|
| E1 | MEDIUM | `Clustering.scala:44-94`: the ORCID guard seeds only from anchor candidates. An unanchored ORCID-bearing mention can chain through an ORCID-less mention, so a cluster can hold 2 ORCIDs. Seed `orcidOf` from `AuthorMention.orcid` and add a chain test. | entity-resolution-engineer |
| E2 | MEDIUM | `Policy.scala:14-244`: about 25 weights, the source reliabilities, `maxAdjudications=500`, the hard gate `name_similarity < 0.8` and the 0.5/0.6 confidences are hardcoded. This is the top rubric-deduction risk. Move them to config (core ErConfig amendment) or to a versioned policy resource hashed into the manifest. | entity-resolution-engineer (+ domain-engineer if via config) |
| E3 | MEDIUM | Evaluation leakage: the `initialsCompatible` change, the hard rules and the weights were set with the ORCID-labeled data in view, so the silver numbers are not a clean held-out estimate. State this. | entity-resolution-engineer; human (gold) |
| E4 | MEDIUM | Precision 0.997 is misleading, because 96% of pairs are positive. Lead with the homonym and variant false-positive rates per category. | entity-resolution-engineer |
| E5 | LOW | `AdjudicationCache.key` exists but there is no cache (README requires one). | entity-resolution-engineer |
| E6 | LOW | Work resolution is DOI-only (accept or unresolved), with no work-resolution evaluation. | entity-resolution-engineer |
| E7 | LOW | A failed rerun leaves manifest.json without `_SUCCESS` (acceptable). | — |
| E8 | LOW | The candidate cap is per side, not a hard per-mention cap (document it). | entity-resolution-engineer |
| E9 | LOW | All in memory; state the scale limit. | entity-resolution-engineer |

## Rubric gaps (Entity resolution, 1.5 pts)
- **Code-fixable without AWS:** E1; E2; a review-queue generator (stratified pairs with source refs and a blank label column); threshold sensitivity sweep; metrics by match path; work-resolution proxy evaluation; adjudication cache; error-analysis counts; declare citation neighbourhood unavailable.
- **Needs the human:** at least 200 human-reviewed gold pairs traceable to source records, evaluated on a held-out split with weights frozen first; or acceptance of the silver evaluation as a documented interim deviation.
- **Needs AWS plus approval:** LLM-adjudicated path metrics (Bedrock).

## Round 2 (repair re-review): **APPROVE, conditional on human acceptance of silver labels as a documented interim deviation**

| Finding | Status |
|---|---|
| E1 ORCID chain | RESOLVED: `Clustering.scala:66-75` seeds each mention's own ORCID before edges; `RepairSuite.scala:31-63` covers the chain case and `:65-77` checks the invariant over the fixture |
| E2 policy constants | RESOLVED: `er-policy-v1.conf` + `PolicyFile`; no defaults (an incomplete file is refused); canonical hash; the hash is a manifest input (`EntityResolution.scala:94`); a changed policy gives a new run ID |
| E3 leakage disclosure | RESOLVED |
| E4 headline and base rate | RESOLVED (FP rates first; undefined precision) |
| E5 adjudication cache | RESOLVED (keyed on input, prompt, model and policy; per run, no global state) |
| E6 work resolution | PARTIAL, DEFERRED (proxy evaluation, labeled as a proxy) |
| E7 | accepted |
| E8, E9 | LOW; repair documentation not verified by the reviewer |

The 28.1% same-name homonym FP rate (9/32) is a **disclosed policy limitation, not a correctness defect**: the hard ORCID rule and the transitive guard still prevent two ORCIDs from sharing a cluster. Tightening the policy would be a policy-file change (new run ID) and is a human decision.

New LOW findings (entity-resolution-engineer):
- **E10:** `CachingAdjudicator` (`Adjudication.scala:173-192`) is not thread-safe; it is fine single-threaded. Document it, or synchronize if the resolver is parallelized.
- **E11:** review-queue strata are selected from system output. State in `review-queue/README.md` that gold metrics on this queue are not an unbiased random sample.

## Not verified (round 1)
Builds and tests (relied on the orchestrator log); `Text.scala`, `Main.scala` and the test bodies; whether an existing test covers the unanchored chain; the cross-run sha256 claim; the evaluation file contents.
