# Phase 10 REST services

The services assembly starts exactly one role from argv. Launch separate processes or containers from the same packaged artifact. Each role has its own listener, request admission and dependency circuits. Jobs and read APIs access state directly without routing requests through the query process.

| Role | Default port | Routes |
|---|---:|---|
| `query` | 8080 | `POST /v1/query` |
| `jobs` | 8081 | `GET /v1/jobs/{jobId}`, `GET /v1/jobs/{jobId}/result`, durable work polling |
| `read` | 8082 | `GET /v1/evidence/{evidenceId}`, `GET /v1/explain/{queryId}`, `GET /v1/graph/nodes/{nodeId}`, `GET /v1/graph/nodes/{nodeId}/neighbors` |
| All | per role | `GET /healthz`, `GET /readyz`, scoped `GET /metrics` |

## Local contract

```text
POST /v1/query
Content-Type: application/json
Authorization: Bearer <bearer>
Idempotency-Key: bounded-sync-1

{"question":"Focus on direct collaborators between \"Ada Fixture\" and \"Ben Fixture\"","mode":"synchronous"}
```

This returns HTTP 200, the Phase 9 typed answer and claims, and links for evidence and explain. With `"mode":"asynchronous"`, or `Prefer: respond-async` with no conflicting mode, the response is 202 and includes a stable job ID, job status URL and matching Location header. Read a queued or running job's result for 202, the complete result for 200, or a typed error for a failed job. A repeated idempotency key in the same subject scope returns the existing job or answer. A changed payload or mode returns 409. When no key is supplied a fresh request is created.

The evidence endpoint exposes canonical subject-scoped content with `score: null`. The explain endpoint reads the winning attempt's own verified evidence bundle and recorded workflow stages. Its score components provide semantic vector distances or typed stored researcher metrics where present. Supporting IDs and default graph evidence placeholders are never reported as scores.

Optional constraints accept a closed year pair and at most one named topic, venue and institution as supported by Phase 9. Unsupported compound analysis and retrieval overrides return 422. Evidence, scores and uncertainty remain available in the published response. The underlying planner decides whether a requested scope has verified facts and may abstain.

Graph requests default to depth 1, direction both, edge type COAUTHORED_WITH, and limit 20. Allowed ranges are depth 1–3 and limit 1–200. Allowed types are COAUTHORED_WITH, AUTHORED, HAS_TOPIC, AFFILIATED_WITH and PUBLISHED_IN. Direction is in, out or both. Follow the opaque `nextCursor` without changing subject, node or constraints. A full last page can return a final cursor whose following page is empty.

Errors use 400 for malformed requests or excessive fields, 401 for absent/invalid credentials, 403 for missing capability, 404 for unavailable or inaccessible records, 409 for idempotency/state conflicts, 422 for unsupported constraints, 429 for local saturation, 502 for downstream failure, 503 for readiness or open circuit, 504 for deadlines, and 500 for unexpected handlers. All error bodies include a safe message, trace ID, code and retryability. Response headers carry generated request and trace IDs. Logs contain only IDs and status. Operations metrics contain counters without caller labels. Readiness checks state reachability and worker scheduling where applicable. Liveness performs no remote check.

## Composition and operation

```sh
sbt 'services/testOnly *ServiceSuite' 'services/testOnly *ServicesBoundedIntegrationSuite'
sbt 'services/runMain io.scholarchain.services.ServiceMain query'
sbt 'services/runMain io.scholarchain.services.ServiceMain jobs'
sbt 'services/runMain io.scholarchain.services.ServiceMain read'
sbt services/assembly
java -jar <services-assembly.jar> query
```

All processes require an explicit profile. Prefix configuration names below with `SCHOLARCHAIN_SERVICE_`. `PROFILE=local-fixture` is loopback-only and requires the same writable `FIXTURE_STATE_DIRECTORY` for the three processes. It uses source-labelled synthetic records and a deterministic fixture model. `PROFILE=configured` connects only when explicitly launched with deployment settings. Put the HTTP listener behind approved TLS ingress with bounded request time and network access. `BIND` defaults to loopback. Set `PORT` as needed.

