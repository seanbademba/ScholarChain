# Phase 12 managed workload review

## Human architecture authorization

The human approved a Regional REST API Gateway with default HTTPS, narrowly approved source CIDRs, VPC Link V2 and an internal ALB. The authorization preserves private app/data tiers and bearer authentication, idempotency and request bounds. It permits the private HTTP hop subject to assignment compatibility and independent review. The human authorized Terraform-managed metadata for the two application secrets, one scoped EMR/SQS pipeline customer-managed key and a separate CloudTrail key. Secret values stay outside Terraform, plans, state, logs and Git. The documented AWS-managed Neptune and application SSE-S3 choices remain subject to the assignment and explicit exceptions.

This change is limited to Phase 12. The human authorized implementation, independent review, a locked authenticated plan, and an audited evidence push. The $25 gross pre-credit ceiling and prohibitions on apply, deployment, provisioning, inference and unauthorized IAM changes remain in force. Full Phase 12 ratification precedes Phase 13.

The prior foundation-only human acceptance and its saved plan hash remain recorded in [the foundation plan evidence](authenticated-course-plan.md). The enabled-workload plan must use actual approved ingress inputs and any designated operator roles. The previous [external-input handoff](enabled-workload-handoff.md) provides historical context and the real local workload manifests and Spark release checksum. The newly approved direction replaces the manual ACM/secret/key references with the gateway and Terraform-managed references.

## Approved live-plan inputs and read-only prerequisites

The human approved one presenter IPv4 /32, no reviewer CIDRs, and no optional loader/deployment operator trusts. The CIDR remains in private local input only. The overlay reuses the verified account and course backend, the local 2019–2024 graph/entity artifacts, the inspected commit and published Spark checksum. It proposes one task per runtime role for enabled planning. This desired count is a plan input. The future staging sequence starts with zero desired tasks.

