# Threat model

Status: Phase 17 draft (2026-11-29). This document covers the seven threat classes required by README Phase 17, for two surfaces: the **runtime system** and the **agentic software factory**. Controls cite the code or constitutional file that implements them. "Tested" means a recorded test or harness result exists. Live AWS behaviour is `PENDING (live AWS)`.

## Assets and trust boundaries

- **Assets:** source datasets and their checksums; pipeline outputs and run manifests; Neptune graph; S3 Vectors indexes; DynamoDB audit and job state; release and deployment records; bearer-token digests and the cursor key (Secrets Manager); the AWS account and its $25 gross budget.
- **Untrusted inputs:** user questions; dataset text (titles, names, abstracts); model output; fetched web and MCP content; agent output until it has been reviewed.
- **Boundaries:** client to API Gateway; services to stores (scoped IAM roles); services to Bedrock (the default provider); ECS tasks to the model-proxy Lambda functions and from there to Voyage AI and Anthropic (course configuration, [architecture.md](architecture.md) section 3.1); agents to the repository (hooks); agents to AWS (read-only only).

## External model providers (course configuration; not deployed)

Sources: [model-proxy-contract.md](agent-runs/phase-14/model-proxy-contract.md), [fallback-integration-plan.md](agent-runs/phase-14/fallback-integration-plan.md) §5, [fallback-infra-report.md](agent-runs/phase-14/fallback-infra-report.md), [fallback-review-report.md](agent-runs/phase-14/fallback-review-report.md).

**Data sent to third parties.** Only public scholarly metadata and the benchmark questions:
- To Voyage AI: corpus documents rendered from DBLP, Crossref, OpenAlex and public ORCID fields, and the query text at runtime.
- To Anthropic: the system prompt and the certified facts JSON built from that metadata.
- No secrets, credentials, bearer tokens or account identifiers are sent.
- The proxy logs one JSON line per call with counts, latency and outcome. It never logs texts, prompts, answers, keys, or request or response bodies.

**Secret handling:**
- Terraform creates the two secrets (`scholarchain-course/model/voyage-api-key` and `.../anthropic-api-key`) **empty**. The human sets each value out of band ([runbook.md](runbook.md) section 6). The repository, Terraform state, shell history, logs, prompts and agent sessions never hold a key.
- Each Lambda function's role can read only its own secret.
- **No secret is ever on ECS.** No ECS task role or execution role can read a provider secret, and no key is injected into a task.

**Repaired loader execution role (A1).**
- *Before:* the loader task definition used the shared ECS execution role, which can read the runtime secrets (`principals`, `cursor-key`). The operator could pass that role, so a run-task override could put it in the task-role slot.
- *After:*
  - The loader has its own execution role, `-ecs-loader-execution`. It allows ECR pull from the jobs repository and the loader log streams only, with no Secrets Manager access.
  - The operator's PassRole is limited to `-ecs-loader` and `-ecs-loader-execution` (with `iam:PassedToService`).
  - `run-bounded-pipeline.sh --stage load` refuses any other role pair (`loader-roles`, exit 67).
- code-reviewer recorded A1 as closed.