Set `PRINCIPALS` to a JSON array of `{ "subject": "<stable-ID>", "sha256": "<hex digest>", "rights": ["Submit","Jobs","Read"] }` entries. Generate unpredictable role-scoped bearer tokens outside the repository and configure their digests only. Use one principal namespace, cursor key and backing state configuration across roles. `CURSOR_KEY` is an injected Base64-encoded random 32–64 byte key. Distribute credentials with the approved runtime secret mechanism. Request-derived IDs, payloads, cursor material, bearers, prompts and internal exceptions are excluded from logs and error detail. Jobs and explain are scoped by authenticated subject. Evidence records are indexed per authenticated subject. General graph reads require Read capability.

Configured roles require `REGION`, `STATE_TABLE`, `DUE_INDEX`, `GRAPH_RUN_ID`, `NEPTUNE_ENDPOINT`, and one `TABLE_<configName>` for each existing Phase 7 operational table. The durable service state table and sparse pending-work index follow the storage adapter contract. Query/jobs require `SPARK_ROOT`, `ENTITY_ROOT`, `ENTITY_RUN_ID`, `WINDOW_START`, `WINDOW_END`, and `SYNTHESIS_MODEL`. Optionally add comma-separated exact `COMPARISON_WINDOWS` and `VECTOR_BUCKET` with `SEMANTIC_BUCKET`, `EMBEDDING_MODEL`, `EMBEDDING_REVISION`, and `EMBEDDING_DIMENSION`. Mount the accepted persisted snapshot files read-only. Use least-privilege SDK identities and the read-only Neptune role. No cloud configuration or verification is performed by the local fixture run.

### Model providers (model proxy contract v1)

Only the `query` and `jobs` roles build an embedder and a synthesizer, the same roles as before. The `read` role and the local fixture profile ignore every setting below. The `load` command reads only the embedding settings (next section).

| Name | Values | Default | Required |
|---|---|---|---|
| `EMBEDDING_PROVIDER` | `bedrock` or `voyage-lambda` | `bedrock` (unset or blank) | no |
| `SYNTHESIS_PROVIDER` | `bedrock` or `anthropic-lambda` | `bedrock` (unset or blank) | no |
| `EMBEDDING_FUNCTION_ARN` | Exact unqualified Lambda ARN of the embed function | – | with `voyage-lambda` and `VECTOR_BUCKET` |
| `SYNTHESIS_FUNCTION_ARN` | Exact unqualified Lambda ARN of the synthesis function | – | with `anthropic-lambda` |
| `EMBEDDING_MODEL`, `EMBEDDING_REVISION`, `EMBEDDING_DIMENSION` | Bedrock: Titan V2 values as before. `voyage-lambda`: exactly `voyage-4-lite`, `voyage-4-lite-256-v1`, `256` | – | with `VECTOR_BUCKET` |
| `SYNTHESIS_MODEL` | Bedrock model ID, or `claude-haiku-5-5` for `anthropic-lambda` | – | yes |

The Bedrock path is unchanged. Startup fails before any client is built if a provider name is unknown (values are case-sensitive), or if a selected provider's ARN or model setting is missing or invalid. The provider names are checked even without `VECTOR_BUCKET`. The error names the setting, for example `missing or invalid setting SCHOLARCHAIN_SERVICE_EMBEDDING_FUNCTION_ARN`, and never prints its value. A Bedrock Runtime client is built only when one of the two providers is `bedrock`. A Lambda client with SDK retries disabled is built only when one of them is a Lambda provider. Every built client is closed on shutdown. Runtime queries are embedded with `inputType=query`. `/healthz`, `/readyz` and `/metrics` never invoke a model or a model-proxy function. With the Lambda providers, the task role needs `lambda:InvokeFunction` on the exact ARNs, reached through the Lambda interface VPC endpoint, and no Bedrock or provider-secret access.

