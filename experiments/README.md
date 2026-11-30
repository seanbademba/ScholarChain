# ScholarChain evaluation (Phase 15-16)

Status on 2026-11-29: **preparation only**. No live experiment has run, and no AWS call, inference or spending has happened. Measured facts that already exist are indexed in `results/existing-verified-metrics.md`. Everything else below is PENDING.

## Layout

| Path | Content | State |
|---|---|---|
| `manifests/*.json` | Experiment manifests for `scripts/run-experiment.sh` | Written, `"approved": false` |
| `benchmarks/collaboration-questions-v1.jsonl` | 27 benchmark questions with graph-derived expected facts | Written (derived, not human-labelled) |
| `benchmarks/collaboration-questions-v1.provenance.json` | Input sha256s, graph run id, output sha256 | Written |
| `benchmarks/derive-collaboration-questions.sh` | Reproducible derivation of the benchmark | Written, ran with exit 0 |
| `benchmarks/relevance-labeling-sheet-v1.csv` + `relevance-labeling-instructions.md` | Retrieval relevance labels | Blank, awaiting human labels |
| `benchmarks/answer-rating-rubric.md` + `answer-rating-sheet-v1.csv` | Usefulness and clarity ratings | Blank, awaiting human ratings |
| `results/<id>/<run-id>/` | Raw results written by `run-experiment.sh` (read-only, `SHA256SUMS`, `run-record.json`) | None yet |

**Manifest format.** The work order asked for YAML. `scripts/run-experiment.sh` accepts only JSON at `experiments/manifests/<id>.json`, with ids matching `[a-z0-9-]{1,48}` and `maxConcurrency` at most 16. The manifests are therefore JSON. The README's 50 and 100 concurrency levels are replaced by 1, 4, 8 and 16.

## Benchmark v1

- **Source:** snapshot `enriched-2026-11-29`, Spark run `run:v1:b76c2925db8650ffe11bdaac53b383c392dc6fd2b637aea780047170e201be3c` (local scratch outputs, codeVersion `dirty-phase14-enriched`).
- **Question mix:** 4 coauthor lookup, 4 distinct-coauthor count, 3 shortest path, 3 community, 3 bridge, 3 k-core, 3 temporal, and 4 that should be abstained on (unknown researcher, out-of-window year, unsupported attribute, false premise).
- **Expected values** are `derived-from-graph-run` by the selection rules in the script header. They test agreement with the graph, not truth about the world, and are not human labels. `humanReviewed` is false on every row.
- **Self-checks** (all true): the edge count equals `distinctCoauthorCount` for questions 1-8, and the community member count equals the community size for questions 12-14. The unknown name had 0 label matches.
- **Subjects** have names that are unique among researcher nodes (303 names are duplicated). Where a non-unique name had to appear, its ORCID id is attached.
- **Regenerate:** `bash experiments/benchmarks/derive-collaboration-questions.sh <graph-root> v1-b76c…e3c <new.jsonl> <new.provenance.json>`. The script refuses to overwrite and refuses to run if the input sha256s differ. Compare them with the provenance file.

## Evaluation groups

For each group: inputs, command, raw output, metrics, freezing rule, threats to validity.

### 1. Entity resolution

