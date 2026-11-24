---
description: Route a controlled, manifest-driven ScholarChain experiment to experiment-engineer
argument-hint: <experiment-manifest-path> <environment>
---

# /experiment

**Responsible agent:** `experiment-engineer`.

**Arguments:** `$ARGUMENTS` (path of a committed manifest under `experiments/`, environment).

**Availability:** cloud experiments run through `scripts/run-experiment.sh`, delivered in Phase 13, in approved environments ratified after Phase 13. Before then only local load tests and offline evaluation can run.

## Gates

1. The manifest is committed and approved by the human: hypothesis, metrics, concurrency levels, bounds, duration, cost limit, and Region.
2. No production algorithm changes during or for the experiment. Tuning mid-run invalidates it.
3. Scale-out comes from reviewed Terraform or managed-scaling policy within the approved maximum. Direct EMR scaling or termination commands are blocked, and expensive scale changes escalate to the human.
4. No agent runs `terraform apply` or `destroy`. A human applies the infrastructure.
5. Raw results are immutable after collection, and failed runs are kept.

## Work order to issue

Use the experiment-engineer agent to execute the approved manifest `<experiment-manifest-path>` in `<environment>`. Record commit SHA, dataset snapshot, configuration, resource limits, start and end time, Region, and run IDs. Collect raw metrics into `experiments/`. Derive plots and tables reproducibly. Return the standard report with results, costs, failures, and limitations.

**Post-gate:** for elasticity runs, at least one scale-out and one scale-in event is shown, metrics share synchronized timestamps, and raw data is preserved.