The query process reuses `CollaborationWorkflow` for synchronous requests. Async requests only create durable state. The jobs process polls bounded pages, leases by atomic compare-and-set, and replaces expired claims up to three attempts. Final state is fenced by revision. Retries after a crashed worker can repeat a bounded dependency operation. The latest winning attempt supplies the job result and audit. Raw query text is retained only while a queued or running request needs it, then cleared from the job state. The local shared file store is bounded and uses atomic replacement and interprocess file locks on a local filesystem. Configured mode uses the storage-owned persistence and graph readers.

`JOB_DEADLINE_MS` defaults to 15000 and `READ_DEADLINE_MS` to 2500. The query deadline covers state claims, workflow execution, evidence persistence and status checks through a bounded command executor distinct from the workload executor. Async workers use the same bound per attempt. A timed-out caller can retry with its original idempotency key to check durable state. Retryable read failures receive at most one retry under the original deadline. Workflow execution does not use blind request retries. Dependency circuits open after three failures or deadlines for ten seconds and allow one recovery probe.

Before starting the listener, the service sets bounded defaults for the pinned Corretto/OpenJDK 17 HttpServer: `sun.net.httpserver.maxReqTime=2` seconds, `sun.net.httpserver.maxRspTime=65` seconds and `sun.net.httpserver.timerMillis=100` milliseconds. Optional JVM overrides must stay in the supported ranges 1–10 seconds, 1–90 seconds, and 100–1000 milliseconds respectively. These internal properties are implementation-specific and read at HttpServer initialization. Keep TLS ingress and its own bounded request policy in production. Request bodies, executors, traversal and result pages are also bounded. HTTP examples use the supported single-operation planner.

## Snapshot loader (`load` command)

`java -jar <services-assembly.jar> load` runs one bounded, one-off load and exits. It opens no listener and does not change the `query`, `jobs` or `read` roles. It loads one completed Spark graph run (with its entity-resolution run) from the read-only snapshot mount into Neptune, then into S3 Vectors. It reuses only existing contracts: `RuntimeSnapshotLoader`, `GraphLoadInput`, `GraphLoader`, `AwsGraphIngestion`, `SemanticCorpus`, `EmbeddingBatchQueue`, `TitanV2Embedder`, and the S3, DynamoDB and S3 Vectors adapters.

1. **Snapshot.** `RuntimeSnapshotLoader` checks the Spark and ER manifests, the windows, metrics, edges and communities. On a mismatch the loader stops before it writes anything.
2. **Graph** (`graph` step). The loader reads the completed `graph-nodes` and `graph-edges` run partitions and adds the snapshot's researcher metrics. `GraphLoader` validates the result and stages content-addressed openCypher CSV under `graph/v1/<run>/neptune/<digest>/`. The loader starts at most one Neptune bulk load per invocation and polls it to a terminal state within the deadline. ArtifactRegistry records each started job (`neptune-load-v1/<host:port>`, `<manifestKey>#attempt-<n>`) and a verified completion (`#complete`). A rerun skips a completed load and resumes polling a running one. After a failed load it starts the next attempt, up to 3 attempts per staged graph.
3. **Vectors** (`vectors` step). `SemanticCorpus.render` builds the documents from the same run's graph, community and path partitions. The document cap is checked before anything is staged. `EmbeddingBatchQueue` then stages and runs with Titan V2. Its reservations and completions skip finished vectors on a rerun. Before every provider batch the loader checks the invocation cap and the overall deadline. Work stops between batches, so the queue's reservation and completion records stay consistent.

Steps run in order and the loader stops at the first failure. The last line on stdout is exactly one `LOAD-RESULT ` line followed by compact JSON. Every key is always present, with `null` when a value is unknown. A step that was not selected is `null`. Logging goes to stderr at WARN (`scholarchain-loader-logback.xml`, selected only by this command). The exit code is 0 on success and 1 on any failure. Failure text is limited to the step, the storage operation, the failure kind and a bounded detail made of fixed text and IDs. It never contains setting values, credentials or source text.

