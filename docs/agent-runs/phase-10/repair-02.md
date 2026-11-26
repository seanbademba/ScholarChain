# Repair 02 — independent-review findings

The initial reviewer requested four blocking repairs. The orchestrator routed the additive audit dependency to rag-engineer. The persisted Phase 9 audit now records actual workflow stages, including only retrieval, synthesis, and verification work that was attempted. The public workflow API, evidence identifiers, and audit schema version were preserved. Fourteen existing RAG and benchmark tests passed with new stage assertions.

Service-engineer added bounded JDK request/header and response timers before server startup. A loopback partial-request regression checks expiry and capacity recovery. An independent outer command deadline now includes submission, lookup, workflow, evidence writes, and terminal persistence. A separate regression exercises slow evidence persistence. Stable evidence content no longer exposes an earlier query's vector distance; explain reads actual scores from the winning query's validated bundle and actual stages from its persisted audit. The same-owner repeated-evidence regression uses two distinct fixture distances.

The service owner reported `git diff --check` passed. Final focused tests, packaged-role validation, and independent verification are recorded separately.
