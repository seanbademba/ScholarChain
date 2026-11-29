# Phase 14 preparation: combined independent review

Reviewer: code-reviewer (read-only). Baseline HEAD 6045e5e, uncommitted Phase 14 preparation tree. Stored by the orchestrator on 2026-11-29.

**Scope:**
- pipeline-record repair (round 2);
- loader code (services);
- storage `listBeforeGet` and bounds;
- rag bounds;
- loader Terraform, EMR enrichment and the ER heap;
- `run-bounded-pipeline.sh` (`--stage load`, `--sample-set`);
- the enriched dataset set and the dataset scripts.

## Verdict: APPROVE

There are two important findings to fix, or to handle by procedure, before the course pipeline run. Neither is a safety, IAM, ownership or record-integrity defect.

## Findings

| # | Severity | Location | Finding | Owner |
|---|---|---|---|---|
| 1 | important | `scripts/run-bounded-pipeline.sh:500`, `:508` | The local stage runs ER via `sbt -batch ... entityResolution/runMain` with no heap setting. The enriched set ran out of memory at the default heap, and the ladder shows 3g and 4g also fail. A local `--sample-set enriched-2026-11-29` run would end `FAILED reason=entity-run`. The env-matrix stubs sbt, so it cannot catch this | infra-engineer |
| 2 | important | `infra/terraform/emr-pipeline.sh:9`; `scripts/run-bounded-pipeline.sh:542`, `:565-591` | The course snapshot label is always `phase12-bounded`, whatever five inputs are staged. `--sample-set` is optional for course, and without it the record has only ETag and versionId, with no sha256 or set id. This weakens provenance. Fix: make `--sample-set` mandatory for course, or derive the label from the staged checksums. Interim: always pass `--sample-set enriched-2026-11-29` | infra-engineer |
| 3 | nit | `scripts/run-bounded-pipeline.sh:413-428` | `verify_vectors` passes if any of the 5 indexes holds at least one vector, from any run. This is weak evidence of ingestion | infra-engineer |
| 4 | nit | `infra/terraform/emr-pipeline.sh:25` | Stale comment referring to `SC_PIPELINE_INPUTS`, which does not exist | infra-engineer |
| 5 | nit | `scripts/run-bounded-pipeline.sh:14-15` | The header says that without `--sample-set` "both stages behave as before". Course now needs all five `raw/bounded/*` inputs | infra-engineer |
| 6 | nit | `datasets/scripts/common.sh:15`, `linkage-stats.sh:8`, `validate-manifest.sh` vs `run-bounded-pipeline.sh:135` | The set-name rules disagree: the dataset scripts allow dots, `a--b` and a trailing `-`. This fails closed | dataset-engineer / infra-engineer |
| 7 | nit | `datasets/scripts/lean-openalex-*.jq` | Absent fields become explicit `null`. This is harmless (`J.str` maps null to None), but the key set is not byte-identical to the source. Values are copied unchanged, and every field `OpenAlexNormalizer` reads is kept | dataset-engineer |
| 8 | nit | `modules/storage/src/test/.../StorageContractSuite.scala:168-187` | The rewritten UTF-8 test still tests bytes versus characters. "Nothing written" is still covered by the property-column test, but no longer through `stage` for the CSV byte bound | storage-engineer |
| 9 | pre_existing | `scripts/run-bounded-pipeline.sh:173` | A failed `jq ... >"$record"` could leave a partial record. Not reachable on the new paths | infra-engineer |

## Verified read-only by the reviewer

- **Constitution and ownership**
  - No `.claude/**`, `CLAUDE.md`, `docs/agents.md` or `.mcp.json` changes. `validate-agent-files.sh --all`: 0 failures.
  - Every changed path maps to its single owner. Who performed each write rests on the hooks and the owner reports.
- **Test marker:** `2026-11-29T22:25:03.332781Z tests=525` is fresh. Only `infra/terraform/{loader.tf, environments/course.tfvars, tests/phase12.tftest.hcl}` and `target/**` are newer, and the gate counts none of them. No probe files remain.
- **IAM, `loader.tf`:**
  - 7 Allow statements, no `*` resources, no PassRole.
  - Object grants are scoped to the run prefixes.
  - The prefix-conditioned ListBucket covers every exact-key probe. This assumes IAM `StringLike` `*` matches `/`, which is standard but not tested against AWS.
  - The DynamoDB, Neptune, S3 Vectors and Bedrock grants match the SDK calls.
