# Repair 01 — independent review findings

The reviewer requested two blocking fixes and one provenance-coverage fix. Storage-engineer included the queryable source dataset in immutable metadata and extended coverage for conflicting source changes. The existing replay test covers a new snapshot from the same dataset.

Rag-engineer bound canonical part paths to one Spark output root and run partition and checked the completed run manifest, source snapshot, and graph record code version. Every community and path row is checked against its part window, including unsuccessful path searches. A shared evidence budget now chooses both the rendered names and their source references while retaining both path endpoints. Two focused regressions cover stale or mismatched partitions and the name/reference budget.

Both owners reported `git diff --check` passed and handed execution back to the orchestrator. See `review-report.md` for the findings and `test-report.md` for revalidation.
