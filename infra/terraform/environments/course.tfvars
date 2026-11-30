environment            = "course"
enable_neptune         = false
enable_runtime         = false
enable_emr             = false
service_desired_counts = { query = 0, jobs = 0, read = 0 }
# Snapshot loader bounds for the measured enriched-2026-11-29 corpus (11,832 vectors): a cap just
# above it, within the loader's absolute 15,000, and the human-approved 90-minute deadline for
# about 1 hour of sequential Titan V2 calls. The operator script waits this plus 15 minutes.
loader_max_vectors = 12000
loader_deadline_ms = 5400000
# External model proxy (model-proxy contract v1): Voyage embeddings and Anthropic synthesis through
# two privately invoked Lambda functions. Bedrock stays selectable: set both providers back to
# "bedrock". Runtime overlays must set runtime.embedding_revision = "voyage-4-lite-256-v1".
enable_external_model_proxy = true
embedding_provider          = "voyage-lambda"
synthesis_provider          = "anthropic-lambda"
external_embedding_model    = "voyage-4-lite"
external_embedding_revision = "voyage-4-lite-256-v1"
external_synthesis_model    = "claude-haiku-5-5"
# Reduced-quota account (human-authorized 2026-11-29): a read-only GetAccountSettings check returned
# UnreservedConcurrentExecutions = 10. Lambda keeps at least 100 units unreserved, so reserving 2 per
# function (needs >= 104) would fail at apply. -1 is the provider's "no reservation" value (no
# PutFunctionConcurrency call; the functions draw on the shared unreserved pool). It is not 0, which
# would throttle every invoke and which the variable validation rejects. With no reservation the
# spend bounds are the callers' sequential invokes and retry budgets and the vendor-side credit
# caps; the plan review records them.
model_proxy_reserved_concurrency = -1