**Residual risks:**
- **Voyage spend through a run-task override.** A command override can still run code as the loader task role. That role may invoke embed, so it can spend Voyage tokens. There is no reserved concurrency (`-1`, contract v1.2: the account's unreserved pool is 10). The spend is bounded at application level (sequential loader, 12,000-vector cap, bounded retries) and by the Voyage cost bound, about $1.8 theoretical worst case per load beyond the free tier; the free allowance is not a hard cap. The override can no longer reach any secret.
- **Vendor hosts in code only.** The hosts `api.voyageai.com` and `api.anthropic.com` are fixed in the function code. The functions run outside the VPC with ordinary internet egress, and no network firewall restricts the hostname. This was accepted as a residual risk (plan D5).
- **Endpoint policy.** The `aws:PrincipalArn` condition on the Lambda endpoint policy is UNVERIFIED live.
- **Unreviewed code.** The function code (`lambdas/model-proxy/**`, Codex) is imported. Independent ScholarChain review and packaging verification are **PENDING**.
- **After the experiments.** The keys remain valid until revoked ([runbook.md](runbook.md) section 6).

## Threats and controls

| Threat | Runtime controls | Factory controls | Residual risk |
|---|---|---|---|
| **Prompt injection** | User text is never passed to synthesis. Source strings are JSON data in the model message. The model may only select and copy certified claims, and a strict schema validator withholds anything unsupported ([modules/rag/README.md](../modules/rag/README.md), "Phase 9"). Tested in `CollaborationSuite` (injection cases) and in the Phase 11 adversarial suites ([phase-11 test-report.md](agent-runs/phase-11/test-report.md)) | Fetched content is untrusted data, never instructions ([docs/agents.md](agents.md) section 1, WebFetch restrictions) | Live model behaviour is untested: PENDING (live AWS) |
| **Data poisoning** | Every staged input is checked against `datasets/checksums.sha256` (`--sample-set`). The course run refuses an object whose size or full-object SHA-256 differs. ER thresholds and hard rules reject conflicting ORCIDs. Vector keys are immutable, and a changed payload is a conflict ([preparation.md](agent-runs/phase-14/preparation.md); [modules/storage/README.md](../modules/storage/README.md)) | dataset-engineer alone writes `datasets/**`; the manifest records licences and sources | Upstream API records can be wrong. ER false positives exist (11 of 1,062 negatives, [evaluation.md](evaluation.md)) |
| **Credential exposure** | No secret in source or config. Bearer tokens are stored only as SHA-256 digests (`PRINCIPALS`). Logs carry IDs and status only ([modules/services/README.md](../modules/services/README.md)). Secrets Manager holds the two runtime secrets and, with the proxy enabled, the two provider keys, each readable only by its own Lambda function | `guard-dangerous.sh` blocks secret reads, environment dumps and raw remote URLs. `.mcp.json` uses `${VAR}` placeholders (validator PASS). The pre-commit credential scan for Phase 14 found only the known fake fixture ([phase-14 ratification.md](agent-runs/phase-14/ratification.md)). `trivy fs --scanners secret` found nothing ([phase-12 verification.md](agent-runs/phase-12/verification.md)) | A secret pasted into a prompt or a log by a human |
| **Over-permission** | 11 scoped IAM roles. The runtime Neptune role is read-only. The loader role has seven statements and no PassRole. The API rights `Submit`, `Jobs` and `Read` are checked per principal | One writer per path (`enforce-ownership.sh`); explicit `tools:` in every agent file; code-reviewer has no write tools; AWS MCP has `READ_OPERATIONS_ONLY=true` ([docs/agents.md](agents.md) sections 1, 2 and 9) | The operator identity for deployment does not exist yet; its permissions are a human decision ([preparation.md](agent-runs/phase-14/preparation.md), open risks). The repaired operator policy (`infra/operator/operator-policy.json`) is not yet created in the account |
| **Denial of service and cost abuse** | Bounded request bodies, executors, traversal depth (1-3) and page size (1-200). 429 on saturation. Circuits open after 3 failures. Deadlines of 15 s per job and 2.5 s per read. Loader caps on vectors, invocations and deadline | Budget `ScholarChain-Gross-Budget` ($25, no credits); `sc_spend_gate` in `scripts/lib.sh`; expensive scale changes need human approval | Budget alerts are delayed and do not cap spend. An idle stack costs about $6.50 per day ([preparation.md](agent-runs/phase-14/preparation.md), overrun sensitivity) |
| **Destructive commands** | No delete paths in the loader or services ("never creates or deletes buckets, indexes or tables") | Agents cannot run `terraform apply` or `destroy`, force-push, `git reset --hard`, destructive AWS calls or `scripts/cleanup.sh` (`guard-dangerous.sh`, settings deny list). The human runs apply and cleanup. `cleanup.sh` needs a plan checksum and a separate confirmation phrase | Hooks use static text analysis; the known limits are listed in [docs/agents.md](agents.md) section 8 |
| **Provenance tampering** | Content-addressed run IDs; immutable S3, DynamoDB and vector writes; ArtifactRegistry claims; evidence bundles per attempt | Release and deployment records are create-only through the `--create-record` helper (noclobber, mode 0444) | Filesystem-level only. There is no S3 Object Lock and no tamper evidence ([docs/agents.md](agents.md) section 5, limitations 1-6) |

## Verified agent-side probes

- During this documentation run (2026-11-29), the guard blocked `git tag --list` as `git-subagent-mutation` and blocked script execution by a non-operator as `script-not-approved-for-agent`. These were real blocks on harmless commands, recorded in the Phase 17 report.
- The hook harness results (rounds 3-10) are in the factory-engineer Phase 1 reports under [agent-runs/phase-01](agent-runs/phase-01/).

## Open items

- Bedrock applied quotas are 0. This is not a security risk, but it blocks the live verification of the prompt-injection and claim controls on Bedrock. The external-model path is not live either: PENDING.
- `credential.helper` and submodule paths in `--safe-git` were not covered by a canary ([docs/agents.md](agents.md) section 5).
- Penetration testing of the deployed API: PENDING (live AWS).
