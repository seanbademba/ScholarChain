# ScholarChain Phase 14 deployment handover (infra-engineer, 2026-11-29)

All four items are ready, but three things must happen before any script can run:
- **The working tree must be clean.** Today it is not, so every script would refuse.
- **The order has to change.** In the order as written, (b) and (d) need run IDs that only (e) produces.
- **Bedrock quotas need a Support case.** The documentation says on-demand quotas cannot be raised through Service Quotas.

I changed no repository files and made no AWS mutation. The guard blocked two of my lookups (end of report); neither stopped a deliverable.

## 0. Three blockers before step (a)

**B1. The tree is not clean.** `git status` shows two untracked paths, and every operator script refuses with `REFUSED ... reason=dirty-tree` (exit 67):
- `docs/agent-runs/phase-05/gold-review/`
- `docs/agent-runs/phase-14/contingency-and-bedrock-request.md`

The only untracked paths the scripts tolerate are new files under `reports/deployments/`, `reports/releases/` and `experiments/results/`. Storing this report under `docs/agent-runs/phase-14/` makes the tree dirty again.
- **Option A (recommended):** the human commits the evidence before packaging, and the deployment revision becomes that commit. Define `REV=$(git rev-parse HEAD)` after that commit. The code and infrastructure are identical to `78a9422`.
- **Option B:** move the untracked files out of the repository for the whole window, so `REV=78a94227f596324de96a9885e0db26a2d93031df`.
- **Either way:** no commit and no new non-record file in the repository until quiesce. Any HEAD change breaks the revision checks (`artifact_revision`, `emr.revision`, the image tag and every `sc_plan_matches`). The orchestrator must hold its evidence in scratch until the end.

**B2. The order needs adjusting.**
- `deploy.sh --stage publish` only accepts a zero-task staging plan (`enable_runtime=true`, every desired count 0).
- `enable_runtime=true` needs `var.runtime` with the Spark and ER run IDs. Those exist only after the EMR pipeline runs.
- So (d) splits into d1 (EMR plus Neptune) and d2 (runtime, zero tasks, real run IDs), and (b) runs after (e).
- Executable order: 0 → a → c → d1 → e → d2 → b → f → g → h.

**B3. Bedrock quotas are applied at 0** (orchestrator read-only listing). Steps f (vectors) and g (synthesis in the smoke test) cannot succeed until they are raised. Start section 4 now.

## 1. Operator identity

**What it is.** A new IAM role, `scholarchain-course-operator`, that the human assumes with MFA. The trust policy is below; set `MaxSessionDuration` to 14400.

- **It is not in Terraform.** It is a bootstrap identity, like the planning user and the state bucket. CLAUDE.md says all AWS infrastructure goes through Terraform, so the human must either accept this as a bootstrap exception or have me add it to Terraform later. That later version would be created and destroyed by the stack it operates.
- **Do not set `deployment_operator_arn` or `loader_operator_arn`.** The Terraform roles they create lack the state read, budget, run-task and S3 head rights the scripts need, and setting them would add IAM changes to every plan.
- **Apply is not covered.** Terraform apply needs a separate, broader admin identity that the human uses personally: state write, lock, and creating IAM, KMS, VPC, EMR, Neptune and every other resource. Use the same admin identity for IAM changes, putting secret values, budget notifications and quota requests. This policy deliberately does not cover any of them.
- **`scripts/plan.sh` stays with the existing read-only planning user** (profile `scholarchain`: ReadOnlyAccess plus `ScholarChainCourseStatePlanning`). Plan refresh reads every managed resource type and writes the `.tflock` object, and the operator role should do neither.
- **`scripts/cleanup.sh` (human-only, read-only) also runs under the planning profile.** It calls `tf state list`, tagging `get-resources`, ECS/EMR/EC2/Neptune describes and `ce get-cost-and-usage`. Whether ReadOnlyAccess covers `ce` and the `s3vectors` refresh reads is UNVERIFIED. If a plan fails with AccessDenied on `s3vectors:Get*`, add a scoped read statement to the planning user.

**Actions each script calls** (course environment; taken from the script source):

| Script / stage | AWS calls | IAM actions |
|---|---|---|
| every course script (`lib.sh`) | `sts get-caller-identity`; `terraform output` (state read) | none for STS; `s3:GetObject` on the state key, `s3:ListBucket` |
| `deploy.sh`, any stage | `ecr describe-images`, `ecs describe-services`, `ecs describe-task-definition` | `ecr:DescribeImages`, `ecs:DescribeServices`, `ecs:DescribeTaskDefinition` (`*` only) |
| `deploy.sh` publish | `ecr get-login-password`, `docker push`, `ecr batch-get-image`, `budgets describe-budget` | `ecr:GetAuthorizationToken`, the layer-upload actions plus `PutImage` and `BatchGetImage`, `budgets:ViewBudget` (+ `aws-portal:ViewBilling`, listed as a dependent action) |
| `deploy.sh` staging-verify | describes only | as above |
| `deploy.sh` secrets-check | `secretsmanager describe-secret` (metadata only) | `secretsmanager:DescribeSecret` |
| `deploy.sh` activation-check | describes, describe-secret, describe-budget | as above |
| `deploy.sh` activation-verify | describes | as above |
| `run-bounded-pipeline.sh` pipeline | `emr describe-cluster`; `stepfunctions list-executions`, `start-execution`, `describe-execution`; `s3api head-object --checksum-mode ENABLED` ×5; `s3api list-objects-v2` ×3; describe-budget | `elasticmapreduce:DescribeCluster`; `states:ListExecutions`, `StartExecution`, `DescribeExecution`; `s3:GetObject` (HeadObject) on `raw/bounded/*`; `s3:ListBucket` on `curated/phase12/*` and `graph/phase12/*`; `budgets:ViewBudget` |
| `run-bounded-pipeline.sh` load | `ecs describe-task-definition`, `list-tasks`, `run-task`, `describe-tasks`; `logs filter-log-events`; `dynamodb get-item`; `s3vectors list-vectors` (keys only); describe-budget | `ecs:RunTask` + `iam:PassRole` (loader task role and execution role, to `ecs-tasks.amazonaws.com`); `ecs:ListTasks`, `DescribeTasks`; `logs:FilterLogEvents`; `dynamodb:GetItem`; `s3vectors:ListVectors` |
| `smoke-test.sh` course | none (HTTPS to API Gateway with bearer tokens) | none |
| `archive-evidence.sh` course | only with `--cloudwatch-hours`: state read, STS, `cloudwatch get-metric-data` | `cloudwatch:GetMetricData` (`*` only) |

