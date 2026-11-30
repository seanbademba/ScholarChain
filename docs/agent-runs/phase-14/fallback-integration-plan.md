# External-model fallback (Voyage AI and Anthropic API) and loader secret repair: plan

Orchestrator, 2026-11-29 (CST). **This is a plan only.** No source change, agent launch, commit, AWS resource or paid API call has been made. It replaces Tier B and Tier C in `contingency-and-bedrock-request.md` as the primary strategy.

## 1. Basis (stated exactly)

We are following the professor's **classroom instruction**. In class he told students to rely on his answers to classmates who have the same Bedrock problem, instead of sending duplicate emails. He approved two classmates (Jose Olmos and Manan Patel) to use **Voyage AI `voyage-4-lite`** for embeddings and the **direct Anthropic API** for synthesis, because of Bedrock account restrictions. **This project does not claim its own individual approval.** It follows the classroom instruction and the accommodations approved for classmates.

The professor's conditions, as relayed by the human:
1. Keep the Bedrock integration configurable.
2. Show real embedding ingestion, retrieval and LLM synthesis.
3. Keep every other required component deployed and tested on AWS.
4. Document the models, configuration, costs and experimental evidence.
5. Keep cumulative gross AWS and external API spend within $25.
6. Expensive AWS resources may be terminated after the experiments.

He also said that documenting Bedrock as an external blocker is not enough on its own, and that students should not wait for AWS Support. The Support case may still be filed, but nothing waits on it.

## 2. Verified facts the plan rests on (read-only, 2026-11-29)

| Fact | Source |
|---|---|
| **The loader already has its own task role**, `-ecs-loader`. It has no Secrets Manager access: S3 Put and Get on the run objects, a scoped ListBucket, DynamoDB Get and Put, the Neptune loader, PutVectors, Titan invoke and an EFS mount. | `infra/terraform/loader.tf:59-108` |
| **The A1 root cause is the shared execution role.** The loader task definition uses `execution_role_arn = aws_iam_role.ecs["execution"]`, and that role has `secretsmanager:GetSecretValue` on both runtime secrets (`principals`, `cursor-key`). The operator can PassRole it, so a run-task override can put the execution role in the task-role slot. | `loader.tf:127`, `identity.tf:20-46` |
| **The VPC is fully private.** It has no internet gateway or NAT. The only paths out are the S3 and DynamoDB gateway endpoints plus interface endpoints (ECR, logs, Secrets Manager, `bedrock-runtime`, `s3vectors`, KMS). Services use `assign_public_ip = false`. **Neither Voyage nor Anthropic is reachable today.** | `network.tf`, `runtime.tf:260` |
| The model choice is already set by configuration. Embeddings use `EMBEDDING_MODEL`, `EMBEDDING_REVISION` and `EMBEDDING_DIMENSION`. Synthesis uses `SYNTHESIS_MODEL`. The vector index dimension comes from `var.embedding_dimension`. | `runtime.tf:169-172`, `loader.tf:25`, `data.tf:182` |
| These are the extension points. `BatchEmbedder` (`modules/storage/.../EmbeddingBatch.scala:19`) is implemented by `TitanV2Embedder` (`modules/rag/.../EmbeddingRetrieval.scala:27`). `CollaborationSynthesizer` (`modules/rag/.../RuntimeSynthesis.scala:29`) is implemented by `BedrockCollaborationSynthesizer`. The Bedrock clients are built in `ServiceMain.scala:174-224`. | source |
| **Voyage `voyage-4-lite`.** It costs $0.02 per 1M tokens. "The first 200 million tokens" are free per account for the voyage-4 family. The basic tier (Tier 1) is 16M TPM and 2000 RPM. "Tier 1 requires you add a payment method." The limits for accounts without a payment method are **not stated**. Whether it supports 256 output dimensions is **UNVERIFIED**. | docs.voyageai.com/docs/pricing and /rate-limits, fetched 2026-11-29 |
| **Anthropic API prices** per 1M tokens, input and output: `claude-opus-5-5` $4 / $20; `claude-haiku-5-5` $0.10 / $0.50. | skill model table, cached 2026-11-03 |
| **No free tier for the Anthropic API could be verified.** Assume prepaid credits are required. | orchestrator |
| AWS active credits are $120. The budget counts gross spend, excluding credits: target $10-15, shutdown at $18, ceiling $25. | `preparation.md:10-11` |

## 3. Decisions needed (human)