Read-only account metadata found zero REST APIs and zero VPC Link V2 resources. The quota is ten V2 links and ten subnets per link. The selected two course subnets map to supported AZ IDs `use1-az1` and `use1-az2`. `AWSServiceRoleForAPIGateway` does not yet exist. AWS creates it at first use. A future authorized human execution identity must be able to permit that AWS service-linked role. The read-only planning identity remains unchanged. [VPC Link V2 supported zones](https://docs.aws.amazon.com/apigateway/latest/developerguide/apigateway-vpc-links-v2.html) · [API Gateway service-linked role](https://docs.aws.amazon.com/apigateway/latest/developerguide/using-service-linked-roles.html)

## Implementation and independent review

The sole infrastructure owner implemented the approved changes under `infra/terraform/**` and the Phase 12 plan, smoke and cleanup scripts. No application module or constitutional file changed. The Regional REST API uses strict endpoint mode with TLS 1.2/1.3 and an explicit source-CIDR policy. The VPC Link V2 security group can reach the internal ALB HTTP listener, and only the ALB can reach the ECS service ports. The ten method-specific routes normalize the gateway path, and the public `/v1` stage preserves root-relative async `Location` links. The HTTP proxy leaves bearer, `Prefer`, and idempotency headers with the application. The gateway has a 24-second integration timeout and stage throttles of 5 requests/sec and burst 10. Payload traces, caching and X-Ray are disabled. Behavior is verified against the pinned schema, AWS documentation and local tests. Live header, query-string, CIDR rejection and HTTP behavior still require later evidence. [AWS REST integration](https://docs.aws.amazon.com/apigateway/latest/developerguide/set-up-private-integration.html) · [Header behavior](https://docs.aws.amazon.com/apigateway/latest/developerguide/api-gateway-known-issues.html) · [ALB transforms](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/rule-transforms.html)

The two Secrets Manager resources contain metadata only. ECS references the computed ARNs for injection and the execution role is scoped to those two records. Pipeline key policy separates EMR node operations, EMR service disk operations, AWS-resource grants, the exact EventBridge rule and scoped same-account queue-reader delegation. The separate audit key binds CloudTrail data-key generation to the trail ARN and context. Audit decryption is same-account and context-scoped, with authorization delegated to separately approved readers. Both keys and secret metadata survive normal quiesce. [AWS SQS key management](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-key-management.html) · [AWS CloudTrail key policies](https://docs.aws.amazon.com/awscloudtrail/latest/userguide/create-kms-key-policy-for-cloudtrail.html)

- Terraform formatting and validation exited 0, all three mock-provider plan cases passed, all nine shell files passed `bash -n`, and `git diff --check` passed. The mocks covered bounded defaults, enabled integration/encryption, and retained course resources. Mock credentials and CIDRs were synthetic. No full application suite was repeated.
- Trivy 0.76.2, using embedded checks and synthetic enabled inputs, reported **1 Critical, 2 High, 2 Medium, 23 Low**, and zero repository secret hits. The prior public ALB and CloudTrail key High findings no longer appear.
- The independent read-only reviewer returned **APPROVE for the local architecture delta**, with no blocking findings. The reviewer verified the owner logs and the private-HTTP exception against the assignment. The smoke script exercises basic health and missing-bearer denial. It supplies no live authenticated, idempotency, or async verification.

| Retained finding | Disposition for plan review |
| --- | --- |
| Critical AWS-0054, private listener uses HTTP | The human authorized this exception conditionally and the independent reviewer confirmed assignment compatibility. Public HTTPS terminates at API Gateway. Bearer traffic is plaintext on the private hop, restricted to the VPC Link SG, the internal ALB and private service SGs. No public ALB remains. Capture live TLS, outside-CIDR denial and private forwarding evidence when authorized. |
| High AWS-0128, Neptune without customer-managed key | The course plan retains service-managed encryption at rest. IAM authentication, private subnets and scoped access remain. Record the human's acceptance of this managed-encryption choice with the plan signature. |
| High AWS-0132, lake without customer-managed key | The nonpublic application lake uses SSE-S3, bucket ownership controls, TLS enforcement, and versioning. Record human acceptance under the assignment's allowed managed-encryption choice. CloudTrail audit delivery uses its dedicated key. |
| Medium access logging and single-region audit trail, plus Low scanner findings | Gateway access logs are disabled to keep the current deployment free of sensitive data traces and account-level log-role changes. Stage metrics and downstream observability remain. The vector trail is scoped to the project Region. The actual scanner findings remain documented. |

## Locked authenticated enabled plan

The tracked `scripts/plan.sh` ran against the existing course S3 backend as `scholarchain`, Terraform 1.17.2, pinned AWS 6.74.0 and default workspace. The verified plan-source file-list digest is `ebad879675677a812f1e09a00f9002c233ded161aadd3de389e2aa20d7395807` for the relative-path SHA-256 manifest of the Terraform and planning script sources. The script exited **0**. S3 shows two historical lock versions and two delete markers across the accepted foundation and enabled runs, with zero active lock and zero state versions. The enabled plan is complete from the currently empty course state. No apply, workload, deployment or inference took place.

**Saved-plan SHA-256** `34a621d3a0aea98dc1c1286801478c494a4ea3d5bb9b3ad3dc02a6ded45b6efb`.

**214 adds, 0 changes, 0 destroys, 0 replacements.** Sanitized saved-plan inspection found no credential-pattern matches or planned secret-value resources. The raw saved plan, CIDR and account inputs remain private outside Git.

| Group | Adds | Planned scope |
| --- | ---: | --- |
| Networking | 94 | One VPC, four private subnets across two AZs, two route tables and four associations, nine endpoints, thirteen role SGs and 61 SG rules. No public subnet, IGW or NAT. |
| Ingress | 20 | Regional REST API, deployment, stage, method settings, VPC Link V2, private ALB and listener, ten listener rules and three target groups. |
| IAM | 23 | Ten roles, eleven inline policies, one AWS-managed EMR service-policy attachment and one instance profile. Zero optional loader, deployment or workflow-operator trust resources. |
| Runtime | 14 | Three ECR repos, ECS cluster, three task definitions, three private Fargate services at one task each, and private Cloud Map namespace and three service entries. |
| Data | 30 | S3 lake and controls, five native vector indexes and vector bucket controls, six DynamoDB tables, EFS and mount targets, and the private Neptune cluster, writer and support resources. |
| Keys and secret metadata | 4 | Two rotating project keys and two retained metadata-only secret records. |
| EMR | 3 | One cluster, one security configuration and one managed scaling policy. |
| Workflow | 8 | State machine, EventBridge rule and target, two queues and three queue policy/redrive resources. |
| Observability | 17 | Dedicated vector trail, dashboard, five alarms, seven log groups, two metric filters and VPC rejection flow log. |
| Terraform guard | 1 | Compute input preconditions. |

Runtime IAM is scoped to the project S3 prefixes, vector indexes, DynamoDB state and evidence tables, allowed Bedrock models, snapshot access point, and read-only Neptune data access as applicable to each task role. EMR artifact access and pass-role scope stay confined to the pipeline; Step Functions can operate against the project EMR cluster. Some provider-assigned resource identifiers resolve after execution. Wildcards are limited to service/API requirements or the per-key policy document scope. The current planner made no IAM edits.

## Updated planning costs and later staging

The prior combined fixed subtotal is reduced by roughly $0.01/hour by removing public ALB IPv4 charges. The estimated concurrent fixed subtotal is **$0.75–$1.23/hour** before metered usage. At published example rates, 10,000 REST requests cost about **$0.035**, two customer-managed keys cost **$2/month prorated** plus KMS requests, and two Secrets Manager records cost **$0.80/month** plus requests. For illustration, eight runtime/writer hours and three EMR hours are about **$3.52–$4.96** of fixed costs, plus metered use and key/secret storage. Earlier 30-minute EMR examples remain approximately **$0.25–$0.49**, before storage, queries and traffic. These are estimates before credits. No assumption of free-tier eligibility was used. The **$25 gross ceiling** and separately approved windows remain. [Base model](deployment-readiness.md) · [API Gateway pricing](https://aws.amazon.com/api-gateway/pricing/) · [KMS pricing](https://aws.amazon.com/kms/pricing/) · [Secrets pricing](https://aws.amazon.com/secrets-manager/pricing/)

For later separately authorized execution, replan a foundation/staging stage and hold ECS desired counts at zero. Stage immutable artifacts, initialize both secret values out of band, verify KMS and artifact access, load matching graph/vector data, then replan activation from actual state. Approve operational principals and any reviewer CIDRs before their use. Export evidence before quiescing. Remove the gateway, VPC link, internal ingress, enabled endpoints and compute through a reviewed quiesce plan, then verify residual costs. Retain backend, durable data, both keys and secret records until any separate reviewed retirement. Live role assumption, routing, KMS delivery, workload verification and cleanup execution remain pending.

**READY FOR HUMAN RATIFICATION of the enabled plan only.** Human signature of the exact saved-plan checksum is pending. Phase 13 remains gated. The accepted local review and authenticated plan supply planning evidence, with deployment and runtime acceptance tracked separately.
