# Repair 02 — independent review findings

The independent reviewer requested changes for two blocking defects. Arbitrary per-row graph properties could produce unbounded CSV expansion before the file size check. Pipe-delimited work identifiers could prevent valid source records from resolving to Neptune coauthorship evidence. The orchestrator routed the CSV bound and loader compatibility to storage-engineer, then routed the Spark export field to spark-engineer. See `review-report.md` for the original findings and `test-report.md` for revalidation.

Storage-engineer capped each CSV schema at 64 dynamic columns and capped combined UTF-8 output at 64 MiB while rendering. Tests cover sparse rows with excessive combined width and large multibyte output across classes. The loader validates the new `representativeWorkIdsJson` array, uses the legacy field only when the JSON field is absent, and tests a valid identifier containing `|` as well as malformed JSON metadata. Both storage format tasks passed on Corretto 17.

Spark-engineer exports the ordered JSON array alongside the existing relationship properties. The fixture checks a pipe-bearing work ID against the coauthor record, Work node, and both AUTHORED endpoints. The owner reported `git diff --check -- modules/spark` passed. The orchestrator handled formatting and test execution for the repaired Spark tree.
