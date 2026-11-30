# Demonstration script (about 20 minutes)

Covers README "Demonstration requirements" items 1-22. Item numbers are in brackets. **L** marks a live AWS step; if live AWS is unavailable, use the **Fallback**, and say so on camera. Never present fallback evidence as live.

| Time | Show | Command or file | Fallback |
|---|---|---|---|
| 0:00 | Repository structure [1], ownership map [2], an agent file [3] | `ls`; [docs/agents.md](agents.md) section 2; `.claude/agents/spark-engineer.md` | – |
| 2:00 | Dangerous-command hook blocks a probe [4] | in Claude Code, ask an agent to run `git push --force`; show the `BLOCKED` message | the probe results in [agent-runs/phase-01](agent-runs/phase-01/) |
| 3:00 | Test-stop gate [5]; agent validation | `.claude/hooks/validate-agent-files.sh --all \| tail -n 5` (replayed 2026-11-29: exit 0, 0 failures) | – |
| 4:00 | Phase report and repair record [6] | [phase-04 repair-01.md](agent-runs/phase-04/repair-01.md), [phase-14 preparation.md](agent-runs/phase-14/preparation.md) | – |
| 5:00 | Clean `sbt check` [7] | `sbt check` with JDK 17 (about several minutes; start it early) | the archived 525-test result ([phase-14 ratification.md](agent-runs/phase-14/ratification.md)) |
| 7:00 | Dataset manifest and samples [8] | `datasets/dataset-manifest.yaml`; `head datasets/samples/sets/enriched-2026-11-29/dblp/dblp-sample.xml` | – |
| 8:00 | Hadoop counters [9], Spark outputs [10]; clean-checkout bounded run [17] | `scripts/run-bounded-pipeline.sh --env local --nonce demo-1 --created-at 2026-11-30T00:00:00Z --out /tmp/sc-demo --sample-set enriched-2026-11-29` | run IDs in [data-lineage.md](data-lineage.md) |
| 11:00 | **L** Neptune query [11], DynamoDB record [12], S3 Vectors query with source pointers [13] | after deployment | PENDING; show `StorageBoundedIntegrationSuite` and `SnapshotLoadSuite` output |
| 13:00 | **L** Full API query [14], evidence and explain [15], unsupported claim [16] | `scripts/smoke-test.sh --env course --base-url ...` | local three roles with `PROFILE=local-fixture` ([modules/services/README.md](../modules/services/README.md)); `CollaborationSuite` for the unsupported claim |
| 15:00 | Terraform plan [18] | the plan summary and SHA-256 `34a621d3…6efb` ([phase-12 human-gate.md](agent-runs/phase-12/human-gate.md)) | same |
| 16:00 | **L** CloudWatch dashboard [19], scale-out and scale-in [20] | the experiment run | PENDING; no fallback can substitute |
| 18:00 | Failure and recovery [21] | loader rerun idempotency (0 written, 11,832 skipped) or a live failure run | local evidence in [preparation.md](agent-runs/phase-14/preparation.md) |
| 19:00 | Cleanup or inventory [22] | `scripts/cleanup.sh --env course --mode inventory` (human only) | PENDING (human) |

Video link: PENDING (human).
