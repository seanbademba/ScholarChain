# Phase 10 work order

Verbatim source: README.md lines 1589–1649 and 1651–1658.

```text
Use the service-engineer agent to implement ScholarChain RESTful microservices in Scala 3.

Required services:

1. Query API
- POST /v1/query
- Validate request.
- Create query ID and idempotency record.
- Start synchronous or asynchronous Graph-RAG workflow.
- Return answer or job reference.

2. Jobs API
- GET /v1/jobs/{jobId}
- GET /v1/jobs/{jobId}/result
- Report state, timestamps, stage, errors, and result link.

3. Evidence API
- GET /v1/evidence/{evidenceId}
- Return provenance, source record, source URI, graph path or text pointer, and compact supporting content.

4. Graph exploration API
- GET /v1/graph/nodes/{nodeId}
- GET /v1/graph/nodes/{nodeId}/neighbors
- Bound depth, edge types, result count, and timeout.

5. Explain and audit API
- GET /v1/explain/{queryId}
- Return QueryPlan, stages executed, prompt versions, model versions, evidence IDs, score components, counters, and verification status.
- Do not return hidden chain-of-thought.

6. Operations endpoints
- GET /healthz
- GET /readyz
- GET /metrics when the deployment model permits it

Required HTTP behavior:
- JSON request and response contracts.
- Path-based API versioning.
- Request IDs and trace IDs.
- Idempotency-Key support for POST operations.
- Pagination or cursoring for graph neighborhoods.
- Timeouts, bounded retries, and circuit breakers.
- Typed error model.
- Authentication and authorization appropriate to the course deployment.
- No secrets or raw credentials in responses or logs.
- Thin routes; application logic belongs in services and ports.

Required tests:
- Successful synchronous query.
- Asynchronous query path.
- Invalid JSON.
- Unsupported query constraint.
- Missing evidence.
- Idempotent repeated request.
- Timeout and downstream failure.
- Unauthorized request.
- Health and readiness distinction.
- Full query-to-evidence lifecycle with fakes.

Run sbt check.
Report route table, status-code mapping, timeout policy, dependency graph, authentication method, and exact test counts.
```

Gate:

- Routes do not embed retrieval algorithms.
- Error responses include trace IDs.
- Health checks do not expose secrets.
- Request and response examples match contract tests.
- At least one end-to-end API test reaches an evidence-backed answer using bounded fixtures.

## Human authorization

```text
Authorize Phase 10 only.

Baseline: clean main at e16472e. Phase 9 locally approved, 469 tests passed. All Phase 1–6 Claude commits and 18 agent definitions are verified on GitHub.

Follow the authoritative Phase 10 work order in README.md, CLAUDE.md, docs/agents.md and the ratified agent definitions.

Create the dedicated phase branch and archive this prompt.

Dispatch service-engineer as the sole owner of modules/services/**. Route necessary dependency changes through their respective owners.

Implement all mandatory Phase 10 requirements, including three independently deployable services, REST APIs, sync/async execution, job persistence, authentication, idempotency, bounded graph access, evidence and explain endpoints, and resilience requirements.

Reuse the accepted Phase 9 workflow. Do not unnecessarily reopen completed phases.

Run focused tests, bounded end-to-end verification, sbt check and independent code review. Resolve blocking findings through the appropriate owners and archive actual evidence.

USAGE OPTIMIZATION:

- Read only relevant repository sections and files.
- Dispatch only necessary agents.
- Avoid redundant exploration, audits and test runs.
- Keep agent communication and final reports concise.
- Archive detailed evidence in repository files.
- Preserve all mandatory acceptance gates.

Phase 5 gold evaluation, Phase 8 live ingestion and live AWS verification remain pending.

No AWS operations, constitutional changes, merge, push or Phase 11 execution.

Return a concise implementation summary, test counts, reviewer verdict, unresolved blockers and acceptance status.

Stop at READY FOR HUMAN RATIFICATION or BLOCKED-ON.
```

## Orchestrator dispatch

### service-engineer

