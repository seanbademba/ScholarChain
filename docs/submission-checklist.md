# Submission and cleanup checklist

**Submission cutoff: November 30, 2026 at 6:00 PM CST**, per the human's updated instruction. Use independently reviewed evidence available at submission time. [Final report](../reports/final-report.md) · [Deliverables index](deliverables-index.md)

## Submit first

- [ ] Verify instructor access to the private Git repository. Submit its URL, exact reviewed final tag or SHA, student name and university email.
- [ ] Include the final report, [narrated ScholarChain demonstration](https://youtu.be/2e7Pq-SSEr0), [agent replay instructions](reproducibility.md), [experiment evidence](../experiments/README.md) and any approved deviations. Record the classroom basis for the external-model accommodation without claiming individual approval.
- [ ] Include the separate approved emulator bonus branch, report and video. The bonus branch is `codex/aws-emulator-extra-credit` at `0c15d849d1209ede1a8955570e9ca8f4d3987ea4`. Its report and demo material are under `docs/agent-runs/aws-emulator-extra-credit/` on that branch.
- [ ] Have the deploy-engineer or human archive redacted records for EMR attempt 05, image publication, R2 staging, runtime secrets metadata check, activation, both load outcomes and both limited semantic smokes. Preserve originals and hashes privately. Include the recovery and publication tooling revision IDs in release evidence. [Redaction procedure](agent-runs/phase-14/evidence/README.md)
- [ ] Exclude credentials, raw bearer tokens, private plan or state files, presenter IPs and account identifiers from the report, archive and recording. Submit a live URL only if an authorized, verified runtime is reachable.

## Evidence through activation and limited semantic smoke tests

| Gate | Status |
|---|---|
| Application build and review | REV5 `314d06450d6901efe6e79e4a7a51b5b9da0d1236`. Archived Phase 14 integration recorded 556 Scala tests and 23 Python proxy tests. Fresh-clone `sbt clean check` is unverified. [Review and test evidence](agent-runs/phase-14/commit-readiness.md) |
| Distributed data preparation | Attempt 05 completed Spark on EMR/YARN using validated attempt 04 Hadoop and ER outputs. ER produced 591,954 decisions. Gold evaluation remains pending. [Live evidence](../reports/final-report.md#26-verified-live-results-and-recovery) |
| Image and infrastructure staging | All three immutable REV5 images verified. R2 deployed ten REST methods and stage `v1`. The staging record verifies all three ECS roles at zero desired tasks. [Live evidence](../reports/final-report.md#26-verified-live-results-and-recovery) |
| Vector ingestion | Live Voyage ingestion wrote 11,832 vectors, zero skipped and zero failed. CloudWatch verified 594 successful batch proxy invocations and 2,647,450 tokens. Post-load index sample verified. [Provider usage](agent-runs/phase-14/evidence/final-live/provider-usage.json) [Live evidence](../reports/final-report.md#26-verified-live-results-and-recovery) |
| Graph ingestion | Neptune cancelled load 01. Diagnostic tasks `:1` and `:2` returned `AccessDeniedException` in CloudWatch despite exit 0. The latter reported SigV4 signature mismatch. Graph persistence and the original import error remain unverified. Review and authorize a diagnostic repair before relying on its output or retrying ingestion. |
| Runtime secrets | Metadata-only `secrets-check` passed for `principals` and `cursor-key` against R2 at 3:49:48 PM CST. [Live evidence](../reports/final-report.md#26-verified-live-results-and-recovery) |
| Runtime activation | Verified at 3:57:36 PM CST with one task per ECS role and the published REV5 digests. Activation and CIDR recovery used separately pinned IaC `fa83c58d36691b30b16a3eb296fed8f0e5958fb6`. Authorized HTTP access was verified after CIDR recovery. [Sanitized live evidence](agent-runs/phase-14/evidence/final-live/) |
| Live semantic smoke | Two requests exercised paper retrieval, real Anthropic synthesis and application verification. Both abstained with zero verified claims. The first final audit recorded 818 input and 172 output tokens. Explain and three recovered evidence GETs returned HTTP 200. The second final audit recorded 449 input and 144 output tokens in one synthesis attempt with one evidence item. Time-correlated CloudWatch windows show three Voyage and three Anthropic calls for the first smoke, with 2,454 input and 447 output Anthropic tokens, and two of each for the second, with 898 input and 316 output Anthropic tokens. [Provider usage](agent-runs/phase-14/evidence/final-live/provider-usage.json) Graph-backed acceptance remains pending. [Sanitized live evidence](agent-runs/phase-14/evidence/final-live/) |
| Gold evaluation, performance, experiments | Report the available evidence and list uncompleted or unverified checks. Keep local, emulator and AWS observations separate. [Evaluation](evaluation.md) |
| Final review and release manifest | Obtain the independent review and human submission approval. Preserve the approved tag, release manifest and evidence. |

## Cleanup and inventory

- [ ] Record pre-cleanup inventory, current gross AWS spend before credits, provider charges if available, intended cleanup date and expected retained resources. The load 02 record showed $0.16 gross AWS spend before launch and a $1.00 approved run bound. At approximately 4:26 PM CST, AWS Budgets still reported $0.16 with credits and refunds excluded. The observed Haiku token list-price estimate was $0.0007167. Reporting lag, final AWS charges and external invoices remain open. [Cost evidence](../reports/final-report.md#20-cost-analysis)
- [ ] Q-final received independent APPROVE. Its SHA-256 is `d36d63286d8a1b2fde870e4ba3cd04bb3a73bd39c9d378415ab417d9c07794c9`. It plans 0 adds, 3 updates, 79 deletions and no replacements. The two log groups to be deleted were exported and verified privately. Apply remains human-only and pending.
- [ ] Human-only commands and approval requirements are in the [deployment handover](agent-runs/phase-14/deployment-handover.md) and [runbook](runbook.md). Run `scripts/cleanup.sh --env course --mode inventory --cost-explorer` from the approved checkout for inventory evidence. Quiesce and retained-state retirement require separate reviewed plans and explicit human authorization.
- [ ] Archive before and after inventories, final spend and retained-state costs. Confirm zero unintended running tasks and authorize credential revocation after the required evidence window. Keep cleanup marked pending until verified.