```text
LOAD-RESULT {"schemaVersion":1,"status":"succeeded","steps":["graph","vectors"],"graphRunId":"run:v1:…","entityRunId":"run:v1:…","nonce":"fixture-nonce-1","codeRevision":"cccc…","graph":{"manifestKey":"graph/v1/run:v1:…/neptune-manifests/<sha256>.json","loadId":"fixture-load-1","attempt":1,"neptuneStatus":"LOAD_COMPLETED","skipped":false,"verticesStaged":3,"edgesStaged":3,"metricsStaged":2},"vectors":{"manifestKey":"semantic-context/v1/run:v1:…/embedding-work/<sha256>.json","modelVersion":"fixture-embedding-v1","documentsRendered":6,"documentsStaged":6,"vectorsWritten":6,"vectorsSkipped":0,"vectorsFailed":0,"embeddingInvocations":6,"reportedInputTokens":42},"failure":null,"elapsedMs":0}
LOAD-RESULT {"schemaVersion":1,"status":"failed",…,"failure":{"step":"vectors","operation":"load-cap","kind":"Rejected","detail":"documents exceed LOAD_MAX_VECTORS"},…}
```

These examples come from the local fixture in `SnapshotLoadSuite`. `failure.step` is one of `configuration`, `snapshot`, `graph`, `vectors`, `interrupted` or `unexpected`. `embeddingInvocations` counts texts sent to the provider (one Titan request each) and is an upper bound on billed requests. `reportedInputTokens` is the sum of Titan's `inputTextTokenCount`, or `null` if the provider reported none. `attempt` is `null` when a completed load was skipped.

### Configuration (prefix `SCHOLARCHAIN_SERVICE_`)

| Name | Meaning | Default | Required |
|---|---|---|---|
| `PROFILE` | Must be `configured` | – | yes |
| `REGION` | AWS Region, for example `us-east-1` | – | yes |
| `GRAPH_RUN_ID`, `ENTITY_RUN_ID` | Spark graph run and its ER run | – | yes |
| `SPARK_ROOT`, `ENTITY_ROOT` | Read-only snapshot roots (EFS `/snapshots/graph`, `/snapshots/entity`) | – | yes |
| `WINDOW_START`, `WINDOW_END` | Exact default window, as served by the runtime | – | yes |
| `COMPARISON_WINDOWS` | Comma-separated `YYYY-YYYY`, as served by the runtime | none | no |
| `TABLE_RunLedger`, `TABLE_EntityLinkCache`, `TABLE_QuerySession`, `TABLE_EvidenceBundle`, `TABLE_ArtifactRegistry` | Operational table names (the adapter requires all five; only RunLedger and ArtifactRegistry are accessed) | – | yes |
| `LOAD_STEPS` | `graph`, `vectors` or `graph,vectors` | `graph,vectors` | no |
| `GRAPH_BUCKET` | Lake bucket for the staged CSV (the Neptune import role reads it) | – | with `graph` |
| `NEPTUNE_ENDPOINT` | `https://<cluster endpoint>:8182` | – | with `graph` |
| `NEPTUNE_LOAD_ROLE_ARN` | Role associated with the cluster for S3 import | – | with `graph` |
| `SEMANTIC_BUCKET` | Lake bucket for semantic text and vector checkpoints (the runtime reads the same bucket) | – | with `vectors` |
| `VECTOR_BUCKET` | S3 Vectors bucket with the five existing indexes | – | with `vectors` |
| `EMBEDDING_PROVIDER` | `bedrock` or `voyage-lambda`, same as the query and jobs roles | `bedrock` | no |
| `EMBEDDING_FUNCTION_ARN` | Exact embed function ARN | – | with `vectors` and `voyage-lambda` |
| `EMBEDDING_MODEL`, `EMBEDDING_REVISION`, `EMBEDDING_DIMENSION` | Same values as the query and jobs roles | – | with `vectors` |
| `LOAD_MAX_VECTORS` | Document cap, checked before staging (1–15000) | 10000 | no |
| `LOAD_MAX_EMBEDDING_INVOCATIONS` | Provider text cap (1–16500) | `LOAD_MAX_VECTORS` + 10% | no |
| `LOAD_DEADLINE_MS` | Overall deadline (60000–7200000) | 2700000 | no |
| `LOAD_NEPTUNE_POLL_MS` | Load-status poll interval (1000–60000) | 15000 | no |
| `LOAD_VECTOR_BATCH_SIZE` | Texts per provider and vector batch (1–100) | 20 | no |
| `LOAD_NONCE` | Correlation ID `[A-Za-z0-9-]{1,64}` echoed in `LOAD-RESULT` | random UUID | no |
| `CODE_REVISION` | 40-hex source revision echoed in `LOAD-RESULT` | null | no |

