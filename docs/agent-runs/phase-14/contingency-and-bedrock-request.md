# Bedrock quota request and contingency submission strategy

> **Superseded as the primary strategy (2026-11-29, human update).** We follow the professor's classroom instruction and the accommodations he approved for classmates with the same Bedrock restriction: Voyage AI `voyage-4-lite` embeddings and direct Anthropic API synthesis. Bedrock stays configurable. **This project does not claim individual approval.** The professor said that documenting the blocker alone is not enough and that students should not wait for AWS Support. Tier B and Tier C below are therefore no longer acceptable as the main plan; they remain fallbacks of last resort only. The current plan is `fallback-integration-plan.md`.

Prepared by the orchestrator on 2026-11-29, about 17:30 CST, during the human's absence. This is a plan, not evidence of any action. Nothing here has been sent, run or deployed. Deadline: **Monday 2026-11-30, 20:00 CST**.

## 1. The blocker (measured, read-only, 2026-11-29)

`service-quotas list-service-quotas --service-code bedrock` in us-east-1 shows these **applied** values:

| Model | Quota | Code | Applied | AWS default |
|---|---|---|---:|---:|
| Titan Text Embeddings V2 | On-demand requests per minute | `L-26C560CE` | 0 | 6,000 |
| Titan Text Embeddings V2 | On-demand tokens per minute | `L-DE641971` | 0 | 300,000 |
| Nova Micro | On-demand tokens per minute | `L-CFA4FA0D` | 0 | (default per console) |
| Nova Micro | On-demand requests per minute | `L-E118F160` | 0 | (default per console) |

Model access shows as authorized, but a quota of 0 throttles every InvokeModel call. That blocks vector ingestion (S3 Vectors) and answer synthesis.

**Minimum need** (orchestrator arithmetic; infra-engineer is confirming adjustability):
- Titan V2 embeddings: 11,832 calls within the 90-minute loader deadline is about 132 requests/min. Text is at most 1,856 B, so roughly 500 tokens per call worst case, about 66,000 tokens/min. Asking for **at least 600 requests/min and 300,000 tokens/min** leaves margin.
- Nova Micro synthesis: smoke and benchmark queries (about 30, each a few thousand tokens). Asking for **at least 50 requests/min and 100,000 tokens/min** is ample.

## 2. Support request text (human sends; nothing sent by agents)

Send it from the Service Quotas console (us-east-1, Amazon Bedrock, each quota → "Request increase at account level"). If the console says the quota is not adjustable, use AWS Support Center → Create case → "Service limit increase" → Amazon Bedrock. Paste:

> Subject: Amazon Bedrock on-demand quotas applied at 0 in us-east-1: Titan Text Embeddings V2 and Nova Micro
>
> Our account's applied on-demand quotas for Amazon Bedrock in us-east-1 are 0, although the AWS defaults are non-zero and model access is granted:
> - Titan Text Embeddings V2: On-demand InvokeModel requests per minute (L-26C560CE) = 0; tokens per minute (L-DE641971) = 0
> - Amazon Nova Micro: On-demand tokens per minute (L-CFA4FA0D) = 0; requests per minute (L-E118F160) = 0
>
> Use case: a university course project (cloud computing) that embeds about 12,000 short scholarly-metadata documents once (Titan V2, 256 dimensions) into Amazon S3 Vectors, and runs about 30 short evidence-grounded synthesis queries (Nova Micro). The workload is a single bounded batch with a hard spend ceiling of $25.
>
> Requested values: Titan Text Embeddings V2: 600 requests/min and 300,000 tokens/min (or the AWS default). Nova Micro: 50 requests/min and 100,000 tokens/min (or the AWS default).
>
> Timing: the course deadline is 2026-11-30 20:00 US Central. A same-day restoration to the defaults would be sufficient.

Do not include the account ID in any repository file. The Support console already knows the account.

**Read-only check worth doing first (human, about 2 min):**
- In the Service Quotas console, filter Bedrock by "Nova Micro" and look for **cross-region inference** quotas. Those are separate quota codes. If they are non-zero, the US inference profile (`us.amazon.nova-micro-v1:0`) might work for synthesis. Using it would be a configuration change that needs review, and IAM for the inference-profile ARN.
- Titan Text Embeddings V2 is not expected to have a cross-region profile; this is unverified.
- Agents did not run this check, because no cloud calls are authorized.