Pipeline start rights are `states:StartExecution` only:
- the Step Functions role (Terraform) adds the EMR step;
- the operator needs no `elasticmapreduce:AddJobFlowSteps` or `RunJobFlow`, and no PassRole for the pipeline;
- the cluster is never created, scaled or terminated by script.

The policy also has one non-script statement, `LakeStageBoundedInputsAndEmrRelease`, so the human can do step (c) under this role. Drop it if you stage with the admin identity.

**Permissions policy** (validated with `jq empty`: 23 statements, 5,421 bytes minified, under the 10,240-byte inline role-policy limit). Placeholders: `<ACCOUNT_ID>`, `<STATE_BUCKET>`, `<REV>`; Region `us-east-1`.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {"Sid": "TerraformStateReadForOutputs", "Effect": "Allow", "Action": "s3:GetObject",
     "Resource": "arn:aws:s3:::<STATE_BUCKET>/scholarchain/course/terraform.tfstate"},
    {"Sid": "TerraformStateListCourseKey", "Effect": "Allow", "Action": "s3:ListBucket",
     "Resource": "arn:aws:s3:::<STATE_BUCKET>",
     "Condition": {"StringLike": {"s3:prefix": ["scholarchain/course/*"]}}},
    {"Sid": "SpendGateBudgetRead", "Effect": "Allow", "Action": "budgets:ViewBudget",
     "Resource": "arn:aws:budgets::<ACCOUNT_ID>:budget/ScholarChain-Gross-Budget"},
    {"Sid": "SpendGateBudgetReadDependentAction", "Effect": "Allow", "Action": "aws-portal:ViewBilling", "Resource": "*"},
    {"Sid": "EcrAuthorizationToken", "Effect": "Allow", "Action": "ecr:GetAuthorizationToken", "Resource": "*",
     "Condition": {"StringEquals": {"aws:RequestedRegion": "us-east-1"}}},
    {"Sid": "EcrPublishAndVerifyProjectRepositories", "Effect": "Allow",
     "Action": ["ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload",
                "ecr:PutImage", "ecr:DescribeImages", "ecr:BatchGetImage"],
     "Resource": ["arn:aws:ecr:us-east-1:<ACCOUNT_ID>:repository/scholarchain/course/query",
                  "arn:aws:ecr:us-east-1:<ACCOUNT_ID>:repository/scholarchain/course/jobs",
                  "arn:aws:ecr:us-east-1:<ACCOUNT_ID>:repository/scholarchain/course/read"]},
    {"Sid": "EcsDescribeProjectServices", "Effect": "Allow", "Action": "ecs:DescribeServices",
     "Resource": ["arn:aws:ecs:us-east-1:<ACCOUNT_ID>:service/scholarchain-course/query",
                  "arn:aws:ecs:us-east-1:<ACCOUNT_ID>:service/scholarchain-course/jobs",
                  "arn:aws:ecs:us-east-1:<ACCOUNT_ID>:service/scholarchain-course/read"]},
    {"Sid": "EcsDescribeTaskDefinitionNoResourceLevel", "Effect": "Allow", "Action": "ecs:DescribeTaskDefinition", "Resource": "*",
     "Condition": {"StringEquals": {"aws:RequestedRegion": "us-east-1"}}},
    {"Sid": "RuntimeSecretsMetadataOnly", "Effect": "Allow", "Action": "secretsmanager:DescribeSecret",
     "Resource": ["arn:aws:secretsmanager:us-east-1:<ACCOUNT_ID>:secret:scholarchain-course/runtime/principals-??????",
                  "arn:aws:secretsmanager:us-east-1:<ACCOUNT_ID>:secret:scholarchain-course/runtime/cursor-key-??????"]},
    {"Sid": "PipelineStartAndListExecutions", "Effect": "Allow", "Action": ["states:StartExecution", "states:ListExecutions"],
     "Resource": "arn:aws:states:us-east-1:<ACCOUNT_ID>:stateMachine:scholarchain-course-bounded-pipeline"},
    {"Sid": "PipelineDescribeExecution", "Effect": "Allow", "Action": "states:DescribeExecution",
     "Resource": "arn:aws:states:us-east-1:<ACCOUNT_ID>:execution:scholarchain-course-bounded-pipeline:*"},
    {"Sid": "PipelineDescribeProjectEmrCluster", "Effect": "Allow", "Action": "elasticmapreduce:DescribeCluster",
     "Resource": "arn:aws:elasticmapreduce:us-east-1:<ACCOUNT_ID>:cluster/*",
     "Condition": {"StringEquals": {"elasticmapreduce:ResourceTag/Project": "ScholarChain",
                                    "elasticmapreduce:ResourceTag/Environment": "course"}}},
    {"Sid": "LakeHeadStagedInputsAndRelease", "Effect": "Allow", "Action": "s3:GetObject",
     "Resource": ["arn:aws:s3:::scholarchain-course-<ACCOUNT_ID>-data/raw/bounded/*",
                  "arn:aws:s3:::scholarchain-course-<ACCOUNT_ID>-data/artifacts/<REV>/emr/*"]},
    {"Sid": "LakeListStagingAndRunManifests", "Effect": "Allow", "Action": "s3:ListBucket",
     "Resource": "arn:aws:s3:::scholarchain-course-<ACCOUNT_ID>-data",
     "Condition": {"StringLike": {"s3:prefix": ["raw/bounded/*", "artifacts/<REV>/emr/*", "curated/phase12/*", "graph/phase12/*"]}}},
    {"Sid": "LakeStageBoundedInputsAndEmrRelease", "Effect": "Allow", "Action": ["s3:PutObject", "s3:AbortMultipartUpload"],
     "Resource": ["arn:aws:s3:::scholarchain-course-<ACCOUNT_ID>-data/raw/bounded/*",
                  "arn:aws:s3:::scholarchain-course-<ACCOUNT_ID>-data/artifacts/<REV>/emr/*"]},
    {"Sid": "LoaderRunTaskOnProjectCluster", "Effect": "Allow", "Action": "ecs:RunTask",
     "Resource": "arn:aws:ecs:us-east-1:<ACCOUNT_ID>:task-definition/scholarchain-course-loader:*",
     "Condition": {"ArnEquals": {"ecs:cluster": "arn:aws:ecs:us-east-1:<ACCOUNT_ID>:cluster/scholarchain-course"}}},
    {"Sid": "LoaderPassTaskAndExecutionRoles", "Effect": "Allow", "Action": "iam:PassRole",
     "Resource": ["arn:aws:iam::<ACCOUNT_ID>:role/scholarchain-course-ecs-loader",
                  "arn:aws:iam::<ACCOUNT_ID>:role/scholarchain-course-ecs-execution"],
     "Condition": {"StringEquals": {"iam:PassedToService": "ecs-tasks.amazonaws.com"}}},
    {"Sid": "LoaderListAndDescribeTasks", "Effect": "Allow", "Action": ["ecs:ListTasks", "ecs:DescribeTasks"], "Resource": "*",
     "Condition": {"ArnEquals": {"ecs:cluster": "arn:aws:ecs:us-east-1:<ACCOUNT_ID>:cluster/scholarchain-course"}}},
    {"Sid": "LoaderReadResultLine", "Effect": "Allow", "Action": "logs:FilterLogEvents",
     "Resource": ["arn:aws:logs:us-east-1:<ACCOUNT_ID>:log-group:/scholarchain/course/ecs/loader",
                  "arn:aws:logs:us-east-1:<ACCOUNT_ID>:log-group:/scholarchain/course/ecs/loader:*"]},
    {"Sid": "LoaderVerifyGraphCompletionRecord", "Effect": "Allow", "Action": "dynamodb:GetItem",
     "Resource": "arn:aws:dynamodb:us-east-1:<ACCOUNT_ID>:table/scholarchain-course-ArtifactRegistry"},
    {"Sid": "LoaderVerifyVectorIndexSampleKeysOnly", "Effect": "Allow", "Action": "s3vectors:ListVectors",
     "Resource": "arn:aws:s3vectors:us-east-1:<ACCOUNT_ID>:bucket/scholarchain-course-<ACCOUNT_ID>-vectors/index/*"},
    {"Sid": "EvidenceMetricExport", "Effect": "Allow", "Action": "cloudwatch:GetMetricData", "Resource": "*",
     "Condition": {"StringEquals": {"aws:RequestedRegion": "us-east-1"}}},
    {"Sid": "DenySecretValuesAndSecretChanges", "Effect": "Deny",
     "Action": ["secretsmanager:GetSecretValue", "secretsmanager:PutSecretValue", "secretsmanager:UpdateSecret", "secretsmanager:DeleteSecret"],
     "Resource": "*"}
  ]
}
```

**Trust policy:**
```json
{"Version": "2012-10-17", "Statement": [{"Sid": "HumanOperatorWithMfaOnly", "Effect": "Allow",
  "Principal": {"AWS": "arn:aws:iam::<ACCOUNT_ID>:user/<HUMAN_IAM_USER>"}, "Action": "sts:AssumeRole",
  "Condition": {"Bool": {"aws:MultiFactorAuthPresent": "true"}}}]}
