# External model proxy contract (Voyage AI and Anthropic through Lambda): v1

Orchestrator, 2026-11-29. This is the one shared contract between Codex (`lambdas/model-proxy/**`), rag-engineer, service-engineer and infra-engineer. Any change needs the orchestrator and human sign-off. The scope is implementation and offline tests only. No AWS mutation, paid API call, credit purchase, apply or merge.

## Basis
We follow the professor's classroom instruction and the accommodations he approved for classmates (Jose Olmos, Manan Patel) with the same Bedrock restriction: Voyage `voyage-4-lite` embeddings and direct Anthropic API synthesis. **This project does not claim individual approval.** Bedrock stays the default provider.

## Architecture
- ECS tasks stay in their private subnets (no public IP, no NAT).
- They call `lambda:InvokeFunction` (RequestResponse) on two **exact function ARNs**, through a **Lambda interface VPC endpoint** with private DNS.
- The two functions are **outside any VPC**. They reach only the fixed vendor hosts `https://api.voyageai.com` and `https://api.anthropic.com`, and read their own key from Secrets Manager. No function URL, public ECS IP or API Gateway exists.

## Names and configuration

| Item | Value |
|---|---|
| Embed function | `scholarchain-course-model-embed`, handler `scholarchain_model_proxy.embed.handler` |
| Synthesis function | `scholarchain-course-model-synthesize`, handler `scholarchain_model_proxy.synthesize.handler` |
| Runtime | `python3.12`, `arm64`, memory 256 MB, timeout 60 s, reserved concurrency 2 each |
| Lambda env | `PROVIDER_SECRET_ARN` (the function's own secret), `ALLOWED_MODEL` (`voyage-4-lite` or `claude-haiku-5-5`), embed only: `ALLOWED_DIMENSION=256` |
| Secrets | `scholarchain-course/model/voyage-api-key` and `scholarchain-course/model/anthropic-api-key`. Each SecretString is the raw key. Terraform creates them **empty**, and the human sets their values out of band. Each function can read only its own secret. |
| ECS config (services and loader) | `EMBEDDING_PROVIDER=bedrock\|voyage-lambda` (default `bedrock`), `SYNTHESIS_PROVIDER=bedrock\|anthropic-lambda` (default `bedrock`), `EMBEDDING_FUNCTION_ARN`, `SYNTHESIS_FUNCTION_ARN`, plus the existing `EMBEDDING_MODEL=voyage-4-lite`, `EMBEDDING_REVISION=voyage-4-lite-256-v1`, `EMBEDDING_DIMENSION=256` and `SYNTHESIS_MODEL=claude-haiku-5-5` |
| IAM | Loader task role: invoke **embed only**. Query task role **and jobs task role**: invoke **embed and synthesize** (amendment v1.1, the human chose "Grant jobs access" on 2026-11-29 after code-reviewer's finding). No ECS role gets the provider secrets. |

## Wire format (JSON, UTF-8; Lambda sync payload)
All responses carry `"version": 1`. **Expected failures are returned as an `error` object in a normal response**, not as a Lambda `FunctionError`. An unexpected exception raises, and the caller treats a `FunctionError` as `internal` and does not retry it.

### Embed
- **Request:**
  ```json
  {"version":1,"model":"voyage-4-lite","inputType":"document"|"query","outputDimension":256,"texts":["..."]}
  ```
  The proxy rejects with `invalid_request` when:
  - `model` is not `ALLOWED_MODEL`, or the dimension is not `ALLOWED_DIMENSION`;
  - `inputType` is outside the set;
  - there are not 1-64 texts;
  - a text is empty or over 16,384 UTF-8 bytes;
  - the texts total more than 512 KiB;
  - the payload has an unknown field.
- **Success:**
  ```json
  {"version":1,"model":"voyage-4-lite","dimension":256,"embeddings":[[float,...],...],"usage":{"totalTokens":int}}
  ```
  The embeddings are in input order. Before returning, the proxy checks that the count equals the number of texts, that each length equals the dimension, that every value is finite, and that `totalTokens` is ≥ 0. Any failure is returned as `bad_upstream_response`.
- **Vendor call:** `POST https://api.voyageai.com/v1/embeddings` with `{"model":…, "input":[…], "input_type":…, "output_dimension":256}` and `Authorization: Bearer <key>`. Embedding is synchronous; there is no Voyage batch API.

### Synthesize
- **Request:**
  ```json
  {"version":1,"model":"claude-haiku-5-5","system":"...","factsJson":"...","maxTokens":int}
  ```
  The proxy rejects with `invalid_request` when:
  - `model` is not `ALLOWED_MODEL`;
  - `maxTokens` is outside 1-4096 (`AnswerSynthesis.maxOutputTokens`);
  - `system` and `factsJson` together exceed 32 KiB;
  - the payload has an unknown field.
- **Success:**
  ```json
  {"version":1,"model":"claude-haiku-5-5","text":"...","stopReason":"end_turn"|"max_tokens","usage":{"inputTokens":int,"outputTokens":int}}
  ```
  - `text` is the concatenation of the response's `text` blocks only, at most 40 KiB (`AnswerSynthesis.maxOutputBytes`).
  - A `stop_reason` of `refusal` is returned as the error `refusal`.
- **Vendor call:** the official **`anthropic` Python SDK**, `messages.create`. Settings:
  - `model` and `max_tokens` from the request;
  - `system` from the request;
  - one user message containing `factsJson`;
  - `output_config={"effort":"low"}`;
  - no `temperature`, `top_p` or `top_k`, and no assistant prefill;
  - SDK `max_retries=0`, because the proxy owns retries.

### Errors
```json
{"version":1,"error":{"code":C,"retryable":bool,"message":"<short, no vendor body, no key>"}}
```

| Code | Retryable |
|---|---|
| `invalid_request` | no |
| `config` (missing or empty secret, or a model mismatch) | no |
| `rate_limited` (429) | yes |
| `upstream_unavailable` (5xx or connection) | yes |
| `timeout` | yes |
| `upstream_rejected` (other 4xx) | no |
| `refusal` | no |
| `bad_upstream_response` | no |

## Retries and bounds
- **Proxy:** at most 2 retries on 429, 5xx, connection and timeout errors. Exponential backoff with jitter. `retry-after` is honoured up to 10 s. Total wall time stays under 45 s.
- **Scala callers:** at most **1** retry on a retryable error, and none for synthesis. Lambda's own client retries for function errors are disabled.
- **Spend:** reserved concurrency (2) and the existing vector cap of 12,000 per course run bound Voyage use. Anthropic calls are bounded per experiment manifest.

## Logging
One JSON line per invocation:
```json
{"fn":…,"model":…,"items":n,"inputTokens"|"totalTokens":n,"outputTokens":n,"latencyMs":n,"outcome":code|"ok"}
```
Never log texts, prompts, answers, keys, request or response bodies, or vendor error bodies.

## Amendment v1.1 (2026-11-29, human)
- **Jobs access is authorized** with a narrow scope. The `-ecs-jobs` task role may invoke embed and synthesize on the exact unqualified ARNs only, the same as query. This keeps asynchronous queries working.
- **Anthropic funding:** $5 prepaid credit, auto-reload disabled, no further purchases. The model is `claude-haiku-5-5`. All inference bounds above stay unchanged: `maxTokens` ≤ 4096, no synthesis transport retry, at most 2 billed calls per question (the existing re-ask on an unparseable answer), and reserved concurrency 2. Every live call needs separate human authorization.
- **Voyage limits:** the free trial is 10,000 TPM and 3 RPM, and the published free allowance is 200M tokens. The human is adding a payment method to get the higher limits. **Under trial limits, loading the full corpus does not fit the 90-minute loader deadline.** At 3 RPM with 64 texts per request it needs at least about 62 minutes, and with the 10,000 TPM cap and roughly 2-3M corpus tokens it needs many hours. Do not start the vector load until the higher limits are confirmed. The proxy's 429 handling (honour `retry-after` up to 10 s, at most 2 retries) is unchanged.
- **Update, same day:** the human confirmed from the Voyage dashboard that the higher limits are active for `voyage-4-lite`: 16,000,000 TPM and 2,000 RPM. The vector-load hold above is lifted, subject to deployment authorization. Separately, the human reports that the AWS gross $25 budget has actual alerts at $10, $15 and $18.

## Amendment v1.2 (2026-11-29, human): Lambda quota deviation
- A read-only check by the human found `UnreservedConcurrentExecutions` = 10 in the account. AWS requires at least 100 to stay unreserved, so the reserved concurrency of 2 per function in the table above **cannot be applied**.
- The human authorized `model_proxy_reserved_concurrency = -1` (no reservation; the functions use the shared account pool of 10), on condition that -1 is verified to mean "no reservation", not throttling (0). No quota increase has been requested.
- **The spend bounds that remain are application-level:**
  - Scala retries: at most 1 for embed, 0 for synthesis;
  - at most 2 billed synthesis calls per question;
  - at most 2 vendor retries inside the proxy;
  - the 12,000-vector cap per course run;
  - a sequential loader;
  - the Anthropic $5 prepaid credit with auto-reload off, which is the hard cap;
  - Voyage's 200M free tokens.
- Concurrency above about 8-10 is throttled by Lambda (`TooManyRequestsException`, Transient).
- infra-engineer is verifying the -1 semantics and the aggregate bounds. The final integration review covers this.
- **Verified offline (infra-engineer):**
  - **Provider behaviour (aws 6.74.0):** an unset value plans as -1, its "no reservation" value. 0 plans as a real throttling reservation and is rejected by the variable validation. -2 is rejected by the provider.
  - **AWS API:** the PutFunctionConcurrency minimum is 0, so -1 can never become a reservation.
  - **UNVERIFIED offline:** which create and update calls the provider makes.
  - **Configuration:** course.tfvars is set to -1. The model_proxy terraform tests pass 11/0. A negative control with the course value set to 2 fails as expected.
- **Aggregate bounds:**
  - no other Lambda in this Terraform;
  - the query task admits 7 requests at once (HTTP semaphore);
  - the jobs poller runs 1 job at a time;
  - the loader makes 1 call at a time;
  - worst-case peak is about 9 simultaneous calls against the pool of 10;
  - worst case is 12 vendor requests per question;
  - spend hard caps: the Anthropic $5 prepaid credit and Voyage's 200M free tokens.
- **Experiment cap:** query-load concurrency stays at 6 or less, and never during a loader run (to be routed to experiment-engineer).

## Verification of the Voyage request limits (2026-11-29)
- **256 dimensions are supported.** Source: https://docs.voyageai.com/docs/embeddings (page dated 2026-08-10), voyage-4-lite row: "1024 (default), 256, 512, 2048". The parameter is `output_dimension`, and `input_type` accepts `query` and `document`.
- **Our request bounds are within the vendor limits.** The vendor allows 1,000 texts per list, 1M total tokens per request for voyage-4-lite, and 32,000 tokens per text. Our bounds are 64 texts per request, 16 KiB per text and 512 KiB per request.
- **The 200M free allowance is not a hard cap**, now that a payment method exists. Usage beyond it is billed at $0.02 per 1M tokens. Bounds per load run:
  - **Realistic:** about 3M tokens, $0.
  - **Theoretical worst case:** 12,000 vectors × about 4k tokens (a 16 KiB text) × 6 vendor attempts ≈ 288M tokens. That is about $1.8 beyond the free tier, or $5.76 if no free tier applied.
- **Reloads re-embed nothing:** the loader skips vectors that already exist (a measured rerun wrote 0).

## Embedding identity
`EmbeddingModelSpec(version = "voyage-4-lite-256-v1", dimension = 256)`. This keeps Voyage vectors and checkpoints distinct from the Titan ones; the existing vector index has the same shape (256). Corpus texts use `inputType=document` and runtime queries use `inputType=query`.
