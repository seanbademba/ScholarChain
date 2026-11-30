# Phase 16 evaluation preparation: experiment-engineer report (summary)

2026-11-29, written while the human was away and finalized when they returned. Nothing ran on AWS: no inference, no spending. No live result is claimed.

## Files created (all under `experiments/`)
- `README.md`: methodology. Groups 1-6, ER gold scoring steps, factory-metric counting rules.
- `benchmarks/derive-collaboration-questions.sh`. It ran with exit 0 against scratch Spark run `run:v1:b76c2925…201be3c`.
- `benchmarks/collaboration-questions-v1.jsonl`: 27 questions. The mix is 4 coauthor lookup, 4 coauthor count, 3 shortest path, 3 community, 3 bridge, 3 k-core, 3 temporal and 4 to be abstained on. Expected answers are `derived-from-graph-run`. Every row has `humanReviewed=false`.
- `benchmarks/collaboration-questions-v1.provenance.json`.
- `benchmarks/relevance-labeling-sheet-v1.csv` (blank) and `relevance-labeling-instructions.md`.
- `benchmarks/answer-rating-rubric.md` and `answer-rating-sheet-v1.csv` (blank).
- `results/existing-verified-metrics.md`: 15 measured items, each with its source path and run ID.
- `manifests/*.json`: 10 manifests, all `"approved": false`. Declared cost is $16 across the course manifests. Concurrency is at most 16, the cap in `run-experiment.sh`.

## Deviations
- The manifests are JSON, not YAML, because `scripts/run-experiment.sh` accepts only `.json`. The query-load levels are 1, 4, 8 and 16.
- One guard block: `unresolvable-write-target` on a `manifests/$1.json` redirect. The agent then wrote each manifest with the Write tool at a literal path. This is a confirmed false positive and not a bypass; the variable path was the only issue.

## PENDING
- Retrieval-mode comparison (graph-only, vector-only, fused). No mode switch exists in `modules/rag` or `/v1/query`. Blocked on rag-engineer and service-engineer.
- The runner scripts under `load-tests/` and `experiments/runners/`. They are not written, so no manifest can execute.
- The factory-metrics counting script. Only the rules exist. The raw token counts are not event counts.
- Answer quality, the graph-integrity audit, performance and elasticity, ER gold metrics, and clean-checkout replay. These need AWS, human labels or both.

## Risks
- The scratch Spark outputs are ephemeral; only their sha256 values are committed.
- The code version is labelled `dirty-phase14-enriched`.
- There is only one time window, so the temporal output is empty.
- The expected answers are computed from the graph itself, so they cannot detect errors in the graph.