```text
Act as the sole service-engineer for Phase 10. Read exact README 1576–1659 and REST contract, CLAUDE.md boundaries, docs/agents.md, own role. Own only modules/services/** including tests/docs. Implement all user scope/gates: three independent runnable roles/entrypoints (query, jobs/worker, graph/evidence/explain, or similar), thin versioned routes, Phase 9 CollaborationWorkflow reuse, genuine durable job/session/audit/evidence persistence and caller authorization, sync/async modes, idempotency incl concurrency/restart, bounded graph and signed or safely scoped cursor, typed errors trace IDs, deadlines bounded retries breakers, health readiness, and bounded fixture HTTP e2e. Prefer JDK HttpServer and existing dependencies if appropriate. Implement production composition using injected configurable SDK clients and persisted snapshots if possible without AWS calls, distinct explicit local fixtures. Review Phase 9 ports quickly and send me exact minimal storage/build dependency handoff early so the correct owners can be dispatched sequentially. Do not write outside your module, do AWS calls, push, commit, modify constitution, or start Phase 11. Avoid redundant tests; orchestrator can run centralized Corretto 17 formatting and tests after integration. Send concise actual structured report and exact test commands when done.
```

### storage-engineer

```text
Implement the minimal Phase 10 storage seams as sole storage-engineer, only modules/storage/**. Service code now exists, inspect its imports/expectations. Required exact shapes in io.scholarchain.storage: `enum GraphDirection { Incoming, Outgoing, Both }; final case class ServiceGraphNeighbor(edgeId:String,nodeId:String,edgeType:EdgeClass,distance:Int); trait ServiceGraphRead { def node(nodeId:String):StorageResult[Option[GraphNode]]; def neighbors(nodeId:String,direction:GraphDirection,depth:Int,edgeTypes:Vector[EdgeClass],limit:Int,after:Option[String]):StorageResult[Vector[ServiceGraphNeighbor]] }; class AwsServiceGraphRead(client:NeptunedataClient,runId:String)`. Use bounded exact-run, prepared parameterized read-only Neptune templates with stable keyset edge-ID order, dedupe by edge before limiting and validate fixed access enums/typed results, SDK/server deadlines; no arbitrary Cypher. Shared persistence exact `final case class ServiceStateRow(id:String,revision:Long,json:String,dueEpochMillis:Option[Long]); trait ServiceStateStore { def get(id:String):StorageResult[Option[ServiceStateRow]]; def compareAndSet(expectedRevision:Option[Long],row:ServiceStateRow):StorageResult[Boolean]; def due(nowEpochMillis:Long,limit:Int):StorageResult[Vector[ServiceStateRow]] }; class AwsServiceStateStore(client:DynamoDbClient,table:String,dueIndex:String)`, real conditional CAS and bounded sparse GSI Query (no scan), safe retries and ready documentation for later provisioning. Add focused SDK-stub tests locally. Preserve Phase 7–9 ports/contracts, no AWS operations/config/secrets other paths/commits/subagents. Orchestrator runs centralized Corretto tests, no sbt needed until integration. Provide exact suite name and handoff promptly.
```

### build-engineer

```text
As Phase 10 build-engineer, add only the necessary assembly entrypoint setting for `services`: `assembly / mainClass := Some("io.scholarchain.services.ServiceMain")` (confirm expected package/class existing). Existing Dockerfile argv entrypoint already runs `java -jar` role args, so preserve it unless concretely necessary. Follow ownership, no external operations/tests/commits, report exact changed file and diff verification promptly; orchestrator will compile/package and verify roles.
```

## Human resume instruction

```text
Resume Phase 10 from the existing codex/phase-10 working state after the usage-limit interruption.

Inspect the current diff and archived Phase 10 records. Do not restart the phase or repeat completed work.

Finish outstanding reviewer repairs, focused verification, assembly validation, sbt check and final independent review.

Preserve ownership boundaries and archive actual evidence. Minimize token usage.

No AWS operations, merge, push or Phase 11 execution.

Return a concise completion report and stop at READY FOR HUMAN RATIFICATION or BLOCKED-ON.
```
