# Phase 8 semantic retrieval

`SemanticCorpus.render` consumes explicitly selected, completed JSONL parts for one bounded Spark run. Use the Phase 7-expanded graph node and edge outputs for the full five-index corpus. Also supply that run's graph-community and graph-path parts plus its recorded source snapshot. All parts must resolve to the same Spark output root and selected run partition, with a dataset `_SUCCESS` marker next to each part and a completed Spark run manifest. Each community and path row must match its `window` partition. The renderer validates graph run IDs and code versions, typed path work IDs, and both authorship endpoints for every supporting paper. It never parses the legacy pipe-delimited coauthor-edge property. Regenerate graph exports from the approved Spark inputs when a legacy export lacks required evidence.

The renderer produces stable logical IDs and ordered JSON objects with a document kind, title, excerpt, and source references. Each selected related record named in the excerpt has a direct source reference. Semantic excerpts can describe a recorded route but are untrusted text. Exact counts, shortest paths, components, and bridge values are fetched from graph or metric stores. Current normalized records have no abstract text, so representative papers receive explicitly bibliographic summaries. An approved external abstract must carry the source work ID, a recorded source reference, and an allowlisted license. Chunking preserves Unicode code points and original bytes, with a 2 KiB default UTF-8 chunk limit and an 8 KiB rendered model input limit.

## Local verification

```sh
sbt 'rag/testOnly *SemanticSuite'
sbt 'rag/testOnly *SemanticBoundedIntegrationSuite'
```

The focused tests use typed local JSONL fixtures and local SDK request stubs. The integration suite uses explicitly synthetic two-coordinate vectors from a keyword rule, in-memory store fakes, and a known nearest neighbor. These validate the interfaces and retrieval checks, without making any AWS calls or measuring real embedding quality.

## Approved AWS composition

Use existing, approved regional resources and separately scoped clients. Inject a configured `BedrockRuntimeClient` into `TitanV2Embedder` with the approved Titan V2 model ID, immutable deployment revision, and output dimension. Its stored version is a stable hash of the model ID, revision, output dimension, and normalization policy. Use a separate index deployment if the required dimensions change. Pass an `AwsObjectStore`, `AwsVectorIngestion`, and an `OperationalLoader` backed by `AwsOperationalStore` into `EmbeddingBatchQueue`. Use finite client timeout and retry settings. With one Bedrock request per text, a small queue batch bounds duplicate provider work after partial provider failure. Model request and response formats follow the [Titan embedding parameters](https://docs.aws.amazon.com/bedrock/latest/userguide/model-parameters-titan-embed-text.html).

Render the selected corpus, call `stageWithReport(runId, embedder.model, documents)`, then call `run(manifestKey, embedder)`. Allow only preapproved scopes and budget controls before invoking this path. Compose `SemanticRetrieval` with `AwsVectorRead` and the ordinary-S3 read client. Search filters enforce the model version, and each hit's metadata and S3 object checksum are verified before the context is returned. Archive the actual stage and batch reports, per-index counts, rejected work, skip and retry counters, provider input tokens when observed, ingestion duration, and timed retrieval samples. Record actual approved AWS costs with their billing source. The default local tests supply neither live counts nor cost evidence. The README work order requires a bounded live ingestion of 10,000 vectors or an instructor-approved smaller meaningful corpus.
