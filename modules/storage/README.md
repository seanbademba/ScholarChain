# Phase 7 storage

Storage consumes the existing core graph and run contracts. AWS adapters take injected Java SDK clients for externally configured regions, endpoints, bucket and table names, and IAM roles. Runtime Neptune connects with a separate query-only client using the openCypher read data-access permission. The load client requires only loader actions, while the cluster's loader role requires read access to the staged S3 prefix. Terraform owns resource configuration and IAM bindings. [Neptune data-access policy examples](https://docs.aws.amazon.com/neptune/latest/userguide/iam-data-access-examples.html)

| Store | Schema and access |
|---|---|
| S3 | `<zone>/v1/<runId>/<path>` for raw, curated, graph, semantic-context, reports, and logs. Each object has SHA-256 and encoded dataset/snapshot/record metadata. Run manifests use the core JSON codec. A conditional PUT and metadata comparison implement immutable replay. |
| Neptune | Validated Spark GraphNode, GraphEdge and optional ResearcherMetrics JSONL become UTF-8 openCypher CSV per node and relationship class. The manifest records the counts, code version, immutable prefix, and file hashes. Each edge with supporting works must resolve to real Work nodes and both of their AUTHORED links. The graph carries source pointers, time windows, and researcher metrics by window. IDs come from Spark and Neptune AUTO mode resumes an identical source. |
| DynamoDB | Each table uses string `pk`, string `sk` and JSON string `payload`. Conditional insert and a strongly consistent comparison allow identical replay. Optional numeric `expiresAt` applies only to EntityLinkCache. |
| S3 Vectors | Cosine float32 indexes `researcher-profile-v1`, `collaboration-community-v1`, `paper-abstract-v1`, `collaboration-path-v1`, and `topic-institution-summary-v1`. Stable keys hash document type, document ID, and model version. Immutable ArtifactRegistry claims prevent different data from overwriting a key. |

The DynamoDB key pairs are RunLedger `(runId, manifest or event#eventId)`, EntityLinkCache `(candidateId, policyVersion)`, QuerySession `(sessionId, recordId)`, EvidenceBundle `(bundleId, bundle)`, and ArtifactRegistry `(namespace, artifactId)`. All writes are immutable by key. Cached decisions under an existing key can be replaced after DynamoDB TTL removes a disposable entry. The local payload cap is 380 KiB, with partition and sort key caps of 2,048 and 1,024 bytes. [DynamoDB constraints](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/Constraints.html)

Vector metadata contains document ID/type, source, S3 text key/hash, model version, run ID, and optional researcher, year range, topic, institution, and community filters. Source text remains in ordinary S3 and its SHA-256 is verified before ingestion. The application caps filterable metadata at 2 KiB, dimensions at 1–4,096, writes at 100 vectors per request, queries at 100 results, and loads at 10,000 vectors per invocation. Failed and retried batches are recorded in RunLedger. The default retry policy makes three attempts at 100 ms and 200 ms intervals for transient failures. SDK client timeouts and SDK-level retries are configured separately by the caller. [S3 Vectors quotas](https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-limitations.html)

Vector reloads replay the original immutable inputs, including the run ID and text reference. Submitting the same key with changed provenance or payload returns a conflict and preserves the original vector. Phase 8 owns unchanged-text detection across runs.

