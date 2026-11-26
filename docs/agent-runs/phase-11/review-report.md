# Phase 11 independent review

## First pass

STATUS: BLOCKED-ON
OWNER: code-reviewer
WORK ORDER: Independently review Phase 11 against the submitted baseline and README gate.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Guarded Git status, read-only source and test inspection with `nl`, `sed`, and `rg`, and marker `stat`.
TEST RESULTS: No tests run by reviewer. Phase 11 final output and fresh marker remain pending.
VALIDATION RESULTS: Identified concrete faults in Hadoop limits and reject accounting, gold-label counting, and retry persistence. Static inspection confirms masked mention features omit ORCID and the answer verifier rejects claims whose exact content or references fail verification.
ASSUMPTIONS: Synthetic fixtures can exercise the reported scenarios without AWS operations.
RISKS: Live AWS and instructor gold evidence remain pending.
MANUAL ACTION REQUIRED: None for code repairs.
BLOCKED-ON OWNER: hadoop-engineer, entity-resolution-engineer, rag-engineer, service-engineer, then orchestrator.
BLOCKED-ON EVIDENCE: Blocking findings and Phase 11 test gate.
NEXT GATE: Review the owner repairs and observed final verification.
VERDICT: REQUEST_CHANGES

- **P1** `modules/hadoop/src/main/scala/io/scholarchain/hadoop/Pipeline.scala:119` The configured record cap is never enforced. Raw counts, including rejects and separately read ORCID inputs, must bound publication of a completed run. → hadoop-engineer
- **P1** `modules/hadoop/src/main/scala/io/scholarchain/hadoop/DblpInput.scala:101` The pre-record XML-name scanner grows without a cap, bypassing the per-record byte limit. → hadoop-engineer
- **P1** `modules/hadoop/src/main/scala/io/scholarchain/hadoop/Logic.scala:94` Distinct rejected occurrences with the same key and reason are counted separately but collapse to one persisted reject. → hadoop-engineer
- **P1** `modules/hadoop/src/main/scala/io/scholarchain/hadoop/Tasks.scala:222` The dedup reducer materializes every value, allowing repeated large rows to exhaust the reducer before post-job bounds apply. → hadoop-engineer
- **P1** `modules/entity-resolution/src/main/scala/io/scholarchain/er/Evaluation.scala:532` Duplicate or conflicting CSV rows for the same candidate inflate the reviewed-pair total and bias gold metrics. → entity-resolution-engineer
- **P1** `modules/rag/src/main/scala/io/scholarchain/rag/CollaborationWorkflow.scala:320` An earlier attempt can persist a bundle and fail before job completion. A subsequent attempt with the same evidence IDs and a different query-specific score conflicts on the immutable bundle key, preventing recovery. Bind storage and winning-attempt reads consistently. → rag-engineer and service-engineer

## Repair verification by the same independent reviewer

**APPROVE — Phase 11 verified local scope.** Independent review confirmed all six P1 repairs. No blocking findings remain.

Focused runs passed 49 tests. Full `sbt check` passed 497 tests with two opt-in skips and zero failures or errors. The verification marker is current, and `git diff --check` passed. I verified the logs and working diff without rerunning tests or editing files.

Hadoop enforces the aggregate record ceiling before publication, after MapReduce processing. Human-reviewed gold evaluation, Phase 8 live vector ingestion, and live AWS verification remain pending. Emulator compatibility was assessed without execution.

**Next gate:** Human ratification.
