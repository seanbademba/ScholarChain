# Final Phase 14 live evidence

The artifact revision is REV5. The deployment, model and cleanup records distinguish completed cloud behavior from pending gates. Run `shasum -a 256 -c SHA256SUMS` from this directory to verify the grader copies.

| Evidence | What it establishes |
|---|---|
| [Redacted deployment records](deployment/) and [EMR log inventory](emr-05-logs.json) | Attempt 05 completed the distributed pipeline using validated Hadoop and ER outputs from attempt 04. Immutable images were published, staging and secrets checks passed, and all three ECS services activated. Neptune load 01 failed. Vectors-only load 02 wrote 11,832 vectors and passed live index sampling. |
| [Semantic observations](semantic.json) and [provider usage](provider-usage.json) | Both real post-activation jobs retrieved source evidence and performed Anthropic synthesis. Both abstained with zero verified claims and did not test graph behavior. The first later returned HTTP 200 for explain and all three evidence GETs. CloudWatch invocation counts span the full jobs, while workflow audits refer to their final attempts. |
| [CloudWatch archive](cloudwatch-and-release.json) and [release metrics](release-metrics.json) | Original log exports and the tracked release archive were checksummed. The all-day ECS jobs log read timed out, so the two semantic windows were exported separately and checksummed. Raw logs with infrastructure details are retained privately. |
| [Costs](budget.json) | Budget reported gross actual with credits and refunds excluded. Vendor invoice amounts and final AWS charges remain unverified. |
| [Plans](saved-plans.json), [provenance](revision-provenance.json), [quiesce actions](quiesce-plan.json) | Exact saved-plan checksums and distinct application, tooling and IaC revisions. The Q projection lists operations and flags without private input values. |

Original records and exports are preserved byte-for-byte outside Git. The eight grader deployment copies redact account and IP values and record the SHA-256 of each original. Semantic summaries include bounded questions, HTTP statuses, pseudonymous query/record IDs, selected audits and token metrics. Raw API bodies, Terraform plans and state, access keys, bearer secrets and presenter IPs stay private. Neither the failed original Neptune load nor the failed signing diagnostics establish graph persistence. No new model requests were made to produce this archive.

## Independent quiesce review

Verdict: **APPROVE** for saved plan SHA-256 `d36d63286d8a1b2fde870e4ba3cd04bb3a73bd39c9d378415ab417d9c07794c9`. The independent reviewer verified the plan hash, the sanitized action projection, 0 adds, 3 updates, 79 deletes, and 0 replacements. The Neptune cluster and storage remain while its writer instance is removed. Vector data, DynamoDB, EFS, ECR, KMS and secrets are retained. The only deleted log groups are loader and vector audit. Their private CloudWatch exports contain 6 and 597 events, with matching archive hashes. Human apply and post-cleanup inventory are separate gates.