The graph loader caps each supplied JSONL dataset at 32 MiB and 100,000 records. Rendering allows up to 64 distinct dynamic properties per node or relationship class and stops at a 64 MiB combined UTF-8 CSV budget. Coauthor evidence uses the ordered JSON `representativeWorkIdsJson` array. The loader still accepts older exports with unambiguous pipe-separated IDs. The Neptune source prefix contains only CSV; its JSON manifest sits separately. A repeated load of the same staged prefix uses AUTO mode. Single-cardinality properties are updated for a new snapshot, so deploy only one current snapshot per graph for unambiguous metric reads. Configure load invocations to run serially for the same graph. [Neptune CSV format](https://docs.aws.amazon.com/neptune/latest/userguide/bulk-load-tutorial-format-opencypher.html), [Neptune load request](https://docs.aws.amazon.com/neptune/latest/userguide/load-api-reference-load.html), [S3 conditional writes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html)

## Validation and cleanup

- Focused tests: `sbt 'storage/testOnly *StorageContractSuite *AwsAdapterContractSuite'`
- Bounded local integration: `sbt 'storage/testOnly *StorageBoundedIntegrationSuite'`
- Full repository validation: `sbt check`
- Separately enabled AWS smoke: configure a pre-existing approved fixture environment and read-only identity, then run `SCHOLARCHAIN_STORAGE_AWS_PROFILE=approved-read-only-fixture sbt 'storage/testOnly *StorageAwsSmokeSuite'`. Fixture settings use the `SCHOLARCHAIN_STORAGE_AWS_` prefix and suffixes `REGION`, `NEPTUNE_ENDPOINT`, `OBJECT_KEY`, `OBJECT_BUCKET`, `RUN_ID`, `TABLE_PREFIX`, `RESEARCHER_ID`, `QUERY_VECTOR`, and `VECTOR_BUCKET`. `QUERY_VECTOR` is a small comma-separated float vector using the fixture index dimension. This smoke uses one bounded logical read per service.

Local fakes and SDK request stubs require no cleanup. The read-only AWS smoke creates no resources. Use a dedicated approved disposable environment for future load tests and record the staged prefix, Neptune load IDs, DynamoDB run keys, and vector keys. After verifying the inventory and archiving evidence, the human runs the project cleanup procedure against those scoped resources and verifies the post-cleanup inventory. Shared or production data needs a separate approved procedure.

## Phase 8 manifest-driven ingestion

`EmbeddingBatchQueue.stageWithReport` writes immutable ordinary S3 text and a content-addressed manifest. S3 object metadata retains the source dataset, snapshot, and record reference. `run` checks the exact model version and dimension, processes at most 10,000 work items in index-specific batches of up to 100, and exposes counts by index, skips, rejections, staged and newly inserted objects, provider batch attempts, attempted input count, optional reported tokens, vector write attempts, and elapsed time. Counters measure logical operations. Provider SDK retries and service reporting can affect billable usage.

An immutable vector ID incorporates the document identity, text hash, and model version. The ArtifactRegistry reservation pins the original source pointer and indexed filters. An unchanged document can skip provider and vector calls across runs after completion. If a run fails after obtaining vectors, the next run uses the immutable provider response checkpoint. Conflicting filters for the same identity fail explicitly. Ordinary S3 removes neither previous source objects nor checkpoints on replay. Keep completed objects, checkpoints, and registry records together to preserve the storage invariant. Use the `modelVersion` filter on retrieval so index results use the query model. Index configuration must match the deployed vector dimension.

Local validation uses the separately labeled `EmbeddingBatchSuite` fixture provider and in-process stores. Production usage requires configured S3, S3 Vectors, DynamoDB, and embedding provider identities. Actual live input tokens, AWS cost, throughput, object counts, and the required bounded live run must come from an authorized service run.

## Phase 9 graph reads and verified snapshots

`AwsRuntimeGraphRead` reads a configured graph run through an injected Neptune read-only client. It binds IDs, run and exact window values as parameters. It bounds direct reads to 100 results, publication lookups to 40 distinct IDs, and shortest-path searches to five hops. The shortest-path reader searches exact-length templates in ascending order, stopping at the first verified route. Edge-ID ordering makes ties stable. Client requests are capped at 750 ms with a Neptune query hint of 450 ms. Failed and malformed queries propagate errors. An empty result is limited to the configured search depth. The adapter requires Phase 7's typed representative-work JSON and rejects ambiguous legacy pipe-only data. Keep the configured live IAM role read-only. [Neptune query compliance](https://docs.aws.amazon.com/neptune/latest/userguide/feature-opencypher-compliance.html) · [Neptune timeout hint](https://docs.aws.amazon.com/neptune/latest/userguide/opencypher-query-hints-timeout-hint.html)

`RuntimeSnapshotLoader` reads completed local Spark and ER JSONL exports and checks that the Spark manifest references the exact ER manifest digest. Supply the requested default window and up to seven comparison windows. Each window requires matching metric, coauthor-edge and community partitions. The loader checks community sizes and cross-community degrees against recorded memberships and edges. Up to eight neighboring communities are ranked by cross-community edge count with a stable ID tie-breaker. Snapshot scope is global because these exports carry no topic, venue or institution restriction.

`storage/testOnly *RuntimeStorageSuite` uses only request/response stubs and temporary local fixture files. Live Neptune execution remains unverified.

## Phase 10 service storage

`AwsServiceStateStore` uses a separate DynamoDB table with a string partition key named `id`.
The item stores numeric `revision`, a bounded JSON string `payload`, and optional
`workShard` and `dueEpochMillis`. Configure the named sparse GSI with string partition
key `workShard`, numeric sort key `dueEpochMillis`, and `ALL` projection. The bounded
worker queue queries the `due-v1` shard and does not scan. GSI visibility is eventual and
only identifies candidates. A strong base-table read and revision-conditioned replacement
fence every claim, update, and completion. Conditional races return false. An ambiguous
timeout grants no lease, so normal deadline recovery remains necessary. The index is
sized for a bounded course queue. Configure encryption and restrict clients to the
required `GetItem`, `PutItem`, and `Query` permissions on the table/index.

`AwsServiceGraphRead` accepts a read-only Neptune client and the selected graph run.
Node reads return typed metadata and provenance. Window metrics stay in the analytics
workflow. Bounded neighborhoods return one shortest witness per terminal edge, break ties
with the endpoint ID, and page in edge-ID order. Coauthorship is logically undirected.
Other edge classes honor incoming and outgoing orientation throughout the path. Nodes
and edges must all belong to the selected run. The depth limit is 3, the page limit is
200, and requests are bounded by Neptune server and SDK timeouts. See the
[Neptune openCypher support and restrictions](https://docs.aws.amazon.com/neptune/latest/userguide/feature-opencypher-compliance.html)
and [Neptune list-comprehension rewrites](https://docs.aws.amazon.com/neptune/latest/userguide/migration-opencypher-rewrites.html).
`storage/testOnly *ServiceStorageSuite` exercises only request and response stubs.
