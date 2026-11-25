# Phase 8 independent code review

## First pass

STATUS: BLOCKED-ON
OWNER: code-reviewer
WORK ORDER: Independently review Phase 8 implementation and gate evidence.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Read-only source and fixture inspection, `.claude/hooks/guard-dangerous.sh --safe-git status --short --untracked-files=all`, `--safe-git diff --check`, `--safe-git diff --stat`, and inspection of the orchestrator’s local test log and marker timestamps.
TEST RESULTS: Observed 5 storage fixture tests, 4 RAG fixture tests, and 1 bounded integration test passing. The full check was still running at inspection, and the test marker was older than the source changes.
VALIDATION RESULTS: Reviewed immutable storage and replay, typed path evidence, model version filtering, ordinary S3 pointer verification, and SDK request fixtures.
ASSUMPTIONS: The test results describe local fixture behavior.
RISKS: Live AWS ingestion, actual embedding and retrieval behavior, and costs remain unverified.
MANUAL ACTION REQUIRED: None for local repairs.
BLOCKED-ON OWNER: rag-engineer and storage-engineer for repairs, orchestrator for revalidation, and human for the restricted live gate.
BLOCKED-ON EVIDENCE: Findings below, fresh full test evidence, and the README’s live ingestion requirement of 10,000 vectors or an instructor-approved smaller corpus.
NEXT GATE: Repair the findings, rerun local validation, and independently verify the resulting tree.
VERDICT: REQUEST_CHANGES

- HIGH `modules/rag/src/main/scala/io/scholarchain/rag/SemanticCorpus.scala:89` Completed community and path parts are accepted without binding them to the selected Spark run. An earlier export with overlapping IDs can be silently assigned the current snapshot. Validate run and window provenance and test mixed-run parts. → rag-engineer
- HIGH `modules/storage/src/main/scala/io/scholarchain/storage/EmbeddingBatch.scala:486` The immutable filter comparison excludes the queryable `source` field. An identical key and text submitted with a changed source dataset is reported as skipped, so the new source filter silently misses the vector. Preserve `source` in the filter comparison and test the conflict. → storage-engineer
- MEDIUM `modules/rag/src/main/scala/io/scholarchain/rag/SemanticCorpus.scala:338` Excerpts can include more named records than the reference cap preserves. Apply the same budget to rendered labels and source references. → rag-engineer

## Repair verification by the same independent reviewer

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Independently verify the Phase 8 repairs and local validation.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Read-only source and test inspection, `rg` against the final gate log, `cat .claude/.last-test-run`, source and marker `stat` comparisons, and `.claude/hooks/guard-dangerous.sh --safe-git diff --check`.
TEST RESULTS: Verified 5 focused storage tests, 6 focused RAG tests, and 1 bounded local integration test passed. The full `sbt check` logged 449 passes and 2 opt-in skips. All 5 tests in the previously timing-out Hadoop suite passed in 27.047 seconds. The test marker is newer than all changed build and Scala files.
VALIDATION RESULTS: All three original findings are closed. Storage preserves the indexed source filter during replay. RAG binds completed graph and summary parts to the selected Spark run and rejects mismatched windows. Rendered evidence names and references share the same budget.
ASSUMPTIONS: The verdict covers the locally verified implementation and fixture behavior.
RISKS: Real embedding behavior, AWS ingestion and retrieval performance, and live costs remain unverified.
MANUAL ACTION REQUIRED: An approved live run is required for phase acceptance.
BLOCKED-ON OWNER: Human and orchestrator for the live gate.
BLOCKED-ON EVIDENCE: The README requires bounded AWS ingestion of 10,000 vectors or an instructor-approved smaller corpus. That gate remains unrun under the current restrictions, so the phase commit remains blocked.
NEXT GATE: Archive local review evidence and stop at the required live gate.
VERDICT: APPROVE for the local implementation.
FINDINGS: No remaining blocking local code findings.
