# Phase 9 independent code review

## First pass

STATUS: BLOCKED-ON
OWNER: code-reviewer
WORK ORDER: Independently review Phase 9 against `db4a1e7` and the README gate.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Read-only source and fixture inspection, `rg` against the focused and full logs, marker and source `stat` comparisons, and guarded `status` and `diff --check`. The guarded Git inspections completed successfully.
TEST RESULTS: Observed 6 storage, 6 RAG, 5 benchmark, and 1 bounded semantic integration fixture passes. The pre-repair full check was in progress and the test marker was stale at inspection.
VALIDATION RESULTS: Confirmed bounded, parameterized Neptune reads, exact run and window validation, versioned synthesis, exact-match claim and citation verification, audit fields, and separate graph and semantic fixtures.
ASSUMPTIONS: Storage and model calls in tests use fixtures.
RISKS: Live Phase 9 service behavior remains unverified. The distinct Phase 8 live ingestion gate remains pending.
MANUAL ACTION REQUIRED: None for local repairs.
BLOCKED-ON OWNER: rag-engineer and orchestrator.
BLOCKED-ON EVIDENCE: Three blocking correctness findings and fresh post-repair test evidence.
NEXT GATE: Repair findings, rerun tests, and verify the resulting tree independently.
VERDICT: REQUEST_CHANGES

- P1 `RuntimePlanning.scala:67` Unparsed scope markers without a colon or equals sign can silently produce a global result for a scoped query. → rag-engineer
- P1 `RuntimeEvidence.scala:204` Named direct collaboration is searched after truncating the unrelated top coauthors list, so a valid named edge can be missed. → rag-engineer
- P1 `RuntimeEvidence.scala:389` Semantic filtering omits explicit query windows and can return context from another window. → rag-engineer
- P2 `CollaborationWorkflow.scala:151` Ambiguous candidates lack coauthor context because enrichment only uses evidence collected after resolution. → rag-engineer

## Repair verification by the same independent reviewer

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Independently verify the Phase 9 repairs and local validation.
FILES CREATED: None.
FILES MODIFIED: None.
COMMANDS RUN: Read-only `nl`, `sed`, and `rg` inspected the repairs, regressions, and recorded test output. `cat .claude/.last-test-run`, `stat -f '%m %N'` on the marker and changed source files, and `.claude/hooks/guard-dangerous.sh --safe-git diff --check` succeeded.
TEST RESULTS: Verified 6 storage, 7 RAG focused, 7 benchmark, and 1 bounded semantic integration pass. `sbt check` recorded 469 passes and 2 opt-in skips. The marker records 469 and is newer than all inspected Scala, prompt, and schema changes.
VALIDATION RESULTS: Scope guards cover regular and bridge rankings. Named direct pairs use exact depth-one queries with endpoint checks. Semantic retrieval binds both window bounds and rejects mismatched results. Graph and semantic benchmarks remain separate.
ASSUMPTIONS: This verdict covers the locally tested implementation and fixtures.
RISKS: Live Neptune, Bedrock, and S3 Vectors behavior remains unverified. The separate Phase 8 live ingestion gate remains pending.
MANUAL ACTION REQUIRED: None for local Phase 9 approval.
BLOCKED-ON OWNER: None for local approval.
BLOCKED-ON EVIDENCE: None for local approval.
NEXT GATE: Archive the review and proceed with the authorized commit and submission checks.
VERDICT: APPROVE

FINDINGS: All three P1 findings are closed. `modules/rag/README.md:26` documents the nonblocking absence of coauthor context for ambiguous candidates.