```
The human user also needs an identity-policy grant of `sts:AssumeRole` on that one role ARN. ReadOnlyAccess does not include it.

**Notes on the policy:**
- **State bucket encryption.** If the state bucket uses SSE-KMS rather than SSE-S3, add `kms:Decrypt` on that key.
- **Lake encryption.** The lake is SSE-S3, so S3 staging and head calls need no KMS.
- **Docker pushes.** If a push to the second or third repository fails on a cross-repository blob mount, add `ecr:GetDownloadUrlForLayer` on the same three repositories. UNVERIFIED; the Terraform deployment role omits it too.
- **ECS conditions.** The RunTask, ListTasks and DescribeTasks conditions follow the ECS documentation examples.
- **EMR condition.** The DescribeCluster tag condition follows the EMR tag-based access documentation and relies on the provider's default tags `Project`/`Environment`. If it is refused, replace the condition with the exact cluster ARN after step d1.

**Session setup: no MFA prompts during long runs.** The pipeline polls for up to 85 minutes and the load for up to 105 minutes.
- **Why a plain MFA profile fails.** A profile with `mfa_serial` would prompt mid-run when the role credentials expire, and Terraform does not prompt at all.
- **Pattern (human edits their own `~/.aws`; agents never read it):**
  1. `aws sts get-session-token --serial-number <MFA_DEVICE_ARN> --token-code <CODE> --duration-seconds 43200 --profile scholarchain`, saved as profile `scholarchain-mfa`.
  2. Add `[profile scholarchain-operator]` with `role_arn = arn:aws:iam::<ACCOUNT_ID>:role/scholarchain-course-operator`, `source_profile = scholarchain-mfa`, `region = us-east-1`, `duration_seconds = 3600`.
- **Check:** `AWS_PROFILE=scholarchain-operator terraform -chdir=infra/terraform output -json environment` must print `"course"`. That Terraform follows the `source_profile` chain is expected but UNVERIFIED.
- **Backend file:** keep `profile` out of the backend HCL, so `AWS_PROFILE` chooses the identity.
- **The Claude Code session that runs deploy-engineer** must be started with these exported, because deploy-engineer cannot set environment variables:
  - `AWS_PROFILE=scholarchain-operator`
  - `SCHOLARCHAIN_BUDGET_NAME=ScholarChain-Gross-Budget`
  - `SCHOLARCHAIN_EXPECTED_ACCOUNT_ID=<ACCOUNT_ID>`
  - optionally the two smoke tokens

  No `TF_VAR_*`, `TF_CLI_*` (except `TF_CLI_CONFIG_FILE`), `TF_DATA_DIR`, `TF_WORKSPACE`, `TF_INPUT` or `AWS_ENDPOINT_URL*` may be set; the scripts refuse them.

## 2. Command sheet

**Conventions:**
- `[HUMAN]` means a human-only step. `[DE]` means deploy-engineer runs it, as one literal line with no variables, `$`, globs or `VAR=` prefixes.
- `<PRIV>` is an absolute directory outside the repository with no spaces, for example `/Users/<you>/scholarchain-private`.
- Run every repository command from the repository root.
- **Global stop rules:**
  - any `REFUSED` or `FAILED` line, or a non-zero exit (64 usage, 65 isolation/identity, 66 approval, 67 precondition, 69 unavailable, 70 failed, 75 timeout);
  - reported gross actual spend of $18 or more: go straight to (h).

**Step 0 [HUMAN], before anything else:**
- **0.1** Resolve B1. Then `git status --porcelain` must print nothing, and `REV=$(git rev-parse HEAD)`.
- **0.2** Budget alerts (section 3) and Bedrock requests (section 4); they take time.
- **0.3** With the admin identity, create the role, policy and trust from section 1, and set up the profiles.
- **0.4** Private files in `<PRIV>`:
  - `backend-course.hcl`: `bucket = "<STATE_BUCKET>"`, then `key = "scholarchain/course/terraform.tfstate"` on its own line (plan.sh requires that exact line form).
  - Five input overlays, each starting with `account_id = "<ACCOUNT_ID>"`:
    - `inputs-F.tfvars`: `artifact_revision = "<REV>"`; nothing else (course.tfvars keeps every flag off).
    - `inputs-E.tfvars`: `artifact_revision = "<REV>"`, `enable_emr = true`, `emr = { revision = "<REV>", spark_sha512 = "a90077cb4403684b5231a05b269d4c1175ec0a349a686c29c47c94462b1510eda2a9e6617ef6f9bb80de15fda3a00bf7ff8c943e605de3503541f77ad79082e9" }`, `enable_neptune = true`, `enable_neptune_writer = true`. Neptune starts here, in parallel with EMR, to save about 20 minutes later.
    - `inputs-D.tfvars`: as E, but `enable_emr = false`, `enable_runtime = true`, `service_desired_counts = { query = 0, jobs = 0, read = 0 }`, `runtime = { inbound_cidrs = ["<PRESENTER_IPV4>/32"], graph_run_id = "run:v1:<SPARK_HEX>", entity_run_id = "run:v1:<ER_HEX>", window_start = <WS>, window_end = <WE>, embedding_revision = "titan-v2-0-course-v1" }`. Keep `enable_emr = false`: if it stays true after EMR's 30-minute idle auto-termination, the next plan re-creates the cluster.
    - `inputs-A.tfvars`: identical to D except `service_desired_counts = { query = 1, jobs = 1, read = 1 }`.
    - `inputs-Q.tfvars`: identical to D except `enable_runtime = false`, `enable_neptune_writer = false`, all counts 0. Keep `enable_neptune = true` to retain the cluster.
- **0.5** `scripts/package.sh --env local` [HUMAN; needs Docker, buildx and JDK 17].
  - Expect `DONE package.sh status=ok revision=<REV> tag=<REV> platform=linux/amd64`.
  - The current `target/package-manifest.json` has tag `local`, so it is not deployable.
  - Stop on `dirty-tree`, `image-mismatch` or `source-changed`.

**(a) Foundation**
- `[HUMAN] AWS_PROFILE=scholarchain scripts/plan.sh --env course --backend-config <PRIV>/backend-course.hcl --inputs <PRIV>/inputs-F.tfvars --out <PRIV>/plans/F.tfplan`
- **Expect:** a JSON line with about 112 adds (the Phase 12 foundation plan was 112), 0 change, 0 remove, 0 replacements, then `DONE plan.sh status=ok sha256=<F_SHA>`. Investigate any count difference.
- **Stop:** remove or replacement > 0, `account-mismatch`, `backend-key`, `source-changed`.
- **Review:** privately with `terraform -chdir=infra/terraform show <PRIV>/plans/F.tfplan`. Record the SHA-256 independently with `shasum -a 256 <PRIV>/plans/F.tfplan` and compare it with `F.tfplan.sha256`.
- `[HUMAN-ONLY APPLY] AWS_PROFILE=<ADMIN_PROFILE> terraform -chdir=infra/terraform apply <PRIV>/plans/F.tfplan`
  - Expect `Apply complete! Resources: <N> added, 0 changed, 0 destroyed.`
  - Check `terraform -chdir=infra/terraform output -json ecr_repositories` shows `<ACCOUNT_ID>.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/{query,jobs,read}`.

**(c) Staging [HUMAN, profile `scholarchain-operator`]**
- Bucket: `s3://scholarchain-course-<ACCOUNT_ID>-data`. Every file is under 8 MB, so each upload is a single PUT and gets a FULL_OBJECT checksum.
- Command form: `aws s3 cp <file> s3://scholarchain-course-<ACCOUNT_ID>-data/<key> --checksum-algorithm SHA256 --region us-east-1`

