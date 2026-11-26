# Phase 10 independent review

## First pass

STATUS: BLOCKED-ON
OWNER: code-reviewer
WORK ORDER: Independently review Phase 10 against the accepted baseline and README gate.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Read-only guarded Git status, source and test inspection, and focused log inspection.
TEST RESULTS: Five storage tests passed. Service test compilation failed because `EventuallyOptions` was unavailable. The final full gate remains pending.
VALIDATION RESULTS: The storage adapters use conditional writes, a bounded sparse-index query, and bounded parameterized graph reads. Packaging selects the three explicit service roles.
ASSUMPTIONS: The review covers local implementation and verification only.
RISKS: Live AWS behavior remains unverified.
MANUAL ACTION REQUIRED: None for the repairs.
BLOCKED-ON OWNER: service-engineer, then orchestrator.
BLOCKED-ON EVIDENCE: Four implementation findings, a service test compile failure, and pending full verification.
NEXT GATE: Repair, rerun local verification, and independently recheck.

VERDICT: REQUEST_CHANGES

- **P1** `HttpService.scala:110` — The byte cap has no request-body read deadline, so a stalled request can retain admission indefinitely. → service-engineer
- **P1** `Execution.scala:135` — State reads, evidence writes, and final persistence can extend synchronous execution past its configured deadline. → service-engineer
- **P1** `Persistence.scala:150` — A same-owner evidence ID can retain a score from an earlier query even when its current similarity score differs. → service-engineer
- **P1** `Persistence.scala:211` — Explain omits actual retrieval stages and reports claim identifiers and citations as score components without scores. → service-engineer

## Repair verification by the same independent reviewer

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Independently verify the Phase 10 repairs and local acceptance gates.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Read-only source inspection, focused and full log inspection, guarded `diff --check`, and test-marker freshness comparison.
TEST RESULTS: Verified 5 storage, 14 RAG, 8 service, and 3 bounded HTTP passes. Assembly and three-process fixture smoke passed. `sbt check` passed 485 tests, with 2 opt-in skips. The marker is fresh.
VALIDATION RESULTS: All four P1 findings are closed. HTTP connection timing, full synchronous execution deadlines, query-specific evidence scoring, and actual persisted explain stages are verified.
ASSUMPTIONS: Review covers local Phase 10 behavior.
RISKS: Live AWS behavior remains unverified.
MANUAL ACTION REQUIRED: Human ratification.
BLOCKED-ON OWNER: None.
BLOCKED-ON EVIDENCE: None.
NEXT GATE: Archive the verdict and stop for human ratification.
VERDICT: APPROVE
FINDINGS: No remaining blocking local findings.
