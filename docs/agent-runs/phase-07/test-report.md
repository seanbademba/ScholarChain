# Phase 7 validation

The orchestrator ran local sbt commands with `sbt -batch -no-colors -java-home /Library/Java/JavaVirtualMachines/amazon-corretto-17.jdk/Contents/Home` from the repository root. The AWS fixture suite is opt-in.

## First focused attempt

`storage/testOnly *StorageContractSuite *AwsAdapterContractSuite` exited 1 before running any tests. The resolved AWS SDK exposed `StartLoaderJobResponse.payload()` as `java.util.Map[String, String]`, and `AwsStorage.scala:188` attempted `payload().asMap()`. The compiler reported one error. The local scratch log is `/private/tmp/scholarchain-phase07-storage-focused.log`.

## Focused Spark export tests

`'sparkAnalytics/scalafmt' 'sparkAnalytics/Test/scalafmt' 'sparkAnalytics/testOnly *PipelineSuite'` exited 0. **11 passed, 0 failed, 0 errors.** This includes the source-backed graph export, coauthor and maximum-team work checks, legacy input compatibility, and logical determinism across nonces. Scratch log: `/private/tmp/scholarchain-phase07-spark-focused.log`.

## First storage runtime attempt

`storage/Test/scalafmt` and storage compilation succeeded on Corretto 17. `storage/testOnly *StorageContractSuite *AwsAdapterContractSuite` exited 1 with **13 passed, 2 failed, 0 errors**. The two failing cases were the registry/event test fixture and S3 replay stub. sbt stopped before bounded integration and `check`.

## Repaired storage validation

The orchestrator explicitly unset `SCHOLARCHAIN_STORAGE_AWS_PROFILE`, then ran `'storage/Test/scalafmt' 'storage/testOnly *StorageContractSuite *AwsAdapterContractSuite' 'storage/testOnly *StorageBoundedIntegrationSuite' check` in order. Scratch log: `/private/tmp/scholarchain-phase07-local-gates-r2.log`.

- Focused storage contracts and SDK request stubs: **15 passed, 0 failed, 0 errors**.
- Bounded storage integration: **2 passed, 0 failed, 0 errors**, with in-process store fakes. The suite exercised graph staging and replay, vector batching and retry, and separate object-text persistence.
- Initial full check on the pre-review tree: exit 0, **434 passed**, with **2 opt-in tests skipped** (the Phase 6 full data run and the live AWS smoke). The ledger and module-graph checks passed. `markTestRun` emitted `434 tests passed` after the 59 Hadoop tests completed.

## Final repaired tree

With the AWS profile explicitly disabled, the orchestrator invoked `'sparkAnalytics/scalafmt' 'sparkAnalytics/Test/scalafmt' 'storage/testOnly *StorageContractSuite *AwsAdapterContractSuite' 'sparkAnalytics/testOnly *PipelineSuite' 'storage/testOnly *StorageBoundedIntegrationSuite' check`. The scratch log is `/private/tmp/scholarchain-phase07-final-gates.log`.

- Focused storage contracts and SDK request stubs: **18 passed, 0 failed, 0 errors**.
- Focused Spark export tests: **11 passed, 0 failed, 0 errors**.
- Bounded local storage integration: **2 passed, 0 failed, 0 errors**.
- Full `sbt check` exited 0. **437 passed, 0 failed, 0 errors, 2 opt-in tests skipped.** The ledger and module-graph checks passed. `markTestRun` reported `437 tests passed` and wrote `.claude/.last-test-run`.
- `git diff --check` and the repository stop-hook freshness check exited 0 on the tested tree.

The AWS read-only fixture was disabled for every verification run. No live AWS validation or provisioning occurred.