| Set file (`datasets/samples/sets/enriched-2026-11-29/`) | Key | Bytes | Expected ChecksumSHA256 (base64) |
|---|---|---|---|
| `dblp/dblp-sample.xml` | `raw/bounded/dblp.xml` | 858417 | `vxfzUlKMuIysYiUew+/7rVoBdOGHTQRPvRsOgK2D1Ts=` |
| `crossref/works.jsonl` | `raw/bounded/crossref-works.jsonl` | 5299076 | `lkxDtBNt+ISUfUhn39i2aXF7KRb0oIP8jv1sD16duwQ=` |
| `openalex/works.jsonl` | `raw/bounded/openalex-works.jsonl` | 5660232 | `nnEX1NM5sMQMwTm/Tyznl1WI0brYTqVILRg4NzD2yT4=` |
| `openalex/authors.jsonl` | `raw/bounded/openalex-authors.jsonl` | 2094496 | `JdWCxzV5tWqonuxXIZCaG9J5K2rNoxhVPXyTYSD06XU=` |
| `orcid/orcid-ids.txt` | `raw/bounded/orcid-ids.txt` | 6000 | `6m493f2EClu6Hns/LJ15uoherQZ4j9tfBN35R4GGCo4=` |

The checksums are the `datasets/checksums.sha256` hex values, base64-encoded locally.
- **Verify each:** `aws s3api head-object --bucket scholarchain-course-<ACCOUNT_ID>-data --key <key> --checksum-mode ENABLED --query '[ContentLength,ChecksumSHA256,ChecksumType]'`. Expect the size, the base64 value, and `FULL_OBJECT` (or null). Stop on any mismatch; the pipeline would refuse with `staged-input-mismatch` or `staged-input-unverifiable`.
- **EMR release objects** go to `artifacts/<REV>/emr/` with the same `cp` form. First run `shasum -a 256 -c target/package-manifest.sha256`.
  - `emr-bootstrap.sh` ← `infra/terraform/emr-bootstrap.sh`
  - `emr-pipeline.sh` ← `infra/terraform/emr-pipeline.sh`
  - `hadoop.jar` ← `modules/hadoop/target/scala-3.3.9/hadoop-assembly-0.1.0-SNAPSHOT.jar`
  - `entity.jar` ← `modules/entity-resolution/target/scala-3.3.9/entityResolution-assembly-0.1.0-SNAPSHOT.jar`
  - `spark.jar` ← `modules/spark/target/scala-3.3.9/sparkAnalytics-assembly-0.1.0-SNAPSHOT.jar`
  - `spark-3.5.8-bin-hadoop3-scala2.13.tgz`: from `https://archive.apache.org/dist/spark/spark-3.5.8/`. `shasum -a 512` must equal the `spark_sha512` above. A multipart upload is fine here.
  - `emr-tls.zip`: built outside the repository, with no passphrase on the key. It contains exactly `privateKey.pem`, `certificateChain.pem` and optionally `trustedCertificates.pem`; use CN `*.ec2.internal` for us-east-1 (EMR documentation). This puts a TLS private key in the private SSE-S3 lake, which is a human security decision.
