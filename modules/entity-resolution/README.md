# entityResolution module

Resolves researcher identity over the persisted Phase 4 Hadoop datasets (JSON Lines, run-level
`_SUCCESS` required) and writes `match-decisions`, `canonical-researchers` and `authorships`.

## Policy

- Thresholds, `er.policy-version` and `er.max-candidates-per-record`: core configuration (`ErConfig`).
- Every other number: `src/main/resources/er-policy-v1.conf` (weights, source reliabilities, hard-rule
  and unresolved confidences, name-similarity cutoff, work gates, adjudication budget). Select
  another file with `--policy-file`. The sha256 of its canonical content is a run input
  (`er-policy`) in the run manifest, so a changed policy gives a different run ID.
- The adjudicator is offline and always abstains (`offline-abstain/v1`, prompt schema
  `er-adjudication/v1`). An in-memory cache keyed by input hash, prompt version, model version and
  policy version sits in front of it.

## Limits (stated, not hidden)

- Candidate cap (E8): `er.max-candidates-per-record` bounds each mention's pairs, applied per
  side. A pair is kept when either mention keeps it in its top-N, so one mention can end with more
  than N pairs. Dropped pairs stay `unresolved` with `candidate_cap_exceeded` and are counted per
  block in `counters.json`.
- Scale (E9): everything is held in memory on one JVM. It is sized for the bounded sample. A full
  corpus needs a partitioned implementation of the same policy.
- Citation-neighbourhood evidence is not in the Phase 4 datasets and is not used. Affiliation
  evidence is limited to `institutionId` equality.
- No human gold labels exist yet. See `review-queue/README.md`.