- **Inputs:** human ER labeling queue `docs/agent-runs/phase-05/gold-review/` (210 pairs: 185 researcher, 25 work; 108 held out and 102 development; target at least 200 determinate judgments). Policy `er-policy-v1` (accept 0.92, reject 0.35), baseline `08722fd2…`.
- **Measured (silver):** see `results/existing-verified-metrics.md` items 1-5.
- **Command, after labeling** (exactly as in `docs/agent-runs/phase-05/gold-review/evaluation.md`):
  1. Save the completed workbook and export the **Review** sheet as CSV UTF-8 (all 210 pair ids, header kept).
  2. In Bash from the repo root: set `export_csv=<absolute path>`, then run the "Validate and score the human export" block. It checks the frozen-input hashes (`shasum -a 256 -c docs/agent-runs/phase-05/gold-review/frozen-inputs.sha256`), copies and hashes the export, then runs the inline Python validator and scorer. The scorer needs at least 200 reviewed rows and prints held-out and development precision, recall, F1, coverage and confusion by kind, for production and ORCID-hidden decisions, plus production path breakdowns. It writes `gold-labels.csv` and `heldout-errors.csv`.
  3. With JDK 17, in the same shell and `work` directory: run the "Replay and cross-check" block (Hadoop `PipelineTool`, then ER `Main --gold-labels`). Then check `cmp` of the queue and the native `## Gold evaluation` section.
  4. Inspect at least 10 false positives and 10 false negatives per category, and archive the hashes, the reviewer and the reports.
- **Raw output:** the scorer stdout and the two CSVs in the `mktemp` work directory. Copy them to `results/er-gold/<date>/raw/` and make them read-only.
- **Freezing:** hash the human export before joining predictions. No tuning on held-out data.
- **Threats:** the queue oversamples disagreements and silver errors; the policy was developed with ORCID silver in view; work negatives are scarce; there is a single reviewer.

### 2. Graph correctness

- **Inputs:** the Spark run above.
- **Measured:** known small-graph tests (item 8); invariant-free runs and counters (items 7 and 9); `agrees=true` self-checks in the benchmark.
- **PENDING:** referential integrity, duplicate rate, orphan rate, coauthor-edge support rate and a sampled provenance audit as a committed script over the frozen run (local, free). The sampled audit needs about 20 edges checked by a human against source records.
- **Threats:** the run used dirty code (`codeVersion dirty-phase14-enriched`); the outputs are in ephemeral scratch (only checksums are committed); one window only, so the temporal output is empty; the corpus is 57% SIGIR.

### 3. Retrieval

- **Inputs:** benchmark v1 and `manifests/exp-e-retrieval-modes.json` (27 questions x 3 modes = 81 requests, top 10).
- **Command:** `scripts/run-experiment.sh --env course --manifest experiments/manifests/exp-e-retrieval-modes.json --approved-sha256 <hex>`. **PENDING AWS.**
- **BLOCKED:**
  - The runner `experiments/runners/retrieval-modes.sh` is not written.
  - Neither `POST /v1/query` nor `modules/rag` exposes a graph-only / vector-only / fused switch. A retrieval-mode evaluation hook is needed from rag-engineer, and from service-engineer if it goes through the API. Without that hook the modes can't be compared.
- **Raw output:** `results/exp-e-retrieval-modes/<run-id>/raw/`.
- **Metrics:** Recall@5/10, P@5/10, MRR, nDCG@10 from the human labels (`relevance-labeling-instructions.md`).
- **Freezing:** labels are pooled and blind to the mode, and hashed before join.
- **Threats:** the pooled-recall denominator, a single labeler, 27 questions (wide CIs: report a bootstrap over questions), and no OpenSearch tier.

### 4. Answer quality

- **Inputs:** frozen answers from `exp-d-query-load-c1` (or a dedicated pass) for the 27 questions.
- **Automatic metrics** (script PENDING): identifier and numerical accuracy against `expected`; coauthor-edge, path and supporting-work validity (every cited work id and edge exists in the run); claim support rate and contradiction rate from the system's verification output; abstention precision and recall on the 4 abstain items versus the 23 answerable ones.
- **Human:** `answer-rating-rubric.md`, by a rater independent of the generating prompt.
- **PENDING AWS and paid inference** (Bedrock is not authorized).
- **Threats:** the expected values are graph-derived (circular for graph errors); there are only 4 abstain items; LLM nondeterminism. Repeat at least 3 times if budget allows.

### 5. Performance and elasticity

