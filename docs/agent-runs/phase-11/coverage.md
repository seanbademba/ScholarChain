# Phase 11 adversarial coverage map

Test-engineer mapped the Phase 11 README categories to existing verification and added `Phase11DataSuite` and `Phase11ApiSuite` in `tests/**`. New test counts and actual outcomes are in `test-report.md`.

| Required area | Local coverage |
|---|---|
| Malformed/truncated DBLP XML | `DblpParseSuite`, `DblpInputSuite`, `Phase11DataSuite` |
| Unicode and confusables | Existing normalization tests plus `Phase11DataSuite` for composed/decomposed forms and mixed-script confusables |
| Duplicate/conflicting DOI | `DedupSuite`, `BlockingSuite`, ER `PolicySuite` |
| Common names and reordered authors | ER `PolicySuite`; held-out ORCID-masking/label perturbation in `Phase11DataSuite` |
| Very large blocking groups | `BlockingSuite`, ER `EntityResolutionSuite` |
| Unresolved/conflicting researcher endpoints | Spark `PipelineSuite`, `StorageContractSuite`, and RAG incomplete-path benchmark |
| Empty/disconnected and known graphs | Spark `GraphAlgosSuite` and `PipelineSuite` for degree, components, paths, communities, participation coefficient, and coreness |
| Large-team pairs and reject accounting | Hadoop `PairSuite`, cross-module `Phase11DataSuite`, and Hadoop-owner regressions |
| Missing topic/institution/abstract/profile data | `SemanticSuite`, `StorageContractSuite` and storage bounds/metadata tests |
| Duplicate vector keys and stale model versions | `StorageContractSuite`, `EmbeddingBatchSuite`, and model filtering in `SemanticSuite` |
| Stored-text injection, malformed/fabricated model results and unsupported claims | `CollaborationSuite` and `SemanticSuite` fixtures |
| Neptune timeout | `Phase11ApiSuite` through an SDK timeout stub and the Phase 9 workflow; verifies abstention and no deeper query |
| DynamoDB conditional conflict and S3 Vectors retry | `ServiceStorageSuite`, `AwsAdapterContractSuite`, `StorageContractSuite` |
| Workflow replay and idempotency | `ServiceSuite`, `EmbeddingBatchSuite`, and repaired attempt-lifecycle regressions |
| HTTP auth, malformed input, timeout and log redaction | `ServiceSuite` and `Phase11ApiSuite`, including live local loopback and log capture |
| Configuration omissions | `ConfigSuite` and explicit fixture/profile setup |

All tests above are local fixtures, SDK stubs or local components. The AWS-emulator assessment is separately recorded. Neither constitutes live AWS verification or new human gold evaluation evidence.
