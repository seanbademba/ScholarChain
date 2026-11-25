# Phase 7 work order

Verbatim source: README.md lines 1363–1421.

```text
Use the storage-engineer agent to implement ports, adapters, loaders, and contract tests for the ScholarChain storage layer.

Required adapters:

1. Ordinary S3
- Raw, curated, graph, semantic-context, reports, and logs prefixes.
- Versioned object keys and run manifests.
- Content hashes and source references.

2. Neptune
- Bulk loader manifests for Researcher, Work, Venue, Institution, Topic, and selected context nodes.
- Load AUTHORED, COAUTHORED_WITH, PUBLISHED_IN, AFFILIATED_WITH, HAS_TOPIC, RESOLVES_TO, DERIVED_FROM, and SUPPORTED_BY relationships as required by the implemented graph model.
- Store coauthor-edge properties including jointPublicationCount, firstCollaborationYear, lastCollaborationYear, selected time window, and evidence pointer.
- Store researcher collaboration metrics needed for bounded runtime lookup when appropriate.
- Use idempotent identifiers and parameterized openCypher queries.
- Give runtime services read-only graph credentials.

3. DynamoDB
- RunLedger table.
- EntityLinkCache table.
- QuerySession table.
- EvidenceBundle table.
- ArtifactRegistry table.
- Optional ResearcherMetricCache table when justified by access patterns.
- Explicit partition and sort keys.
- Conditional writes for idempotency.
- TTL only where data is genuinely disposable.

4. S3 Vectors
- Create and query vector-bucket and index abstractions.
- Store embeddings with stable vector keys and compact filterable metadata.
- Store long text or generated profiles in ordinary S3 and keep only references in vector metadata.
- Support metadata filters for researcher, year window, source, topic, institution, community, and document type when permitted by service limits.
- Batch writes, retry transient failures, and record rejected vectors.

5. Optional OpenSearch
- Only when the team implements hybrid lexical and vector retrieval or a measured hot tier.
- Define synchronization from durable S3 and S3 Vectors data.
- Do not make OpenSearch an undocumented second source of truth.

Required vector indexes:
- researcher-profile-v1
- collaboration-community-v1
- paper-abstract-v1
- collaboration-path-v1
- topic-institution-summary-v1

Required tests:
- Serialization and deserialization.
- Idempotent reload.
- Missing and malformed metadata.
- Duplicate vector keys.
- Neptune coauthor-edge endpoint and evidence validation.
- DynamoDB conditional-write behavior.
- Local fakes or test containers where possible.
- Bounded AWS integration tests behind an explicit profile.

Run sbt check and the bounded storage integration suite.
Report schemas, keys, indexes, metadata fields, batch sizes, retry policy, idempotency strategy, service limits captured from current documentation, and cleanup procedures.
```

## Human addendum

```text
Authorize Phase 7 implementation immediately.

The instructor granted an extension. The official updated deadline is November 30, 2026, at 8 PM CST.

Follow the README Phase 7 work order and acceptance gates.

Execution:

- Implement all required S3, Neptune, DynamoDB and S3 Vectors storage ports, adapters, loaders and contract tests.
- Resolve missing upstream exports required by Phase 7 through the appropriate artifact owner. Do not redesign completed phases.
- Preserve existing contracts, determinism, evidence references, idempotency and security.
- Use one implementation agent at a time, respecting existing artifact ownership.
- Run focused tests, bounded storage integration tests, then sbt check.
- Obtain one genuine independent code review.
- Fix critical findings and document deferred limitations.
- Archive actual execution evidence.
- Commit Phase 7 and its evidence on codex/phase-07 if all required local gates pass. Stop for human ratification if a required gate remains unmet.

Efficiency:

- Start coding immediately. No additional reconnaissance or long plans.
- Minimize token usage and repeated file reads.
- Automatically proceed with safe routine coding, formatting, testing and authorized local Git operations.
- Do not repeatedly request approval for routine steps.
- Keep progress updates concise.

Restrictions:

- No AWS provisioning, paid API calls, remote pushes or destructive operations.
- No additional paid Codex credits.
- Do not bypass repository safety controls.
- Do not fabricate agent runs, independent reviews or test evidence.
- Clearly distinguish local verification from live AWS verification.
- Do not start Phase 8.

Final report: deliverables, test counts, reviewer verdict, unmet gates, commit hashes and Git status. Keep it concise.
```

## Orchestrator dispatches

### storage-engineer

```text
Act as the sole Phase 7 storage-engineer implementation agent now. Read its repo definition and exact README Phase 7 work order. Implement required S3, Neptune, DynamoDB, S3 Vectors ports/adapters/loaders and module-local contract/bounded integration tests only under modules/storage/**. Use concrete AWS integrations with dependency requirements sent immediately (we can route owning build agent sequentially after your work), or dependency-free production transport only if secure and appropriate; no fake production adapter. Use SDK adapters if practical and tell me exact required dependencies early. Use fakes locally and real separately enabled bounded AWS integration paths; do not call AWS, use secrets, provision, commit, or push. Inspect contracts only as needed and message me promptly with exact required upstream exports/contract changes and interface expectations so they can be routed after. Confirm available official AWS documentation for current service limits (read-only internet permitted, no AWS calls) and report links. Follow module ownership; do not implement outside it. Run focused/bounded tests if feasible after code, or give exact invocations if blocked on build owner. Provide real final report using repo standard fields; never write agent-run evidence. Minimize time/tokens; no subagents. If code must pause for dependencies, finish independent work then report.
```

### build-engineer

```text
Act as sole Phase 7 build-engineer now. Read applicable repo instructions and wire the required Java AWS SDK v2 modules s3, dynamodb, neptunedata, s3vectors, one new pinned version 2.55.6 in project/Versions.scala (Maven Central S3 Vectors POM returned HTTP 200), scoped to storage without changing internal architecture. Modify only build-owned files. Check classpath/packaging implications minimally, and tell me when edits are ready; orchestrator will run focused and bounded integration then full `sbt check` once all implementation owners finish (no duplicate tests or compile needed, report accurately and keep work order open for final gate). Keep authorized Maven resolution in orchestrator. No cloud/commit/subagents. Provide exact final structured report, promptly.
```

### spark-engineer

```text
Act as sole Phase 7 Spark implementation owner. Add only missing graph exports in modules/spark/**, preserve completed analytics and core contracts. Hadoop already emits normalizedWorks, venues, institutions, topics (also mentions/text chunks), ER emits authorships/canonical researchers/match decisions. Use actual normalized source records and canonical authorships, no invented enrichment. Extend existing run-level GraphNode/GraphEdge JSONL exports with Work/Venue/Institution/Topic and source-backed supported relationships included by the model. Required at minimum for every coauthor representative work: Work node and both AUTHORED edges (Researcher→Work); metrics max-team works likewise need corresponding AUTHORED edges. Read storage GraphStorage.scala validation for exact handshake. Preserve coauthor IDs, properties, windows and counts; all exported rows use Spark run/provenance code version and deterministic evidence refs. Add focused module test(s) for graph exports/invariants and determinism. Handle old fixture compatibility and optional enrichment explicitly; use bounded local tests only, orchestrator will run tests centrally, and owns evidence. Avoid unrelated semantic-summary generation (Phase 8 population), cluster committer changes, or redesign. No writes beyond modules/spark/**, no subagents, cloud, commits or pushes. Report exact gaps or dependencies immediately, provide structured final report. Work promptly.
```
