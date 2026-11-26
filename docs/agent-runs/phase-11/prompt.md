# Phase 11 work order

Verbatim source: README.md lines 1660–1747.

## Phase 11: adversarial testing and full repository review

Purpose:

Attack the implementation before the cloud bill and grading process do it for you.

Why:

Implementation agents optimize for satisfying their work orders. An independent test agent and a read-only reviewer are needed to search for assumptions, missing edge cases, ownership violations, security failures, and untested behavior.

Use this work order for testing:

```text
Use the test-engineer agent on the complete ScholarChain repository produced through Phase 10.

Add adversarial tests without modifying production code.

Required categories:
- Malformed and truncated DBLP XML.
- Unicode normalization and confusable characters.
- Duplicate and conflicting DOI records.
- Common author names and reordered author lists.
- Very large blocking groups.
- Coauthor edges with unresolved or conflicting researcher endpoints.
- Empty and disconnected graphs.
- Distinct-degree, component, shortest-path, bridge, and k-core known-graph cases.
- Large-team pair expansion and common-name researcher-resolution cases.
- Missing topic, institution, abstract, or researcher-profile metadata.
- Duplicate vector keys and stale model versions.
- Prompt injection in title, abstract, and full-text chunks.
- LLM malformed JSON and fabricated identifiers.
- Unsupported answer claims.
- Neptune timeout.
- DynamoDB conditional-write conflict.
- S3 Vectors throttling or transient failure.
- Replayed workflow and idempotency.
- API authentication, authorization, malformed bodies, and timeouts.
- Logging redaction.
- Configuration omissions.

Run all tests that do not require live AWS. Run bounded AWS integration tests only under the approved profile.
Leave any production defect exposed by a failing test. Report it to the owning agent instead of changing production code.
Report exact test counts, failures, coverage by requirement, and residual risks.
```

Use this work order for review:

```text
Use the code-reviewer agent to perform an adversarial read-only review of the complete repository and the full current diff.

Review in this order:
1. Correctness and data loss.
2. Contract and schema drift.
3. Artifact ownership violations.
4. Security, secrets, IAM assumptions, and injection risks.
5. Hadoop and Spark distribution mistakes.
6. Entity-resolution over-merging and unreported uncertainty.
7. Storage idempotency and provenance.
8. RAG grounding and unsupported claims.
9. API behavior and failure handling.
10. Tests that would pass even if the behavior were broken.
11. Documentation claims not supported by implementation.
12. Cost and cleanup risks.

Verify every candidate finding against the actual files before reporting it.
For each finding provide severity, file and line, concrete failure input, expected impact, and owning agent.
Return APPROVE or REQUEST_CHANGES. Do not edit any file.
```

Repair loop:

```text
1. Orchestrator groups findings by owner.
2. Each owning agent receives only its findings plus necessary context.
3. Agent fixes its owned artifacts and runs its gate.
4. Test engineer reruns relevant adversarial tests.
5. Code reviewer rereads the complete diff.
6. Repeat until APPROVE or human escalation.
```

Gate:

- No critical or major verified finding remains.
- Every production behavior has a relevant test.
- All tests pass under their declared profiles.
- No reviewer wrote production code.
- Repair records identify owners and rerun evidence.

## Human authorization

```text
Once synchronization is verified, authorize Phase 11 only.

Follow the authoritative Phase 11 work order in README.md and docs/agents.md. Dispatch test-engineer and independent code-reviewer. Route legitimate defects to their respective owners.

Prioritize cross-module integration, adversarial testing, security, reproducibility and deployment readiness. Verify Hadoop bounds and rejection accounting, ER evaluation leakage controls, storage consistency, RAG evidence verification and API resilience.

Assess AWS Emulator compatibility for meaningful local testing and the course bonus. Keep this bounded and report unsupported services. Do not substitute emulator results for live AWS evidence.

Minimize usage, reuse existing evidence, avoid redundant audits and preserve mandatory acceptance gates.

Run required verification and archive actual findings and repairs.

No paid AWS operations, constitutional changes or Phase 12 execution.

Stop at READY FOR HUMAN RATIFICATION or BLOCKED-ON with a concise report.
```

## Human resume instruction

```text
Resume Phase 11 from the existing working state.

Do not restart, repeat the repository audit, or redispatch completed agents unnecessarily.

Read the archived Phase 11 findings and current diff. Finish only outstanding confirmed defects through their assigned owners.

Run affected focused tests, required full sbt check, and independent re-review of repairs.

Reuse existing coverage evidence. No optional refactoring, additional exploratory audits, or emulator implementation during this phase. Preserve the emulator assessment for later.

Keep agent outputs concise. Archive mandatory evidence without duplicating large logs or reports.

No AWS operations, merge, push or Phase 12.

Stop at READY FOR HUMAN RATIFICATION or BLOCKED-ON.
```