- **Manifests:** `exp-a-emr-baseline`, `exp-b-emr-burst`, `exp-c-embedding-backlog`, `exp-d-query-load-c{1,4,8,16}`, `exp-f-failure-recovery`, and `exp-d-query-load-local-c4` (local runner dry run).
- **Declared cost bounds:** at most $16 in total across the course manifests, against the $25 gross ceiling and the $18 shutdown threshold. The real spend gate is `sc_spend_gate` in the script.
- **Command:** `scripts/run-experiment.sh --env <env> --manifest experiments/manifests/<id>.json --approved-sha256 <hex>`. **PENDING AWS.**
- **Runners not yet written** (experiment-engineer, next work order): `load-tests/query-load.sh`, `load-tests/embedding-backlog.sh`, `load-tests/failure-recovery.sh`, `experiments/runners/emr-observe.sh`. Each must enforce `SCHOLARCHAIN_EXPERIMENT_MAX_REQUESTS` and `_MAX_CONCURRENCY`, and write only to `$SCHOLARCHAIN_EXPERIMENT_OUTPUT_DIR`.
- **EMR (A, B):** the pipeline run itself goes through deploy-engineer's `run-bounded-pipeline.sh`. The A/B runners only observe metrics read-only (`PIPELINE_RECORD` is a PENDING placeholder).
- **Experiments C and F** write to SQS (enqueue chunks, a poison message). This is a cloud write that needs explicit human approval.
- **Metrics:** p50/p95/p99, throughput, error rate, task counts, CPU and memory, throttles, scaling delay, drain and recovery time, cost. The gate needs at least one scale-out and one scale-in event.
- **Freezing:** the runner output is made read-only with `SHA256SUMS` and `run-record.json` (commit, limits, start and end, Region, run id). Failed and timed-out runs are kept.
- **Threats:** small concurrency (16 max); cold starts; the shared course account; CloudWatch 1-minute resolution.

### 6. Agentic software factory

- **Inputs:** `docs/agent-runs/phase-*/`, git history.
- **PENDING:** the counting script was not written in this session (time stopped). The counting rules it should use:
  - **BLOCKED-ON events:** `STATUS: BLOCKED-ON` fields and "Owner report BLOCKED-ON" rows, excluding `prompt.md` and work-order files, which contain instructions rather than events.
  - **Reviewer findings by severity:** in `*review*` files, table rows with a CRITICAL/HIGH/MEDIUM/LOW/INFO cell, numbered or bulleted severity items, and bullets under a `**SEVERITY**` heading. Exclude resolution-tracking rows.
  - **First-pass acceptance:** the first `VERDICT:` per review report.
  - **Repair rounds:** `repair-*.md` files per phase (Phase 1 rounds 1-10 are in its amendment log).
  - **Hook blocks:** lines citing a guard rule id or "guard false positive".
  - **Human interventions:** `human-gate.md` files, commits whose subject starts with `phase-NN human:`, and "Human decision" entries.
  - **Matched lines:** every matched line goes to the raw output for audit.
- **Known limits:** heterogeneous report formats, and mentions are not events. Expect over- and under-counts and audit them by hand.
- **Raw-scan observations from this session:** the token `STATUS: BLOCKED-ON` appears 365 times across all evidence, including the Phase 1 archive and instructions, and `VERDICT: REQUEST_CHANGES` 15 times versus `VERDICT: APPROVE` 19 times. These are unaudited raw token counts, not event counts. Do not report them as metrics.

### 7. Reproducibility

- **Measured:** `sbt check` 525 tests, env-matrix 410/0, Terraform tests 7/7 (items 13-14); the end-to-end local load and idempotent rerun (item 11); the benchmark regenerates from the script with checksummed inputs.
- **PENDING:** a clean-checkout build on a fresh clone; replay of the bounded pipeline; deployment from the approved plan (Phase 14, human); regeneration of the tables and plots, which needs the derivation scripts above.
