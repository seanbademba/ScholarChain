# Phase 12 independent review

## Initial review

Independent Codex `code-reviewer` run `phase12_review` returned **REQUEST_CHANGES** for the local scope. The reviewer inspected the untracked infrastructure and script artifacts using read-only commands and the safe Git wrapper. No builds or tests were run by the reviewer. The reviewer read the actual log for the two passed mock-provider plans and the Trivy output.

| Priority | Finding routed to infra-engineer |
| --- | --- |
| P1 | EventBridge cannot use SQS-managed encryption for its target and dead-letter queue. Use a compatible customer-managed key and document the required external key policy. |
| P1 | ECS `DescribeTaskDefinition` does not support per-resource IAM scoping. Isolate the read action and scope `DescribeServices` to the exact service ARNs. |
| P1 | Unconditional stateful-resource protections prevent a single course teardown plan. Define separate compute shutdown and protected-data retirement paths with inventory and explicit human approval. |
| P2 | Immutable ECR publication cannot resume when a subset of role tags already exists. Add verifiable or fail-closed recovery. |
| P2 | The shared scalar task count prevents independent bounded sizing. Provide per-role sizing or document a later controlled path. |

The reviewer cross-checked routing and ports against the three Phase 10 runtime roles, operational/state DynamoDB layout against storage contracts, all five vector indexes, EFS snapshots and private endpoint rules. The external encryption and ingress choices, live IAM and network behavior, costs and authenticated plan remained pending.

## Repair re-review

The same independent reviewer returned **APPROVE** for locally verifiable Phase 12 scope and reported no remaining blocking code findings. It checked the supplied CMK-backed, SourceArn-fenced EventBridge queues, regional ECS task-definition read split, exact service IAM scopes, staged cleanup, digest-checked immutable ECR retry, per-role zero/one task limits, separate EMR revision, and fail-closed input size check. The reviewer read the actual final output for three passing mock plan cases, nine syntax checks, ownership/whitespace checks and the Trivy summaries, without editing files or rerunning tests. Prerequisites for the external CMK policy and staged, human-controlled cleanup are archived in [backend and cost controls](backend-and-cost.md).

The overall status remains **BLOCKED-ON** the authenticated AWS plan and human plan sign-off. The reviewer called out live IAM/network behavior, scanner exceptions, costs and cleanup as remaining human/live verification items. The live multi-replica experiment remains reserved for its authorized later phase.

The reviewer separately inspected the final Spark A1 staging repair and the fresh syntax and secret-scan output. **APPROVE** for local scope stands. Live EMR, HDFS and Spark remain pending.