- **Verify:** `aws s3 ls s3://scholarchain-course-<ACCOUNT_ID>-data/artifacts/<REV>/emr/` lists all 7 objects.

**(d1) EMR plus Neptune**
- `[HUMAN] AWS_PROFILE=scholarchain scripts/plan.sh ... --inputs <PRIV>/inputs-E.tfvars --out <PRIV>/plans/E.tfplan`
- **Expect:** adds only (EMR cluster, security configuration, managed scaling, state machine with its role, log group and event rule/target, queue policies, node/KMS policies, the KMS interface endpoint, EMR security-group rules, Neptune cluster, writer and audit log group). 0 remove, 0 replacements.
- **Stop:** any stateful delete or replace in the summary's `stateful` list.
- `[HUMAN-ONLY APPLY]` as in (a).
- **Expect:** the cluster reaches WAITING in about 15 minutes. Check with `aws emr describe-cluster --cluster-id <emr_cluster_id output> --query Cluster.Status`.
- **Stop:** `TERMINATED_WITH_ERRORS`, usually a bootstrap failure (missing artifact or sha512 mismatch); read `s3://.../logs/emr/`.
- **The pipeline must start within 30 minutes of WAITING** (auto-termination). Otherwise re-plan and re-apply E.

**(e) Pipeline [DE]**
- `scripts/run-bounded-pipeline.sh --env course --nonce p14-enriched-01 --created-at 2026-11-30T15:00:00Z --approved-run --max-run-cost-usd 2.00 --sample-set enriched-2026-11-29`
- Use a fresh nonce; set the timestamp to the actual run time.
- **Expect, in order:**
  - `STEP ... sample-set id=enriched-2026-11-29 inputs=5`
  - `PASS ... account-verified`
  - `STEP ... check-bounded-emr`
  - `STEP ... staged-inputs-match ... snapshot=course-bounded-<16hex>`
  - `PASS ... spend-gate`
  - `STEP ... execution-started`
  - `STEP ... execution-succeeded`
  - `STEP ... record-created path=reports/deployments/course/pipeline-p14-enriched-01-<stamp>-<id>.json result=succeeded`
  - `DONE`
- Up to 85 minutes.
- **Stop:** `emr-busy`, `already-running`, `staged-input-*`, `spend-ceiling`, `emr-revision`, `FAILED reason=execution`, `run-manifests` (`manifests-missing` record), `polling-deadline` (exit 75).
- **Then [HUMAN]:**
  - Read `runIds.spark` and `runIds.entityResolution` (`v1-<hex>`) from the record. In inputs-D they become `run:v1:<hex>`.
  - Read the emitted window from the Spark graph run manifest under `s3://.../graph/phase12/p14-enriched-01/graph/` using the planning profile. EMR passes no `--windows`.
  - Set `<WS>`/`<WE>` to an emitted window.

**(d2) Runtime, zero tasks**
- `[HUMAN] AWS_PROFILE=scholarchain scripts/plan.sh ... --inputs <PRIV>/inputs-D.tfvars --out <PRIV>/plans/D.tfplan`
- **Expect:**
  - creates: interface endpoints, internal ALB, API Gateway with VPC link, Cloud Map, 3 task definitions, 3 services, the loader (task definition, role, policy, log group), the vector trail and audit;
  - in-place updates to the bucket and execution policies;
  - deletions of the EMR, state machine and workflow resources (the workflow log group is a stateful-type delete; expected).
- **Stop:** any replacement or deletion of the S3 lake, DynamoDB, the Neptune cluster, vector bucket or indexes, EFS, ECR, KMS or secrets.
- Record `<D_SHA>`. **Do not apply yet**; publish comes first.

