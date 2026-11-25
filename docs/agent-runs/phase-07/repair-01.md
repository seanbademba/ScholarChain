# Repair 01 — SDK compile and test wiring

The initial focused run found that the pinned Neptune SDK returns a Java string map from `StartLoaderJobResponse.payload()`. The orchestrator routed this to storage-engineer, who updated the adapter and SDK stub. Storage-engineer ran `sbt 'storage/scalafmt' 'storage/Test/scalafmt' 'storage/testOnly *StorageContractSuite *AwsAdapterContractSuite'`. Formatting and production compilation passed. The command exited 1 at test compilation with an ambiguous S3 exception import and three JSON type-inference errors. Storage-engineer corrected the test sources. No tests ran in that attempt.

The agent also documented the vector replay policy. An identical immutable input is replayable, and a different payload or provenance conflicts with the existing key. Validation of the repaired tree is in `test-report.md`.

The repaired code and test sources compiled on Corretto 17. The first runtime attempt counted 13 passes and two failures. The test for RunLedger events also read ArtifactRegistry rows, which have a different schema. The S3 request stub asserted the original provenance even on the deliberate conflicting write. Routed both harness defects back to storage-engineer.

Storage-engineer corrected both test harnesses without changing storage production behavior. The retry fixture reads only RunLedger events. The S3 stub checks the invocation-specific expected provenance, including the intentional conflict. Focused revalidation passed all 15 tests and bounded local integration passed both tests.