| # | Decision | Recommendation |
|---|---|---|
| D1 | **Who pays for the Anthropic API**, given a $0 personal authorization. AWS credits do not cover it. | It blocks synthesis, so it must be settled first. Choose among: (a) authorize a small prepaid amount, for example $5, counted inside the $25 gross ceiling; (b) a course, department or instructor key or credit; (c) ask whether "Claude Platform on AWS" (Anthropic-operated, billed through AWS) can use AWS credits, which is UNVERIFIED and not recommended under time pressure. |
| D2 | **The Voyage account and payment method.** The 200M free tokens make the expected cost $0. Without a payment method, the rate limits are unknown and may be very low. | Add a payment method so Tier 1 applies. Expected charge $0, worst case under $0.15. This is a spending authorization of at most $1, so it is yours to give. |
| D3 | **The synthesis model.** | `claude-opus-5-5` is the default and the most capable: about 100 calls cost about $3-4 (estimate in §6). `claude-haiku-5-5` costs about $0.10 for the same calls. Choosing Haiku to save money is your decision. Either way the model ID is configuration and is recorded in the evidence. |
| D4 | **Ownership split, Codex included.** | **Option A (fastest, recommended):** Codex writes only two new adapter files and their tests in a separate git worktree, and nothing else. Owning agents do the rest (§4). Codex is not a rostered agent, so its patch enters the repository only through your commit, after code-reviewer's independent review. Record this as a one-time exception in `docs/agent-runs/phase-14/`, with no edit to the agent constitution. **Option B:** rag-engineer writes the adapters and Codex acts only as a second, independent reviewer. That is slower by about 1 h. |
| D5 | **How tasks reach the internet.** | **One NAT gateway in a new public subnet, behind a Terraform switch `enable_external_model_egress` (default false, true for course).** Only the loader and query security groups get HTTPS egress on 443. Cost is about $0.05/h plus $0.045/GB, roughly $1-2 for the window, and it is removed after the experiments. AWS Network Firewall, which could restrict by hostname, costs about $0.40/h and is not recommended. The hostname restriction is enforced in the application instead: fixed base URLs, not configurable. Record this as an accepted residual risk. |
| D6 | **The A1 repair** (your instruction: repair it, do not accept the risk). | Give the loader its own execution role `-ecs-loader-execution`. Its rights: ECR pull, writing to the loader log group, and `GetSecretValue` on **only** the Voyage key secret. The operator policy's PassRole is limited to `-ecs-loader` and `-ecs-loader-execution`, with `iam:PassedToService = ecs-tasks.amazonaws.com`. The shared execution role stays with the services and can no longer be passed by the operator. **Residual risk:** an override can still read the Voyage key, which you created yourself. Limit it by rotating or revoking the key after the experiments. |
| D7 | **The professor's basis** (§1) and the deadline deviation. | Record them in `docs/agent-runs/phase-14/` and in `reports/final-report.md`, exactly as worded in §1. |
| D8 | **The embedding dimension.** | Keep 256 if `voyage-4-lite` supports it (rag-engineer checks the official docs). Then only the model metadata changes, not the index shape. If it does not, use the nearest supported dimension and change `var.embedding_dimension`, which replaces the empty index before any load. |

## 4. Implementation work orders (parallel; once D1-D8 are decided)

| Track | Owner | Scope | Est. |
|---|---|---|---|
| I1 Infra | infra-engineer | <ul><li>A1 repair (D6): new loader execution role, task definition change, operator policy JSON (PassRole limit; remove the EMR staging statement after step (c); drop `aws-portal:ViewBilling`; add `aws:MultiFactorAuthAge` to the trust policy).</li><li>Secrets `scholarchain-course/runtime/{voyage-api-key,anthropic-api-key}` created **empty** by Terraform. Values are set by you only (§5).</li><li>Injection: the loader gets only the Voyage key; the query service gets both. Each goes through the ECS `secrets` field, not an environment value.</li><li>Variables `embedding_provider` (bedrock\|voyage) and `synthesis_provider` (bedrock\|anthropic), with course tfvars set to voyage and anthropic. Bedrock endpoints and IAM stay available behind the bedrock setting.</li><li>The NAT egress switch (D5).</li><li>Updated gross cost estimate, Terraform tests, fmt, validate and plan.</li></ul> | 1.5-2 h |
| I2 Adapters | Codex (Option A) or rag-engineer | <ul><li>`VoyageEmbedder extends BatchEmbedder`: POST `https://api.voyageai.com/v1/embeddings`; `input_type` document or query; output dimension from configuration; batches bounded below Voyage's documented per-request limits; 429 and 5xx retried with bounded backoff; dimension, count and finiteness checked; `usage.total_tokens` goes to `reportedInputTokens`.</li><li>`AnthropicCollaborationSynthesizer extends CollaborationSynthesizer`: the Messages API at `https://api.anthropic.com` through the **official Anthropic Java SDK** (`com.anthropic`), the skill default for Scala. Model ID from configuration; existing input and output bounds kept; **no `temperature`**, because current models reject it; the response checked for `stop_reason`, including refusal; token usage recorded.</li><li>Both read the key from an environment variable injected by ECS, never log it, and use fixed hosts. Tests are offline with a stub HTTP layer: request shape, error mapping, bounds, refusal, dimension mismatch, and key redaction.</li></ul> | 1.5-2 h |
| I3 Build | build-engineer | Add the Anthropic Java SDK to the dependency ledger (exact version from Maven Central), and check that the assembly and image stay within bounds. Voyage uses the JDK `java.net.http` client, so it needs no new dependency. | 0.3 h |
| I4 Wiring | service-engineer | Select the provider by configuration in `ServiceMain` and `SnapshotLoad` (the Bedrock path is unchanged and is the default outside course). Fail fast on a missing key. Readiness does not call paid APIs. | 0.5-1 h |
| I5 Docs | documentation-engineer | Update `service-limits`, `threat-model` (third-party data processing: public scholarly metadata only, no secrets; egress), `runbook` (key handling, revocation), the final report, and the cost table. | 0.5 h |