**infra-engineer findings** (`deployment-handover.md` §4, from the AWS docs):
- On-demand quotas are not adjustable through Service Quotas.
- **Titan V2 has no cross-Region inference profile**, so use a **Support Center "Service limit increase" case for Amazon Bedrock**. That console form works on the Basic plan.
- For Nova Micro, raising the "Cross-Region InvokeModel tokens per minute" quota through Service Quotas is an alternative route.
- Also check **"Cross-Model Max Tokens Per Day"** read-only; if it is 0, it blocks everything.
- Its minimums are close to the estimates above: Titan at least 200 RPM and 150,000 TPM; Nova Micro at least 10 RPM and 60,000 TPM.

**Ordering constraint** (`deployment-handover.md` §0, B1): every operator script refuses a dirty tree. All Phase 16 and 17 preparation files must be committed, with human authorization, **before** packaging. After that, HEAD must not change until quiesce. Deployment evidence goes only under `reports/deployments/**` and `reports/releases/**`.

## 3. Contingency strategy

The README's minimum acceptance criteria and baseline require a runtime query answered with evidence IDs and **S3 Vectors storing and retrieving real embeddings**. Without Bedrock quota, that gate cannot be met honestly on AWS. The strategy maximizes what can be met and keeps every substitution honest and disclosed.

### Tier A: quota raised by Monday about 12:00 CST
Run the full staged sequence from the deployment command sheet. Estimated time:

| Step | Estimate |
|---|---|
| Foundation apply | about 30-45 min |
| Publish | about 20 min |
| Enabled apply | about 30-45 min, Neptune creation |
| EMR pipeline run | about 1.5 h |
| Load | at most 90 min |
| Activation and smoke test | about 30 min |

That is about 4.5-6 h of wall time, so **start the Bedrock-independent steps immediately on return (Tier B order) whatever the quota state**, and add the vector and synthesis steps when the quota lands.

### Tier B: quota not raised by Monday about 12:00 CST
Deploy and evidence everything that does not need Bedrock, at the same cost bound:
1. Foundation, publish, and the enabled plan and apply: Terraform, Neptune, DynamoDB, ECS services, S3 Vectors indexes created by Terraform.
2. **EMR distributed run** of Hadoop, ER and Spark on `enriched-2026-11-29`. This secures the EMR-run, distributed-Spark and elasticity evidence (EMR baseline and burst manifest).
3. **Graph-only load into Neptune.** This needs the loader's graph step alone. service-engineer used a `LOAD_STEPS=vectors` setting in its probe, so step selection appears to exist. Whether `graph` alone is accepted and wired through the task definition is UNVERIFIED and must be checked before relying on it.
4. Services: health, readiness, graph-backed endpoints (neighbors, evidence), and a query that **abstains** for lack of semantic context or synthesis. This is honest evidence of the claim verifier and abstention, not of a full answer.
5. **Disclose the blocker with evidence.** The quota listing (read-only), the Support case number, and the unchanged local evidence:
   - end-to-end fake-backed load of 11,832 unique vectors (explicitly a fake embedder, not real embeddings);
   - 525 tests.
6. **Email the instructor early (Monday morning).** Ask whether an approved substitute is acceptable for the S3 Vectors and synthesis criteria, given an AWS-side quota of 0 that the student cannot change. The README allows "instructor-approved substitute" for Neptune and S3 Vectors. Do not present any substitute as Bedrock output.

Expected exposure if Tier B is the outcome (README deductions, estimate): S3 Vectors without real embeddings, up to -2; the core query criterion is at risk unless the instructor accepts the documented quota blocker. That is why the early instructor email matters most.

### Tier C: no time for the cloud at all
Submit the local evidence only:
- Terraform plans with checksums;
- the local Hadoop, ER and Spark run;
- the fake-backed load;
- the tests and reviews.

Every cloud item is marked PENDING, with the blocker evidence. This is the floor. Avoid it by starting Tier B steps on return.

### What must never happen
- No fake embeddings uploaded to S3 Vectors as if real.
- No synthetic answers presented as model output.
- No claim of live runs that did not happen.
- No spend beyond the $18 shutdown threshold.

## 4. Decision points for the human
| When | Decision |
|---|---|
| On return (about 21:30 Sun) | Send the quota requests and Support case; configure budget alerts; create the operator identity; authorize the foundation plan and apply |
| Mon about 09:00 | Email the instructor about the quota blocker, if not yet resolved |
| Mon about 12:00 | Tier A or Tier B, based on quota state |
| Mon about 17:00 | Freeze evidence; quiesce or cleanup per the runbook; final review and commit before 20:00 |
