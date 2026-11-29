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
