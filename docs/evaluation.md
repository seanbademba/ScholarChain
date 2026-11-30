# Evaluation

Status: Phase 17 methods skeleton (2026-11-29). The experiment manifests, load generators and raw-result layout are owned by experiment-engineer and described in [experiments/README.md](../experiments/README.md). That file was being prepared in parallel and did not exist when this draft was written. This document does not duplicate it. Every result below cites its evidence. Everything else is PENDING.

## 1. Methods overview

| Evaluation | Method | Raw evidence | Status |
|---|---|---|---|
| Entity resolution | Silver labels from ORCID; ORCID hidden from the features; threshold sweep; calibration; error analysis | [er-evaluation-final.md](agent-runs/phase-05/er-evaluation-final.md) | Silver results below; **gold PENDING (human)** |
| Graph analytics | Known-graph tests with exact answers; full-run invariants | [phase-06 agent-report.md](agent-runs/phase-06/agent-report.md) | Local only; distributed EMR run PENDING (live AWS) |
| Retrieval | Synthetic two-coordinate vectors with a known nearest neighbour (interface only) | [modules/rag/README.md](../modules/rag/README.md) | Real embedding quality PENDING (live AWS) |
| Answer and claims | Schema and citation validation, unsupported-claim withholding, injection cases | `CollaborationSuite`, `CollaborationBenchmarkSuite`, [phase-11 test-report.md](agent-runs/phase-11/test-report.md) | Stub model only; live PENDING (live AWS) |
| Performance and elasticity | EMR managed scaling 2 to 4 nodes; query load | [experiments/README.md](../experiments/README.md) | PENDING (live AWS) |
| Factory | Phase reports, review verdicts, repair counts, hook blocks | `docs/agent-runs/phase-NN/` | Partly summarized in the [final report](../reports/final-report.md) section 19 |
| Reproducibility | Byte-identical jar rebuilds; rerun equivalence | [phase-13 agent-report.md](agent-runs/phase-13/agent-report.md); [phase-04 agent-report.md](agent-runs/phase-04/agent-report.md) | Local only |

## 2. Test counts (repository)

`JAVA_HOME=<corretto 17> sbt check`: exit 0, **525 tests passed**, marker `2026-11-29T22:25:03.332781Z tests=525`, at commit `d1ec696` ([phase-14 ratification.md](agent-runs/phase-14/ratification.md)). This was not rerun for Phase 17, by instruction.

## 3. Entity resolution: silver results (Phase 4/5 sample, policy er-policy-v1)

Source: [er-evaluation-final.md](agent-runs/phase-05/er-evaluation-final.md). Labels are **SILVER** (derived from ORCID). Thresholds: accept 0.92, reject 0.35.

| Measure (ORCID hidden) | Value |
|---|---|
| Pairs | 26,762 (25,700 positives, 1,062 negatives) |
| False positives on all negatives | 11 of 1,062 = 1.0% |
| False positives, same-name homonyms | 9 of 32 = 28.1% |
| False positives, variant names | 2 of 1,030 = 0.2% |
| Precision / recall / F1 | 0.997 / 0.127 / 0.225 (recall on decided pairs 0.661) |
| Abstention rate | 0.779 |
| Work-resolution proxy (title ≥ 0.9, year gap ≤ 1, DOI hidden) | precision 1.000, recall 0.924 (TP 416, FN 34) |

Threats to validity, stated in the source:
- 96.0% of the pairs are positives, so precision is weakly informative.
- The rules were tuned with the silver data in view (leakage), so these figures are not a held-out estimate.
- The adjudicator always abstains: 284 pairs are unresolved because of it, and 7,789 are unresolved with "budget exhausted".
- The negative sets are small, so the intervals are wide.

The evaluation used the earlier 702-work sample. It has not been rerun on the enriched set (591,954 decisions): PENDING (owner: entity-resolution-engineer, if requested).

**Gold labels:** 210 review-queue pairs are blank. A human review worksheet exists under `docs/agent-runs/phase-05/gold-review/`. That directory is untracked, and no labels were read or used here. PENDING (human).

## 4. Graph analytics (local)

Phase 6 full run, earlier sample, 2019-2024 window: 999 researchers; 4,379 edges; 45 components, the largest with 737 nodes; 112 communities; maximum coreness 32 ([phase-06 agent-report.md](agent-runs/phase-06/agent-report.md)). On the enriched set: 4,013 researchers, 19,709 coauthor edges and 412 communities ([data-lineage.md](data-lineage.md)). The bridge measure is the participation coefficient, not betweenness (a documented limitation).

## 5. PENDING sections

- Retrieval quality (recall@k on held-out queries), answer groundedness and the unsupported-claim rate on live Bedrock: PENDING (live AWS).
- Elasticity scale-out and scale-in timings, latency percentiles, plots, uncertainty: PENDING (live AWS; experiment-engineer).
- Cost actuals: PENDING (live AWS; the human reads the billing data).
