# Fallback infrastructure: infra-engineer report (summary)

2026-11-29. Local and offline only. No plan against the real account, no apply, no AWS calls except the AWS documentation lookups.

## Validation
- `terraform fmt -check` and `validate`: OK.
- `terraform test`: 16 passed, 0 failed. 9 are new in `tests/model_proxy.tftest.hcl`.
- `scripts/check.sh --env local --scope static`: ok. env-matrix 412/0. The model-proxy gate was skipped because the directory is absent.
- No tfsec or checkov run.

## Changes
- **A1 repaired.**
  - New role `-ecs-loader-execution`: ECR auth, pull from the jobs repo only, loader log streams only, and **no Secrets Manager** access.
  - The loader log group was removed from the shared execution role.
  - `run-bounded-pipeline.sh --stage load` refuses (`loader-roles`, exit 67) unless the task definition uses exactly `-ecs-loader` and `-ecs-loader-execution`.
- **Operator policy** in `infra/operator/{operator-policy,operator-trust}.json`: 24 statements, placeholders only.
  - PassRole is limited to the two loader roles, with `iam:PassedToService`.
  - A2: the staging statement is renamed with Sid prefix `RemoveAfterStepC…`.
  - A3: `aws-portal:ViewBilling` dropped.
  - A4: `aws:MultiFactorAuthAge < 43200` added.
  - `lambda:GetFunction` added on the two function ARNs, with an explicit Deny on invoke, code or config changes, function URLs, permissions and concurrency.
- **Model proxy**, in `model-proxy.tf` behind `enable_external_model_proxy` (default false, true in course).
  - Two non-VPC Lambda functions. One role per function, each with its own log group and only its own secret.
  - Two empty secrets.
  - A Lambda interface endpoint, only when the runtime is on. It has private DNS, a security group allowing query and jobs on 443, and an endpoint policy limited to invoke on the two ARNs by `-ecs-query` and `-ecs-loader`.
  - Invoke on the exact unqualified ARNs: the loader gets embed, the query role gets embed and synthesize.
  - Provider environment variables, with Bedrock as the default.
  - Cross-variable validations.
- **Scripts.**
  - `package.sh` builds the zip with `lambdas/model-proxy/build.sh` when present and records `modelProxy` in the package manifest.
  - `check.sh` gains a model-proxy test gate.

## Feasibility (AWS docs)
- The interface endpoint supports Invoke with private DNS.
- Payloads up to 6 MB; zip up to 50 MB.
- Non-VPC Lambda has internet egress. Vendor reachability is not tested live.

## Cost
About $0.20-0.35 gross, worst case about $1.1. The PrivateLink rates are UNVERIFIED.

## Update v1.1 (2026-11-29, human decision "Grant jobs access")
The `-ecs-jobs` task role now has invoke on both exact ARNs, and it is a principal in the endpoint policy, so the policy now allows query, jobs and loader. terraform test passed 16/0, and a negative control failed against the old config. This supersedes the "query and loader" wording above and closes open item 1.

## Open items
1. **Jobs role contract gap.** `ServiceMain` builds an embedder and a synthesizer for the jobs service too, so async jobs would get AccessDenied under the Lambda providers. The contract grants query only. Needs a human decision.
2. **Reserved concurrency.** Before plan (a), check read-only that `UnreservedConcurrentExecutions` is at least 104. If it is lower, set `model_proxy_reserved_concurrency = -1` or request a quota increase.
3. Run `scripts/package.sh` with `build.sh` present before plan (a). The zip must not change between plan and apply.
4. The `runtime.embedding_revision` overlays become `voyage-4-lite-256-v1`.
5. Remove the `RemoveAfterStepC…` statement after step (c).
6. Set the secret values out of band.

## Residual risk
- A run-task command override can still run code as the loader task role, which can invoke embed and so spend Voyage tokens, bounded by concurrency. It can no longer reach any secret.
- The endpoint policy's `aws:PrincipalArn` behavior is UNVERIFIED live.
