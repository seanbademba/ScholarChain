# Combined review: operator policy (Part A) and rubric audit (Part B)

code-reviewer, read-only, 2026-11-29. Overall status: COMPLETE. This is a summary of its final report.

## Part A: verdict APPROVE, with conditions
Policy under review:
- `scratchpad/operator-policy.json`: 23 statements;
- `scratchpad/operator-trust.json`.

Every resource name matches Terraform, and every AWS call in the scripts is covered. Every ARN is pinned to us-east-1 and the account. There are no IAM create, put, attach or update actions.

| ID | Sev | Finding | Route |
|---|---|---|---|
| A1 | MEDIUM | `LoaderRunTaskOnProjectCluster` plus `LoaderPassTaskAndExecutionRoles` plus `LoaderReadResultLine` together allow an `ecs run-task --overrides` call that sets taskRoleArn to the execution role. That role can read secrets (`identity.tf:42-45`), and the result can be read back through FilterLogEvents. This gets around `DenySecretValuesAndSecretChanges`. A command override also runs arbitrary code with the loader role. | Fix: a dedicated loader execution role with no secret grant (`loader.tf:127`), and PassRole limited to that role and `-ecs-loader`. Otherwise the human records a risk acceptance. |
| A2 | LOW | `LakeStageBoundedInputsAndEmrRelease` lets the operator overwrite the EMR artifacts. | Remove after step (c). `<REV>` must be the real revision. |
| A3 | LOW | `aws-portal:ViewBilling` on `*` is probably unneeded (UNVERIFIED). | Drop unless `describe-budget` fails. |
| A4 | LOW | Trust policy: consider adding `aws:MultiFactorAuthAge` < 43200. | infra-engineer or human |
| A5 | INFO | The role is created outside Terraform, a constitutional exception. Record the human decision. | human |
| A6 | INFO | `ecr:GetDownloadUrlForLayer` and `kms:Decrypt` on the state key may be needed (UNVERIFIED). | Watch for denials. |

## Part B: rubric (state on disk)

| Category (pts) | Class | Est. loss now |
|---|---|---|
| Factory (3.0) | PARTIAL: evidence gaps in phases 06, 12, 13 and 14; per-agent README catalog PENDING | -0.4 to -0.8 |
| Dataset (1.0) | MET | 0 to -0.1 |
| Hadoop (2.0) | PARTIAL / PENDING-LIVE: EMR | -0.5 to -0.8 |
| ER (1.5) | PARTIAL: silver labels only, gold blank | -0.4 to -0.7 |
| Spark (3.0) | PARTIAL / PENDING-LIVE: temporal output empty (one window) | -0.8 to -1.3 |
| Storage (1.5) | PENDING-LIVE | -0.75 to -1.5, plus Neptune and S3 Vectors -2 each if absent |
| Runtime (2.0) | PARTIAL / PENDING-LIVE: Bedrock | -0.5 to -1.0 |
| APIs (1.0) | MET (local) | -0.1 |
| Terraform (1.5) | MET (plan) | -0.1 to -0.2 |
| Automation (0.5) | MET | 0 |
| Elasticity (1.0) | MISSING / PENDING-LIVE: runners not written | -1.0, plus up to -1.5 |
| Evaluation (1.0) | PARTIAL: no retrieval-mode switch | -0.5 to -0.7 |
| Docs and demo (1.0) | PARTIAL: video, name and tag pending | -0.3 to -0.5 |

Estimated loss by scenario:
- Tier C (no cloud): about -9 to -13, with a README:3050 risk of zero for absent core functionality.
- Tier B (cloud without Bedrock): about -3 to -4.5 below Tier A.

## Follow-up checks
- **Links:** all relative links in `docs/*.md`, the README overview and `reports/final-report.md` resolve.
- **Claims:** no claim implies a live AWS run, a human label or a Bedrock output. Two minor figures are uncited: "11 scoped IAM roles" (`docs/threat-model.md:18`) and "$3-6 retained".
- **Hygiene:** no 12-digit IDs, emails or secrets in the new text files.
  - `review-worksheet.xlsx` metadata was not inspected (binary). Check its author field before committing.
  - The README diff is +34 lines of overview only.
  - No ownership violations.
  - The test marker is unaffected, because no relevant source changed.

## Gaps closed by the orchestrator after the review
`phase-12/commit.txt` and `phase-13/commit.txt`, recorded from `git log`.