After that, there is **one consolidated `sbt check`** (the test marker is refreshed only by that run), Terraform tests and plan, then **one combined code-reviewer review** of I1-I5 and the operator policy. Then you ratify, commit and push, and the clean-tree `REV` is fixed.

## 5. Security controls
- The keys are created by you in the Voyage and Anthropic consoles. Their values are set with `aws secretsmanager put-secret-value --secret-id … --secret-string file:///dev/stdin`, or in the console. They never appear in the repository, shell history, logs, prompts or agent sessions. Agents never read them.
- Per-key spend limits: if the Anthropic console offers an organization or workspace monthly limit, set it to about $5. On Voyage, keep within the free-token allowance and watch usage.
- After the experiments: revoke both keys, set the egress switch to false, and remove the NAT gateway.
- The data sent outside AWS is public scholarly metadata only (DBLP, Crossref, OpenAlex, ORCID public fields) and the benchmark questions. No secrets or credentials go out.
- Bedrock's IAM permissions and endpoints are kept, selected by configuration (condition 1).

## 6. Cost estimate (gross, before credits)
| Item | Estimate |
|---|---|
| Voyage corpus embedding: 11,832 docs, at most about 6M tokens worst case, plus queries | $0 (free allowance); at most $0.15 at list price |
| Anthropic: about 30 benchmark + 10 smoke + about 60 experiment calls, about 5k input and 0.5k output each, plus thinking | Opus 5.5: about $3-4 (budget $5). Haiku 5.5: about $0.10 |
| NAT gateway and public IPv4 for about 24 h | about $1-2 |
| AWS deployment, EMR and experiments (existing plan) | $10-15 target, unchanged |
| **Total** | **about $12-21, under the $25 ceiling.** It holds only if query-load experiments that call synthesis stay capped. Load at concurrency above 1 must count against the Anthropic budget, or run in retrieval-only mode. |

## 7. Ordering (fastest path)
1. **Now, you.**
   - Decide D1-D8.
   - Create the Voyage and Anthropic accounts and keys (do not share the keys).
   - Create the budget alerts.
   - Optionally file the Bedrock Support case (nothing waits on it).
2. **In parallel, after the decisions.** I1, I2, I3 and I4, then I5. **Also in parallel:** if infra-engineer confirms the foundation layer is unaffected by I1, you may run the foundation plan and apply right away. This is UNVERIFIED and infra-engineer must confirm it.
3. **Then the checks:** the consolidated `sbt check`, the Terraform tests and plan, and the combined review.
4. **Then you:**
   - ratify, commit and push;
   - create the operator role from the repaired policy with `REV`;
   - put the secret values.
5. **First connectivity smoke test (paid; your go-ahead).** One Voyage call with one text, and one Anthropic call with a fixed prompt. Record the token counts.
6. **The staged deployment** from `deployment-handover.md`: (a) → (c) → (d1) → (e) → (d2) → (b) → (f) → (g) → (h).
   - (f) now loads the graph and the **real Voyage vectors**.
   - (g) runs the smoke test and real queries with Anthropic synthesis.
   - Export the EMR scaling metrics during (e).
7. **Then:**
   - the experiments (manifests approved by you; the runners need an experiment-engineer work order);
   - your relevance and answer labels;
   - the ER gold labels.
8. **Before about 17:00 Monday:** freeze the evidence, terminate the expensive resources (EMR, NAT, Neptune) per the runbook, revoke the keys, and do the final docs, review and commit.

Rough timing: implementation and review about 3-4 h, deployment about 5 h, experiments and labels about 3-4 h. This fits before the deadline only if the decisions and implementation start tonight.
