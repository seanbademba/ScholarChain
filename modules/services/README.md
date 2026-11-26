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

The query process reuses `CollaborationWorkflow` for synchronous requests. Async requests only create durable state. The jobs process polls bounded pages, leases by atomic compare-and-set, and replaces expired claims up to three attempts. Final state is fenced by revision. Retries after a crashed worker can repeat a bounded dependency operation. The latest winning attempt supplies the job result and audit. Raw query text is retained only while a queued or running request needs it, then cleared from the job state. The local shared file store is bounded and uses atomic replacement and interprocess file locks on a local filesystem. Configured mode uses the storage-owned persistence and graph readers.

`JOB_DEADLINE_MS` defaults to 15000 and `READ_DEADLINE_MS` to 2500. The query deadline covers state claims, workflow execution, evidence persistence and status checks through a bounded command executor distinct from the workload executor. Async workers use the same bound per attempt. A timed-out caller can retry with its original idempotency key to check durable state. Retryable read failures receive at most one retry under the original deadline. Workflow execution does not use blind request retries. Dependency circuits open after three failures or deadlines for ten seconds and allow one recovery probe.

Before starting the listener, the service sets bounded defaults for the pinned Corretto/OpenJDK 17 HttpServer: `sun.net.httpserver.maxReqTime=2` seconds, `sun.net.httpserver.maxRspTime=65` seconds and `sun.net.httpserver.timerMillis=100` milliseconds. Optional JVM overrides must stay in the supported ranges 1–10 seconds, 1–90 seconds, and 100–1000 milliseconds respectively. These internal properties are implementation-specific and read at HttpServer initialization. Keep TLS ingress and its own bounded request policy in production. Request bodies, executors, traversal and result pages are also bounded. HTTP examples use the supported single-operation planner.
