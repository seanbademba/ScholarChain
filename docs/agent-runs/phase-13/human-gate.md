# Phase 13 human gate

**AWAITING HUMAN RATIFICATION.** Phase 14 has not started.

## Delivered

| Deliverable | Owner | Evidence |
|---|---|---|
| Reproducible packaging: byte-identical jars, linux/amd64 image checked by inspect and `uname -m`, digest-pinned multi-arch base, checksum manifest, no push | build-engineer | `agent-report.md` A |
| Bounded split-boundary test (36 s to 4 s), coverage kept | hadoop-engineer | review rounds 1 and 2 |
| Ten scripts plus `lib.sh` and the env matrix: independent `--env` validation, local/emulator isolation, staged deploy, smoke, rollback/quiesce, archive, cleanup | infra-engineer | `agent-report.md` B, `review-report.md` |
| Independent review | code-reviewer | Round 1 REQUEST_CHANGES (1 MEDIUM, 8 LOW), repaired. Round 2 APPROVE |

## Verification (actual runs)

- `JAVA_HOME=<corretto 17> sbt check`: exit 0, 498 passed, 2 skipped. The marker reads `2026-11-28T07:51:27Z tests=498`.
- Full-scope check script, local env: exit 0, `DONE check.sh status=ok scope=full`.
- Package script, local env, `--allow-dirty`: exit 0. Four jar SHA-256 values match the manifest. Image `sha256:f683d0f6…1326`, linux/amd64, tag `local`.
- After the repairs, the static-scope check script: exit 0, env-matrix 320/0, terraform test 3/0.

## Not exercised (pending, by design)

- Operator scripts end to end against AWS. The plan, deploy, smoke, pipeline, experiment, archive, rollback and cleanup scripts run only through refusal paths in the env matrix. Live runs are Phase 14 and need human gates.
- The commit-SHA packaging path. It needs a clean tree and can run after this commit.
- The local smoke target. There is no local service start script, so the smoke test needs the services already running on loopback.
- Phase 5 gold evaluation, Phase 8 live vectors, and live experiments.

## Decisions for the human

1. **course vs persistent protections (Part 2a).** `foundation.tf` sets `protected = var.environment != "course"`, so course has no DynamoDB, Neptune or ALB deletion protection, no Neptune final snapshot, 1-day backups and a 7-day secret recovery window. The Terraform is unchanged as instructed. The scripts add archive, acknowledgement and snapshot warnings. Accept as is, or authorize a separately reviewed Terraform change.
2. **Permission amendment (draft, not applied).** factory-engineer's diff, sha256 `3b593d0b…7ac29`, is in session scratch space. It allows 10 exact sbt literals and 4 read-only docker entries, narrows the `sbt *` and `docker *` ask entries, and changes the validator and `docs/agents.md` to match. The two docker inspect wildcards need explicit approval. It takes effect only after approval, ratification and a restart.
3. **Spend budget.** Create a CUSTOM AWS budget that starts on or before 2026-11-01, has no filters, and excludes credits and refunds. The spend gate refuses anything else.

## Carry-forward

- LOW: `run-bounded-pipeline.sh` writes no record when a SUCCEEDED run's manifests are missing (infra-engineer, before any course pipeline run).
- `PipelineSuite` averages about 14 s per test against munit's 30 s limit under load (hadoop-engineer).
- The stale "Availability" text in `.claude/commands/{deploy,rollback,run-pipeline}.md` (factory-engineer, constitutional).
- A harness safety flag on infra-engineer's check and package step. Its cause is not exposed by the harness. The agent's inventory and the tree state show no bypass. See `review-report.md`.