The loader reads no secrets. `PRINCIPALS`, `CURSOR_KEY`, `STATE_TABLE`, `SYNTHESIS_PROVIDER`, `SYNTHESIS_FUNCTION_ARN`, `SYNTHESIS_MODEL` and the other service-only settings are ignored. With `voyage-lambda` the loader embeds corpus documents with `inputType=document` and builds no Bedrock client. Its task role then needs `lambda:InvokeFunction` on the embed function only, instead of the Bedrock row below. `SemanticCorpus.render` and `EmbeddingBatchQueue` each cap one run at 15,000 documents, so 15,000 is the absolute vector cap. The default stays at 10,000, the same as the Terraform `loader_max_vectors` default. SDK limits: S3, DynamoDB, Neptune data and S3 Vectors calls use a 30 s call timeout with 15 s per attempt, and Bedrock keeps the service bound of 3 s per call and 2 s per attempt.

### AWS access for a scoped task role

| Service | Actions | Resources |
|---|---|---|
| S3 | `s3:PutObject`, `s3:GetObject` (also covers the `HeadObject` used for an identical-replay check) | `<lake>/graph/v1/<graph run>/*`, `<lake>/semantic-context/v1/<graph run>/*` |
| S3 | `s3:ListBucket` with an `s3:prefix` condition that covers the full `semantic-context/v1/<graph run>/` keys | `<lake>`. The loader builds its semantic store with `listBeforeGet = true`. An exact-key `ListObjectsV2` (`maxKeys = 1`) decides absence before `GetObject`, so a missing vector checkpoint never depends on a 403-versus-404 answer. The write-only graph store and the service roles keep the default |
| DynamoDB | `dynamodb:GetItem` (strongly consistent), `dynamodb:PutItem` | RunLedger, ArtifactRegistry |
| Neptune data | `neptune-db:StartLoaderJob`, `neptune-db:GetLoaderJobStatus` | the cluster's data resource |
| S3 Vectors | `s3vectors:PutVectors` | the five index ARNs |
| Bedrock | `bedrock:InvokeModel` | `foundation-model/amazon.titan-embed-text-v2:0` |
| EFS | `elasticfilesystem:ClientMount` through the snapshot access point, mounted read-only | the snapshot file system |

The loader never creates or deletes buckets, indexes or tables. The Neptune import role (`NEPTUNE_LOAD_ROLE_ARN`) needs `s3:GetObject` and `s3:ListBucket` on the staged graph prefix. Run the task in the private subnets, with reachability to Neptune and the S3, DynamoDB, S3 Vectors and Bedrock Runtime endpoints.

`sbt 'services/testOnly *SnapshotLoadSuite'` covers the contract with local fakes, a generated snapshot fixture and a manual clock: rerun idempotency, both caps, the deadline, failed loads with bounded new attempts, configuration failures and role isolation. No AWS client is constructed and no model is invoked.
