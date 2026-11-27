# Phase 12 authenticated course foundation plan

**HUMAN RATIFIED for the course foundation plan only.** The enabled workload plan remains pending account-specific inputs and disposition of the four High findings. No apply, deployment or Phase 13 execution took place.

## Verified execution

- Reviewed source checkpoint `c43f605bc5fbfe1e6a537f9889ecb4346e9cfb08` in an exact scratch extraction. Used the tracked `scripts/plan.sh`, Terraform 1.17.2, AWS provider 6.74.0, AWS CLI 2.42.4 and `AWS_PROFILE=scholarchain` in `us-east-1`. The profile is an IAM user in the expected account.
- Applied EC2 Standard On-Demand quota `L-1216C47A` is **16 vCPUs**. That covers the four configured EMR instances at peak if no other usage consumes the quota. Earlier checks found a 6-vCPU Fargate quota for a 1.5-vCPU maximum project load.
- Confirmed retained AWS-managed `ReadOnlyAccess` and the `ScholarChainCourseStatePlanning` inline policy. Its scoped bucket listing and exact state-object read grant no state write. The separate lock statement grants Get/Put/Delete on precisely the course `.tflock` object. Confirmed a TLS-only deny on the state bucket and all its objects, no bucket-policy Allow statements, and all four public-access blocks.
- Used the default workspace and `scholarchain/course/terraform.tfstate` in the independent S3 backend. Private HCL and input files used the authenticated account ID and were stored outside Git. Tracked server-side encryption and locking remained enabled. Before planning there were no current state or lock objects. Afterward, S3 showed one lock version and its delete marker, zero current lock and zero state versions. That verifies acquisition and release without creating remote state.
- The tracked script exited **0** after backend initialization, planning and summary. Terraform produced a complete saved plan with **112 adds, 0 changes, 0 destroys, 0 replacements**. Structured inspection found zero credential-pattern matches and zero planned private-key, IAM-access-key or secret-value resources. The saved binary plan and raw output remain private, outside the repository.

**Saved-plan SHA-256** `dec42f8bbadb025759f27f5b7b361c9df0e2e151752e9b9a1cb0526b3a3e9697`.

## Plan inventory

| Group | Adds | Details |
| --- | ---: | --- |
| Network | 54 | VPC, six subnets, IGW and route, three route tables and six associations, two gateway endpoints, 12 security groups, 22 role rules |
| Data and supporting resources | 28 | Versioned application lake with controls, vector bucket and five indexes, six DynamoDB tables including the service-state GSI, EFS and two mount targets, three Neptune network/parameter support resources |
| IAM | 14 | Eight roles, four inline policies, one AWS-managed policy attachment, one EMR instance profile |
| Observability | 8 | Dashboard, two alarms, four log groups, rejected VPC flow log |
| Runtime foundation | 4 | Three immutable ECR repositories and one ECS cluster |
| Messaging | 3 | Two queues and a DLQ redrive-allow policy |
| Terraform guard | 1 | Compute input preconditions |

The foundation inputs set all runtime role counts to zero and leave EMR, Neptune compute, ECS services, public ALB, private interface endpoints, the enabled workflow and vector audit trail disabled. The budget was configured separately by the human, so no duplicate budget is planned. There are zero stateful replacements in this plan. Future runtime and stateful actions require review in the enabled-window plan.

IAM scope observed in the plan and its tracked definitions includes account-bound AWS service trusts, ECS execution access to project ECR and log streams, Neptune import read access to the graph prefix, VPC flow-log writes to its designated log group, and EMR pass-role to the project EC2 role. The scope includes the AWS-managed EMR service policy under its required managed tags. ECR authorization and log-group discovery use read-oriented wildcard-resource permissions required by those APIs. Three inline policy values have derived resource identifiers at plan time. Their expressions were reviewed in source. Runtime role data permissions, workflow, and optional operator roles require the enabled plan.

## Cost and cleanup

The foundation has no modeled workload compute hourly rate. Usage-based storage, logs, metrics, registry and requests may cost money after creation. The standing enabled-window estimate is about **$0.76–$1.24/hour** for concurrent runtime, Neptune and EMR before metered costs. For later experiment planning, 30 minutes of minimum EMR plus its endpoint is about **$0.25**, 30 minutes at peak is about **$0.49**, and an hour of runtime plus Neptune is about **$0.27** before separately metered items. An eight-hour runtime/writer window with three EMR hours is **$3.60–$5.04** on those assumptions. These are estimated fixed subtotals. Before an experiment approve its manifest, duration, retries, model-token/request limits and metered-cost allowance. Actual inference, EBS, I/O, log, LCU and traffic costs remain unmeasured. Keep total **gross spend below the $25 ceiling before credits**. Confirm the existing budget excludes credits when billing data allows it. [Estimate and published rate inputs](deployment-readiness.md#capacity-and-cost-in-us-east-1).

Assign a human cutoff and export evidence before quiescing. Use the separately signed course quiesce plan to retire compute, ingress, and interface endpoints while preserving durable state. Recheck residual EBS, endpoints, ALB IPv4, EFS, snapshots, storage and delayed billing. Use a separate reviewed inventory for retirement of protected data. Preserve the S3 backend and approved evidence. [Cleanup controls](backend-and-cost.md).

## Security findings and approval boundary

| High finding | Recommendation |
| --- | --- |
| AWS-0053, public ALB | Prefer internal ingress if graders can reach it. Otherwise require HTTPS with explicit narrow reviewer CIDRs and evaluate priced WAF/rate limits. |
| AWS-0128, Neptune without customer-managed KMS | Prefer a dedicated scoped key before the first cluster if approved. Review replacement and migration implications before changing an existing cluster. The current configuration uses service-managed encryption. |
| AWS-0132, lake without customer-managed KMS | The foundation uses private SSE-S3. Approve that course exception or cost and validate scoped SSE-KMS, Bucket Keys and dependent service grants. This finding is on the application lake, separate from the state backend. |
| AWS-0015, CloudTrail without customer-managed KMS | Prefer a dedicated trail key with a conditioned CloudTrail grant. The current enabled design includes integrity validation and scoped delivery to the encrypted private lake. |

The three workload-only findings are from the earlier enabled-configuration scan. The foundation includes the flagged SSE-S3 lake. The prior independent local **APPROVE** remains on record. To review the full workload direction, supply actual ACM and Secrets Manager ARNs, approved ingress CIDRs, graph/entity snapshot identifiers and windows, embedding revision, separate runtime/EMR revisions, the scoped EMR KMS ARN and verified Spark archive checksum. Use an authenticated enabled-window saved plan and decide the outstanding High findings. No approval or result for any live workload gate is implied by the foundation plan.