**(b) Publish and staging-verify**
- `[DE] scripts/deploy.sh --env course --stage publish --plan <PRIV>/plans/D.tfplan --plan-sha256 <D_SHA> --package-manifest target/package-manifest.json --max-run-cost-usd 0.50`
  - **Expect:** `PASS ... plan-approved`, `account-verified`, `spend-gate`; `STEP registry-authentication`; `PASS image-verified role=query|jobs|read digest=sha256:...`; `record-created .../publish-<REV>-...json`; `DONE stage=publish`.
  - **Stop:** `plan-not-staging`, `plan-scope`, `manifest-mismatch`, `local-image-mismatch`, `immutable-image-differs`, `registry-mismatch`.
- `[HUMAN-ONLY APPLY] terraform apply <PRIV>/plans/D.tfplan`. Neptune already exists. Expect 0 destroyed for stateful types.
- `[DE] scripts/deploy.sh --env course --stage staging-verify --plan <PRIV>/plans/D.tfplan --plan-sha256 <D_SHA>`
  - **Expect:** `PASS service role=<r> desired=0 running=0 revision=<REV>` ×3, and a staging record.
  - **Stop:** `state-revision`, `digest-drift`, `desired-count`, `service-unstable`.

**(f) Load [DE]. Requires the Titan V2 quota raised.**
- `scripts/run-bounded-pipeline.sh --env course --stage load --nonce p14-load-01 --created-at 2026-11-30T17:00:00Z --pipeline-record reports/deployments/course/pipeline-p14-enriched-01-<stamp>-<id>.json --approved-run --max-run-cost-usd 1.00 --load-steps graph,vectors`
- **Expect:**
  - `STEP check-loader-task-definition`, `PASS spend-gate`, `STEP loader-run-task ... client_token=scholarchain-load-p14-load-01`;
  - `STEP loader-started ... max_wait_seconds=6300`;
  - `STEP loader-stopped exit_code=0`;
  - `STEP loader-verification graph=verified vectors=verified`;
  - a `load-...json` record with `result=succeeded` (LOAD-RESULT about 11,832 vectors written); `DONE`.
