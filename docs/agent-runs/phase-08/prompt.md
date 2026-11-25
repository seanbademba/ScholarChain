# Phase 8 work order

Verbatim source: README.md lines 1447–1472 and 1475–1482.

```text
Use the storage-engineer and rag-engineer in separate delegated work orders to build the embedding and S3 Vectors ingestion path.

Storage-engineer work:
- Implement a bounded embedding work queue using SQS or a manifest-driven batch design.
- Implement vector write batches through the S3 Vectors API.
- Store authoritative source text and generated profile documents in ordinary S3.
- Store vector key, researcher or community ID, relevant time window, topic or institution IDs, document type, source dataset, model version, text hash, and run ID as compact metadata.
- Detect and skip unchanged text by content hash and embedding model version.
- Record failures and retry counts in RunLedger.

Rag-engineer work:
- Define deterministic rendering templates for researcher profiles, community profiles, collaboration paths, and representative-paper summaries.
- Define chunking policies for permitted abstracts or longer text when used.
- Define embedding model versioning.
- Create retrieval smoke tests with known expected researcher, topic, or community neighbors.
- Create a compact semantic-context format for the synthesis agent.

Required indexes:
- researcher-profile-v1
- collaboration-community-v1
- paper-abstract-v1
- collaboration-path-v1
- topic-institution-summary-v1

Run the local contract tests and a bounded AWS ingestion of at least 10,000 vectors or an instructor-approved smaller corpus when the selected dataset subset does not produce 10,000 meaningful units.
Report throughput, rejected records, duplicate handling, query latency samples, index counts, metadata schema, and embedding model version.
```

Gate:

- The same vector key cannot silently refer to different text.
- The embedding model version is stored.
- Source text or generated profile content can be fetched from the vector result through its ordinary S3 pointer.
- Retrieval smoke tests pass.
- Exact counts, shortest paths, components, and bridge metrics come from graph or metric stores, not vector similarity.
- Cost and object counts are reported.

## Human addendum

```text
Phase 7 accepted and ratified for its verified local scope. Live AWS verification remains pending.

Authorize Phase 8 immediately.

- Continue from evidence commit a3109f3.
- Create codex/phase-08 from the current clean branch, preserving all previous commits.
- Follow the exact README Phase 8 work order, artifact ownership and acceptance gates.
- Start implementation immediately without a long plan or repeated reconnaissance.
- Resolve required upstream dependencies through the appropriate artifact owner.
- Regenerate legacy graph exports if required; do not silently accept ambiguous work IDs.
- Preserve determinism, source provenance, stable IDs and existing storage contracts.
- Run focused tests, required integration tests and sbt check.
- Obtain one genuine independent review, resolve critical findings and document limitations.
- Archive actual evidence and commit if all required gates pass.

Use one implementation agent at a time. Minimize token usage and unnecessary progress messages. Automatically proceed with safe routine development operations.

No AWS provisioning, paid API calls, additional Codex credits, remote pushes or destructive operations. Do not fabricate embeddings, LLM responses, agent execution or test evidence. Clearly distinguish test fixtures from real service outputs.

Stop for genuinely unmet required gates or consequential decisions. Do not start Phase 9.

Final report only: deliverables, test results, reviewer verdict, limitations, commit hashes and Git status.
```

## Orchestrator dispatches

### storage-engineer

```text
Implement as sole Phase 8 storage-engineer now, only modules/storage/**. Follow exact README Phase 8 work order; reuse Phase 7 contracts and real AWS SDK adapters. Build bounded manifest-driven embedding batch ingestion, immutable S3 content/provenance, compact filter metadata and stable key immutability, skip unchanged by content hash + model version across run/provenance changes, failure/retry ledger and run metrics, and local contract/integration coverage. Coordinate with future rag owner via storage-owned generic typed embedding port (or callback) and input contract; message me exact API early including representation, model version, batching, metrics/lookup expectations; no dependencies from storage to rag. Handle retries/replays/partially written states and avoid head/claim confusion. Preserve Phase 7 public behavior and distinguish fixtures. No calls to real AWS or paid APIs, no commits/other paths/subagents. Report actual tests/commands and any blocker. Orchestrator can run centralized JDK17 sbt once owners finish. Implement promptly.
```

### rag-engineer

```text
Implement as sole Phase 8 rag-engineer now, only modules/rag/** (prompts only if needed, no Phase 9). Follow exact README Phase 8 work order. Storage `EmbeddingBatch.scala` defines SemanticDocument, BatchEmbedder(+embedMeasured), EmbeddingModelSpec, and EmbeddingBatchQueue; `VectorFilterField.ModelVersion` is available. Implement deterministic source-backed templates for researcher, community, collaboration path, representative paper, and topic/institution, stable IDs and source provenance, bounded Unicode-safe licensed-text chunking, and compact semantic context. Connect to existing persisted Spark/Hadoop outputs with bounded typed parsing where needed; Phase 7 graph Work/researcher/affiliation/topic outputs and Phase 6 typed path `workIdsPerHop` already provide source data. Avoid reading legacy delimiter-based coauthorship work strings; only request regeneration if genuinely needed. No abstracts present in current WorkRecord producers, so document metadata-only summaries when licensed text is unavailable. Provide real injected AWS SDK Bedrock Titan V2 embedding implementation (external model ID/revision/dimension config, strict finite/dimension/input/output bounds, model version includes config, retry-classified failures, actual reported input tokens if available). Official docs https://docs.aws.amazon.com/bedrock/latest/userguide/model-parameters-titan-embed-text.html . Build owner will add `software.amazon.awssdk:bedrockruntime` after you, so don't modify build. Implement filtered-by-model retrieval that fetches and verifies ordinary S3 text pointer/hash and treats source text as data; exact graph facts stay in graph/metrics stores. Add focused tests, known-neighbor retrieval and local integration using explicitly marked deterministic fixture vectors and SDK stubs. Provide minimal composition documentation for a later genuine approved AWS run, including metrics; run no AWS or paid calls, no sbt while missing SDK dep, no commits, no other paths or subagents. Report real files/commands/test state and targeted invocations. Start now.
```

### build-engineer

```text
As sole Phase 8 build-engineer now, add `software.amazon.awssdk:bedrockruntime` at existing `Versions.awsSdk` as a direct dependency of rag only. Change only build-owned files where necessary. No versions/unrelated changes, no tests (orchestrator runs once), no commits or subagents. Return exact diff/static verification quickly.
```
