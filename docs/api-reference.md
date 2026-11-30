# API reference

Source: the README "REST API contract" (README.md lines 2388-2580) and the implemented routes in `modules/services` (`HttpService.scala`, `Protocol.scala`, [modules/services/README.md](../modules/services/README.md)). Where they differ, **the implementation is stated**. The routes are covered by `ServiceSuite`, `ServicesBoundedIntegrationSuite` and `Phase11ApiSuite`. There is no live endpoint yet: PENDING (live AWS).

Authentication: `Authorization: Bearer <token>`. The server holds only SHA-256 digests, with rights `Submit`, `Jobs` and `Read`. Every response carries request and trace IDs.

| Role (port) | Method and path | Notes |
|---|---|---|
| query (8080) | `POST /v1/query` | 200 synchronous; 202 asynchronous (`"mode":"asynchronous"` or `Prefer: respond-async`) with a `Location` header |
| jobs (8081) | `GET /v1/jobs/{jobId}`, `GET /v1/jobs/{jobId}/result` | result: 202 while queued or running, 200 when complete, typed error when failed |
| read (8082) | `GET /v1/evidence/{evidenceId}` | subject-scoped; `score: null` |
| read | `GET /v1/explain/{queryId}` | the winning attempt's plan, stages, evidence IDs, score components, prompt and model versions, verification outcomes |
| read | `GET /v1/graph/nodes/{nodeId}`, `GET /v1/graph/nodes/{nodeId}/neighbors` | `direction=in\|out\|both` (default both), `depth=1..3` (default 1), `limit=1..200` (default 20), `edgeTypes` from `COAUTHORED_WITH, AUTHORED, HAS_TOPIC, AFFILIATED_WITH, PUBLISHED_IN`, opaque `cursor` |
| all | `GET /healthz`, `GET /readyz`, `GET /metrics` | liveness makes no remote call |

## POST /v1/query request (implemented)

Accepted top-level keys: `question` (required), `mode` (`synchronous|asynchronous`), `constraints`, `analysis`, `retrieval`, `output`.

- `constraints`: `yearFrom` and `yearTo` (both or neither, a stored window), plus at most one value each of `topics`, `venues` and `institutions`.
- `output`: only `includeEvidence`, `includeScores` and `includeUncertainty`, each `true`.
- Compound `analysis` and `retrieval` overrides from the README example are **not supported** and return 422. The v1 planner chooses one operation from the question: ranking, lookup, direct collaboration, shortest path, community, bridge, temporal trend, team size or semantic evidence. Quote researcher names.

Example (from the local contract):

```text
POST /v1/query
Content-Type: application/json
Authorization: Bearer <token>
Idempotency-Key: bounded-sync-1

{"question":"Focus on direct collaborators between \"Ada Fixture\" and \"Ben Fixture\"","mode":"synchronous"}
```

The response holds the typed answer, `claims[]` (each with `evidenceIds` and verification status), and `links.evidence` (a list of `/v1/evidence/{id}`) and `links.explain` (`/v1/explain/{queryId}`). Repeating an idempotency key returns the existing job or answer. A changed payload with the same key returns 409.

## Errors

The body contains `code`, a safe `message`, `traceId` and `retryable`.

| Status | Code |
|---|---|
| 400 | `INVALID_REQUEST` |
| 401 | `UNAUTHENTICATED` |
| 403 | `FORBIDDEN` |
| 404 | `NOT_FOUND` |
| 409 | `CONFLICT` |
| 422 | `UNSUPPORTED_CONSTRAINT` |
| 429 | `CAPACITY_EXCEEDED` (retryable) |
| 502 | `DOWNSTREAM_FAILURE` (retryable) |
| 503 | `UNAVAILABLE` (retryable) |
| 504 | `DEADLINE_EXCEEDED` (retryable) |
| 500 | `INTERNAL_ERROR` |

Differences from the README: the README's `/v1/queries/{id}/evidence` link is implemented as a list of per-evidence URLs. The README field `error` is implemented as `code`. No OpenAPI file is committed.
