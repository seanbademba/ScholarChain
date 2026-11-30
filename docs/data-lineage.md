# Data lineage

Status: Phase 17 draft (2026-11-29). The source, Hadoop, ER and Spark stages below were **measured locally**. The store, evidence and answer stages are traced through code and local fakes only. Live values are `PENDING (live AWS)`.

## 1. Lineage chain

```mermaid
flowchart LR
  S["Source snapshot<br/>enriched-2026-11-29<br/>(sha256 per file)"] --> H["Hadoop run<br/>run:v1:31ce068e…76b0"]
  H --> E["ER run<br/>run:v1:886c935f…b259"]
  E --> G["Spark run<br/>run:v1:b76c2925…e3c"]
  G --> ST["Stores<br/>S3 / Neptune / DynamoDB / S3 Vectors"]
  ST --> EV["Evidence bundle<br/>per query attempt"]
  EV --> A["Answer claims<br/>with evidence IDs"]
```

Every run ID is `run:v1:<sha256>` from `RunManifest.create` over the run's inputs, code version and configuration (Phase 3/4 contracts). A changed policy file or input therefore gives a new run ID ([modules/entity-resolution/README.md](../modules/entity-resolution/README.md)).

## 2. Stage by stage (local enriched run, 2026-11-29)

Source: `datasets/dataset-manifest.yaml`, `local_measurement_2026_11_29` (lines 497-512), and [preparation.md](agent-runs/phase-14/preparation.md), dataset-engineer row. The run used Corretto 17, nonce `phase14-enriched` and createdAt `2026-11-29T00:00:00Z`. Outputs are in session scratch space and are not committed.

| Stage | Identifier | Inputs | Outputs (measured) |
|---|---|---|---|
| Source | sample set `enriched-2026-11-29` | DBLP `dblp-sample.xml` 858,417 B, sha256 `bf17f352…3d53b`; Crossref `works.jsonl` 5,299,076 B (`964c43b4…bb04`); OpenAlex `works.jsonl` 5,660,232 B (`9e7117d4…f93e`); OpenAlex `authors.jsonl` 2,094,496 B (`25d582c7…e975`); ORCID `orcid-ids.txt` 6,000 B (`ea6e3ddd…a8e`) | 5,106 input records (limit 10,000); all 1,402 DOIs present in DBLP, Crossref and OpenAlex |
| Hadoop | `run:v1:31ce068e2fa31de0328133d129f3a610a5c0c8b91bdb3e1f3611f9d0e4e276b0` | the five source files | normalized works and mentions, teams, coauthor pairs, match candidates, counters, rejects, run manifest |
| Entity resolution | `run:v1:886c935f058112720546d261f3287881832d474414e55ba072d43c16f99db259` | Hadoop outputs, `er-policy-v1` | 591,954 match decisions, canonical researchers, authorships (needed an 8 GiB local heap) |
| Spark | `run:v1:b76c2925db8650ffe11bdaac53b383c392dc6fd2b637aea780047170e201be3c` | ER outputs, windows 2019-2024 | 4,206 works; 4,013 researchers and 19,709 coauthor edges in 2019-2024; 412 communities; 414 topics; 2,782 institutions; 5 evidence paths; no invariant failures |
| Graph load input | same Spark run | `graph-nodes` 18.6 MB, `graph-edges` 80,579,889 B (103,481 records) | 34,348 vertices, 103,481 edges, 4,013 metrics; 15 openCypher CSV files, 69,804,005 B (local fakes, [preparation.md](agent-runs/phase-14/preparation.md), service-engineer row) |
| Semantic corpus | same Spark run | graph, community and path partitions | 11,832 documents: 4,013 researcher, 4,206 paper, 3,196 topic-institution, 412 community, 5 path; 0 duplicate keys (rag-engineer render) |
| Vectors (local fakes) | deterministic test embedder | 11,832 documents | 11,832 vectors written with unique keys; a rerun wrote 0 and skipped 11,832 |

The provenance of the earlier, smaller Phase 4-6 run (702 works, 999 researchers, 3,444 vectors) is in [phase-04 agent-report.md](agent-runs/phase-04/agent-report.md) and [phase-06 agent-report.md](agent-runs/phase-06/agent-report.md). The Phase 5 ER evaluation uses that earlier run (section 4 of [evaluation.md](evaluation.md)).

## 3. How each element finds its source

| Element | Provenance carried | Where defined |
|---|---|---|
| S3 objects | key `<zone>/v1/<runId>/<path>`; SHA-256 plus dataset, snapshot and record metadata; conditional PUT for immutable replay | [modules/storage/README.md](../modules/storage/README.md) |
| Neptune nodes and edges | IDs from Spark; source pointers, time windows, metrics by window; each coauthor edge resolves to Work nodes and both AUTHORED links; manifest with counts, code version and file hashes | same |
| DynamoDB records | `pk`/`sk`/`payload`, immutable by key (RunLedger, ArtifactRegistry, EvidenceBundle, QuerySession, EntityLinkCache) | same |
| Vectors | key = hash(document type, document ID, model version); metadata holds source, S3 text key and hash, model version and run ID; the S3 checksum is verified on retrieval | same; [modules/rag/README.md](../modules/rag/README.md) |
| Evidence | one immutable bundle per attempt (`RuntimeAuditKeys.evidenceBundle`), public evidence IDs stable | [modules/rag/README.md](../modules/rag/README.md), "Phase 9" |
| Answer | typed `AnswerClaim` records citing evidence IDs; the audit holds operation, resolved IDs, source run, metric version, model and prompt version, and verification results | same |

## 4. Cloud lineage (PENDING)

| Item | Status |
|---|---|
| Course snapshot label `course-bounded-<16 hex>`, derived from the staged objects' SHA-256 | PENDING (live AWS). Derivation reviewed, APPROVE ([preparation.md](agent-runs/phase-14/preparation.md), targeted re-review) |
| EMR Hadoop, ER and Spark run IDs | PENDING (live AWS) |
| Neptune load ID, vector counts per index, `LOAD-RESULT` line | PENDING (live AWS) |
| One traced query: question, query ID, evidence IDs, claims, explain output | PENDING (live AWS). Also blocked by the Bedrock applied quota of 0 ([service-limits.md](service-limits.md)) |