- **Missing versus denied:** 403 is never read as missing. `listBeforeGet` is wired only for the semantic store and is tested.
- **Networking unchanged:** no security-group changes, no public IP, EFS read-only through the access point.
- **Script safety:**
  - Records are written create-only under `reports/deployments/<env>/` with `set -C`.
  - Nothing runs apply or destroy.
  - A repeated `--env` is refused and tested.
  - The load stage writes exactly one record on every exit.
  - `bash -n` passes on all 8 changed scripts.
- **Verification keys and bounds:** they match the code. The boundary tests exist.
- **Data:**
  - The committed samples are unchanged.
  - The set's input sha256 values match `checksums.sha256` and the manifest.
  - Provenance and licences are recorded in the manifest.
  - Identical `fetch-log.tsv` hashes are not duplication.

## Taken from reports, not verified by the reviewer

- `sbt check` exit 0, 525 passed.
- `check.sh` static ok: env-matrix 407/0, Terraform 7/7.
- `validate-manifest.sh` 95 PASS, self-test 11/11.
- The fake end-to-end load: 11,832 unique vectors, 0 rewritten on rerun.
- The memory and ER heap measurements.
- That the final `check.sh` ran after the last `loader.tf` edit.
- The infra-engineer reading that the Neptune bulk loader needs no PassRole.

## Process items (human acknowledgement)

- **Guard false positives.** Agents redid blocked steps on their own files with the Edit tool or literal paths, and disclosed every case. The reviewer judges this acceptable, but strictly the rule says to report a block, not retry it, so the human may want to confirm the practice.
- **rag-engineer probe deviation.** A temporary test-only probe ran without first being shown, which breaks the human's rule. It is deleted, its log shows only measurement output, and the 525-test check later ran on a tree without it. Its contents cannot be verified.

## Risks noted

- **EMR primary memory.** ER `-Xmx6g` on the m5.xlarge primary is tight: 14,755 MiB of 16 GiB in the worst case, and x86_64 is untested. If the kernel kills a process for memory, it could kill a daemon rather than ER.
- **Hung loader.** The load stage never stops a task, so a hung task bills until a human stops it.
- **Deployment order.** The loader task definition exists only after a reviewed plan with the runtime, Neptune and run ids in `var.runtime` has been applied. HEAD must not change between publish and load.
- **Existing blockers.** The Bedrock applied quota is 0, and the operator identity lacks the needed permissions.

## Targeted re-review of the finding 1 and 2 repair: APPROVE

- **Finding 1 fixed.** Only the local ER step gets `-J-Xmx6g` (`run-bounded-pipeline.sh:508-512`, `:523`). The matrix asserts exactly one `-J-Xmx` (`env-matrix.sh:577-584`).
- **Finding 2 fixed.**
  - The course pipeline requires `--sample-set`. It refuses with EX_USAGE `sample-set-required` before `sc_prepare_env`, any AWS call or the spend gate, and writes no record (`run-bounded-pipeline.sh:541-546`; matrix `:625-627`).
  - The snapshot label `course-bounded-<16 hex>` is derived identically on the operator side (`:592`) and the EMR side (`emr-pipeline.sh:51,55`): same order, a newline per line, lowercase hex, 16-character truncation, same regex. Both records use it.
  - The EMR base64-to-hex decode fails closed before `hadoop jar`.
  - Records stay create-only. `phase12-bounded` and `SC_PIPELINE_INPUTS` no longer appear in the repository.
- **Nit (deferrable).** `emr-pipeline.sh:36-56` does not compare its derived label with the recorded one, so re-staging between the operator check and the EMR read is detected only afterwards.
- **Risk (UNVERIFIED).** The `head-object --checksum-mode ENABLED` support of the EMR 7.14 (AL2023, CLI v2) CLI. If it is unsupported, the step fails closed before Hadoop.
- **Marker.** `tests=525` is still fresh. No modules, project, tests or build file is newer.
- **Taken from the report.** `check.sh` static ok, env-matrix 410/0, Terraform 7/7.
- **Orchestrator note.** Appending this section with a Bash heredoc was blocked by a `secret-read` false positive, because the heredoc text read as a glob. The same append was made with the Edit tool, as the human allows for confirmed false positives.