- Up to 105 minutes.
- **Stop:**
  - `run-id-mismatch` (D's `var.runtime` differs from the record), `task-definition-mismatch`, `loader-revision`, `loader-running`;
  - `load-failed` or `verification-failed`: read `/scholarchain/course/ecs/loader`.
- **Retry:** use a new nonce; the same nonce reuses the client token for 24 hours. The loader resumes, and graph is skipped for the same load ID.
- **If the quota is still 0:** use `--load-steps graph` only (Tier B), and disclose it.
- **Hung loader:** the script does not stop it; it ends at its own 90-minute deadline. The human may stop it early with the admin identity.

**(g) Activation, smoke test, archive**
- **Secrets** `[HUMAN-ONLY, admin]`: `aws secretsmanager put-secret-value --secret-id <runtime_secret_arns.principals> --secret-string file://<PRIV>/principals.json`, and the same for `cursor-key`.
  - The principals value is a JSON array of `{subject, sha256, rights}`. The cursor key is base64 of 32-64 random bytes.
  - Keep the files outside the repository, then delete them.
- `[DE] scripts/deploy.sh --env course --stage secrets-check --plan <PRIV>/plans/D.tfplan --plan-sha256 <D_SHA>`
  - **Expect** `PASS secret-initialized name=principals` and `name=cursor-key`. **Stop** on `secret-uninitialized`.
- `[HUMAN] plan.sh ... --inputs <PRIV>/inputs-A.tfvars --out <PRIV>/plans/A.tfplan`
  - **Expect** add 0, change 3 (only the `aws_ecs_service` desired counts), remove 0.
  - **Stop** on any other change; the next step would refuse with `plan-not-activation`.
- `[DE] scripts/deploy.sh --env course --stage activation-check --plan <PRIV>/plans/A.tfplan --plan-sha256 <A_SHA> --authorize-activation activate-<REV>-<first 16 hex of A_SHA> --max-run-cost-usd 3.00`
  - The human issues the phrase.
  - **Expect** an activation-readiness record. **Stop** on `activation-not-authorized` or `staging-record-missing`.
- `[HUMAN-ONLY APPLY] terraform apply <PRIV>/plans/A.tfplan`
- `[DE] scripts/deploy.sh --env course --stage activation-verify --plan <PRIV>/plans/A.tfplan --plan-sha256 <A_SHA>`
  - **Expect** `desired=1 running=1` ×3.
- **Smoke test** `[DE or HUMAN]`. Recommended: the human runs it, to keep the bearer tokens out of the agent session.
  - Set `SCHOLARCHAIN_SMOKE_TOKEN` (Submit, Jobs and Read rights) and `SCHOLARCHAIN_SMOKE_READONLY_TOKEN` (Read only).
  - `scripts/smoke-test.sh --env course --base-url https://<api-id>.execute-api.us-east-1.amazonaws.com/v1 --poll-seconds 60`. The URL is the `ingress_base_url` output.
  - It must run from the `<PRESENTER_IPV4>`; the API resource policy denies other source IPs.
  - **Expect** PASS for healthz, readyz, auth-missing (401), authz-forbidden (403), query-sync (200, claims > 0), evidence, idempotent-replay, idempotency-conflict (409), async-terminal SUCCEEDED, malformed-job (400), then a smoke record.
  - **Stop:** query-sync without claims (Nova quota), or a 403 on healthz (wrong IP).
- `[DE] scripts/archive-evidence.sh --env course --plan-summary <PRIV>/plans/A.tfplan.summary.json --plan-sha256 <A_SHA> --cloudwatch-hours 6`
  - **Expect** `DONE dir=reports/releases/course/<stamp>-<rev12>-<nonce>`.

**(h) Quiesce and cleanup (all HUMAN-ONLY)**
- `plan.sh ... --inputs <PRIV>/inputs-Q.tfvars --out <PRIV>/plans/Q.tfplan`
  - **Expect** add 0, removals of runtime, ingress, endpoints, the loader and the Neptune writer. The only durable-type deletions are the log groups `aws_cloudwatch_log_group.loader[0]` and `aws_cloudwatch_log_group.vector_audit[0]`.
- `AWS_PROFILE=scholarchain scripts/cleanup.sh --env course --mode quiesce --plan <PRIV>/plans/Q.tfplan --plan-sha256 <Q_SHA> --confirm quiesce-<first 16 hex of Q_SHA>-<last 4 account digits> --acknowledge-data-loss aws_cloudwatch_log_group.loader[0],aws_cloudwatch_log_group.vector_audit[0]`
  - Use exactly the log-group addresses the plan prints, and export the logs first if you need them.
  - **Stop:** `plan-not-quiesce`, `data-loss-not-acknowledged`, `evidence-not-archived` (archive again after the latest record).
- `AWS_PROFILE=<ADMIN_PROFILE> terraform -chdir=infra/terraform apply <PRIV>/plans/Q.tfplan`
- `AWS_PROFILE=scholarchain scripts/cleanup.sh --env course --mode inventory --cost-explorer`
  - **Expect** `running_ecs_tasks=0 active_emr_clusters=0 neptune_writers=0 interface_endpoint_azs=0 albs=0`.
  - Retained: Neptune cluster storage, lake, vectors, tables, EFS, ECR, 2 KMS keys, 2 secrets (about $3-6 if kept to 2026-12-31). Retiring them is a later, separately reviewed `retire-retained` plan.

## 3. Budget alerts [HUMAN, admin identity]

`CreateNotification` needs `budgets:ModifyBudget`, which was removed from the planning user.

**CLI:**
```
aws budgets create-notification --account-id <ACCOUNT_ID> --budget-name ScholarChain-Gross-Budget --notification NotificationType=ACTUAL,ComparisonOperator=GREATER_THAN,Threshold=10,ThresholdType=ABSOLUTE_VALUE --subscribers SubscriptionType=EMAIL,Address=<ALERT_EMAIL>
aws budgets create-notification --account-id <ACCOUNT_ID> --budget-name ScholarChain-Gross-Budget --notification NotificationType=ACTUAL,ComparisonOperator=GREATER_THAN,Threshold=15,ThresholdType=ABSOLUTE_VALUE --subscribers SubscriptionType=EMAIL,Address=<ALERT_EMAIL>
aws budgets create-notification --account-id <ACCOUNT_ID> --budget-name ScholarChain-Gross-Budget --notification NotificationType=ACTUAL,ComparisonOperator=GREATER_THAN,Threshold=18,ThresholdType=ABSOLUTE_VALUE --subscribers SubscriptionType=EMAIL,Address=<ALERT_EMAIL>
aws budgets create-notification --account-id <ACCOUNT_ID> --budget-name ScholarChain-Gross-Budget --notification NotificationType=FORECASTED,ComparisonOperator=GREATER_THAN,Threshold=20,ThresholdType=ABSOLUTE_VALUE --subscribers SubscriptionType=EMAIL,Address=<ALERT_EMAIL>
aws budgets describe-notifications-for-budget --account-id <ACCOUNT_ID> --budget-name ScholarChain-Gross-Budget
```
Expect 4 notifications.

**Console alternative:** Billing and Cost Management → Budgets → `ScholarChain-Gross-Budget` → Edit → Configure alerts → Add alert threshold. For each alert:
- Threshold: 10, 15, 18 (Actual) or 20 (Forecasted).
- Choose "Absolute value".
- Email recipient: `<ALERT_EMAIL>`.

Then Save. Do not change the budget's limit, period, cost types or filters; `sc_spend_gate` depends on them.

**Caveats:**
- Budget data refreshes at least once a day, typically 8-12 hours apart.
- Alerts do not cap spend.
- An ACTUAL alert fires once per period.
- **The $20 forecast alert will probably not fire before the deadline.** AWS needs about 5 weeks of usage history before it can forecast.
- The scripts' spend gate reads the same lagging data, so the human cutoff time and the quiesce plan are the real controls.

## 4. Bedrock quotas

**Adjustability:**
- The Nova quotas page says on-demand model-invocation quotas "aren't adjustable through Service Quotas". Increases go through the account manager or the limit-increase form, which accepts requests even for quotas marked non-adjustable.
- The bedrock-runtime quotas page offers a second route for any model: request an increase on that model's "Cross-Region InvokeModel tokens per minute" quota through Service Quotas, and Support then offers to raise the on-demand TPM and the Cross-Model Max Tokens Per Day as well.
- **Titan Text Embeddings V2** has no Geo or Global cross-Region inference ID (model card), so that route does not exist. Use a **Support Center service limit increase case, Amazon Bedrock**.
- **Nova Micro:** use the Support case, or the cross-Region TPM route.
- The orchestrator's earlier listing recorded the Titan V2 defaults as not adjustable, which matches. I could not re-read the `Adjustable` flags myself (guard block below).
- **Also check "Cross-Model Max Tokens Per Day" (read-only).** If it is also 0, it blocks everything.
- The `aws support create-case` CLI needs a Business or higher support plan (UNVERIFIED for this account). The console form works on Basic.

**Minimum values for the bounded workload:**

| Quota | Basis | Minimum | Request |
|---|---|---|---|
| Titan V2 requests/min `L-26C560CE` | 11,832 docs; call cap 13,200 (12,000 + 10%); about 70 of the 90 minutes left after the graph step → 189 RPM. Embeddings are throttled by RPM (Bedrock quotas page) | 200 | 600, or the 6,000 default. Above the sequential call rate, so throttled retries do not eat the call cap |
| Titan V2 tokens/min `L-DE641971` | largest document 1,856 B, about 620 tokens worst case at 3 B/token; 200 RPM × 620 | 150,000 | 300,000 (default) |
| Nova Micro tokens/min `L-CFA4FA0D` | per call: system ≤2 KiB plus context ≤26 KiB (about 9.5k tokens) plus `maxTokens` 4,096 (≈13.6k); ≤2 attempts per query; smoke test has 2 synthesized queries → ≤4 calls ≈ 55k, which can fall within one minute | 60,000 | 100,000-200,000 |
| Nova Micro requests/min `L-E118F160` | ≤4 smoke calls per minute | 10 | 50 |

Nova's output-token burndown rate is assumed to be 1:1 (UNVERIFIED). Query-time Titan calls (about 1 per query) are negligible.

**Service Quotas commands [HUMAN RUNS; admin identity].** Check first, because a non-adjustable quota is expected to be refused:
```
aws service-quotas get-service-quota --service-code bedrock --quota-code L-26C560CE --region us-east-1
aws service-quotas request-service-quota-increase --service-code bedrock --quota-code L-26C560CE --desired-value 600 --region us-east-1
aws service-quotas request-service-quota-increase --service-code bedrock --quota-code L-DE641971 --desired-value 300000 --region us-east-1
aws service-quotas request-service-quota-increase --service-code bedrock --quota-code L-CFA4FA0D --desired-value 100000 --region us-east-1
aws service-quotas request-service-quota-increase --service-code bedrock --quota-code L-E118F160 --desired-value 50 --region us-east-1
aws service-quotas list-requested-service-quota-change-history --service-code bedrock --region us-east-1
```
If any request is refused as not adjustable, file the Support case. The ready text is in `docs/agent-runs/phase-14/contingency-and-bedrock-request.md` (untracked; see B1).

## aws-docs URLs used
- https://docs.aws.amazon.com/bedrock/latest/userguide/quotas.html
- https://docs.aws.amazon.com/bedrock/latest/userguide/quotas-runtime.html
- https://docs.aws.amazon.com/bedrock/latest/userguide/quotas-increase.html
- https://docs.aws.amazon.com/nova/latest/userguide/quotas.html
- https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-amazon-titan-text-embeddings-v2.html
- https://docs.aws.amazon.com/AmazonECS/latest/developerguide/security_iam_id-based-policy-examples.html
- https://docs.aws.amazon.com/AmazonS3/latest/API/API_S3VectorBuckets_ListVectors.html
- https://docs.aws.amazon.com/service-authorization/latest/reference/list_budgets.html
- https://docs.aws.amazon.com/aws-cost-management/latest/APIReference/API_budgets_CreateNotification.html
- https://docs.aws.amazon.com/cli/latest/userguide/cli_budgets_code_examples.html
- https://docs.aws.amazon.com/cost-management/latest/userguide/budgets-best-practices.html
- https://docs.aws.amazon.com/cost-management/latest/userguide/bcm-lite-use-budget.html
- https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-fine-grained-cluster-access.html (search result)
- https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-encryption-enable.html

Deprecation notice from the AWS API MCP server: it is entering end of development. Migration guide: https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md (the human deferred this migration until after submission).

---

```text
STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 14 deployment handover: operator IAM policy, command sheet (a)-(h), budget alert setup, Bedrock quota analysis; no AWS mutation, no repository changes.
FILES CREATED: none in the repository. Scratch data files only (not scripts):
  /private/tmp/claude-501/-Users-bademba-Desktop-CS-441-Project-ScholarChain/ae718692-241e-423a-b4e4-cd97fc0b9453/scratchpad/operator-policy.json
  /private/tmp/claude-501/-Users-bademba-Desktop-CS-441-Project-ScholarChain/ae718692-241e-423a-b4e4-cd97fc0b9453/scratchpad/operator-trust.json
FILES MODIFIED: none
COMMANDS RUN: read-only ls/wc/cat/grep/sed/jq/git rev-parse/git status over scripts/, infra/terraform/, docs/agent-runs/phase-12..14, datasets/checksums.sha256, target/package-manifest.json (exit 0 each); local base64 encoding of the five set checksums (exit 0); jq empty on both scratch JSON files (exit 0, JSON-OK, 23 statements, 5421 bytes). Two attempts blocked by the guard (below). No temporary script was written or run.
TEST RESULTS: not run. No source, Terraform or script changed, so there was nothing to test.
VALIDATION RESULTS: policy and trust JSON syntax valid (jq). terraform fmt/validate/plan and bash -n not applicable (no IaC or script authored). Plan counts are expectations from reading the configuration, not from a plan run.
ASSUMPTIONS: deployment revision REV per B1; the state bucket uses SSE-S3; the human IAM user is the trust principal; the window is read from the EMR Spark manifest; Terraform follows the source_profile chain; Nova burndown 1:1.
RISKS: dirty tree blocks every script (B1); any commit mid-window breaks revision matching; Bedrock quotas at 0 block load vectors and synthesis; ReadOnlyAccess coverage of s3vectors/ce for plan and cleanup UNVERIFIED; ECR blob-mount permission UNVERIFIED; the EMR tag condition is a documented pattern, not tested; EMR 30-min idle termination before the pipeline starts; forecast alert likely inert (about 5 weeks of history needed); budget data lags; the TLS private key is staged in the lake; the operator role is outside Terraform (constitution exception for the human to decide).
MANUAL ACTION REQUIRED: resolve B1; create budget notifications; file the Bedrock quota requests or Support case; create the operator role, policy, trust and AssumeRole grant (admin); configure the MFA session profiles; package; every plan review and checksum; every apply; secret initialization; the quiesce and cleanup steps; export the session environment for deploy-engineer.
BLOCKED-ON OWNER: none (both blocks were informational and did not stop a deliverable)
BLOCKED-ON EVIDENCE: (1) mcp__aws-api__call_aws batch of four read-only `service-quotas get-service-quota` / `get-aws-default-service-quota` calls: "BLOCKED by guard-dangerous.sh [aws-subagent-readonly] What: aws [  by infra-engineer". Not retried. (2) Bash grep of docs/agent-runs for EMR TLS archive guidance: "BLOCKED by guard-dangerous.sh [secret-read] What: command or path referencing a secret location". Not retried; used the EMR docs instead.
NEXT GATE: human review of this handover, the operator policy and the reordered sequence, then deployment authorization; code-reviewer review of the policy JSON is recommended before the role is created.
```
