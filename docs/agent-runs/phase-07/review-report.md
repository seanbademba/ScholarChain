# Phase 7 independent code review

## First pass

STATUS: BLOCKED-ON
OWNER: code-reviewer
WORK ORDER: Independently review the Phase 7 implementation and local gate evidence.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: `.claude/hooks/guard-dangerous.sh --safe-git status --short --untracked-files=all`, `.claude/hooks/guard-dangerous.sh --safe-git diff --check`, `.claude/hooks/guard-dangerous.sh --safe-git diff --stat`, and `rg -n 'markTestRun|Passed:|\[error\]' /private/tmp/scholarchain-phase07-local-gates-r2.log` exited 0. Inspected source, tests, and test-marker timestamps read-only.
TEST RESULTS: The orchestrator log shows 15 focused storage passes and 2 bounded storage passes. Full `sbt check` was still pending at inspection, and the marker predates the changes.
VALIDATION RESULTS: Checked the AWS adapter contracts against official AWS documentation, the Spark-to-storage handoff, table keys, conditional writes, and opt-in AWS smoke coverage.
ASSUMPTIONS: Local fakes and SDK stubs exercise local gates.
RISKS: The two findings below block approval. Live AWS behavior remains unverified.
MANUAL ACTION REQUIRED: None.
BLOCKED-ON OWNER: storage-engineer, spark-engineer, orchestrator.
BLOCKED-ON EVIDENCE: Findings below and pending full check on the repaired tree.
NEXT GATE: Review the owner repairs and the corresponding fresh test evidence.
VERDICT: REQUEST_CHANGES

- HIGH `modules/storage/src/main/scala/io/scholarchain/storage/GraphStorage.scala:282` A bounded input with many distinct property names expands into a rectangular table before the CSV byte limit is checked. Fifty thousand rows with one unique property each imply 2.5 billion cells. Bound the property union and enforce the output budget during rendering. Cover the rejection path. → storage-engineer
- HIGH `modules/spark/src/main/scala/io/scholarchain/spark/Pipeline.scala:623` Pipe-delimited work IDs are ambiguous because the core contract permits `|` in work IDs. The loader splits a valid ID, loses its reference to supporting work, and rejects the whole graph. Export an unambiguous list, consume it in the loader, and cover a delimiter-bearing ID. → spark-engineer and storage-engineer

## Repair verification by the same independent reviewer

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Verify the Phase 7 repairs and final local gates independently.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Read-only source and test inspection, `rg -n 'checkModuleGraph|checkLedger|markTestRun|Passed:|\[error\]' /private/tmp/scholarchain-phase07-final-gates.log`, `cat .claude/.last-test-run`, marker and source `stat` comparisons, and `.claude/hooks/guard-dangerous.sh --safe-git diff --check`. Verification commands exited 0.
TEST RESULTS: Verified 18 focused storage passes, 11 focused Spark passes, and 2 bounded integration passes. Full `sbt check` recorded 437 passes and two opt-in skips. The marker is fresh.
VALIDATION RESULTS: Both high findings are closed. CSV staging now caps each class at 64 dynamic columns and enforces a cumulative 64 MiB UTF-8 budget during rendering. Spark emits ordered JSON work IDs, and storage validates, stages, and returns that evidence. Regression tests cover literal pipes, malformed arrays, excessive column width, and the byte limit.
ASSUMPTIONS: The verification scope is the authorized local gate.
RISKS: Live AWS remains unverified. Legacy exports that already contain ambiguous pipe-delimited IDs require regeneration.
MANUAL ACTION REQUIRED: None.
BLOCKED-ON OWNER: None.
BLOCKED-ON EVIDENCE: None.
NEXT GATE: Record the human gate and commit the verified tree.
VERDICT: APPROVE
FINDINGS: No remaining blocking findings.
