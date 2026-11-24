# Phase 4 prompt record

Human authorization (2026-11-24): "Authorize Phase 4 only. LOW-CONSUMPTION MODE: Sonnet, one implementation agent and one reviewer, concise reports, no unnecessary agents or repeated tests. Do not provision AWS, deploy, push commits, or start Phase 5. Stop at the Phase 4 human gate."

The work order went to hadoop-engineer (Sonnet), scoped to `modules/hadoop/**` only. It covers:
- the README Phase 4 work order (README lines ~1107-1199);
- the frozen core contracts (stop on any gap);
- no build edits;
- inputs from the real DBLP, Crossref and OpenAlex samples, plus the ORCID iDs and the synthetic article fixtures;
- these tests: split boundaries, rejects, pairs 528/190, the normalizers, blocking caps, counters, an end-to-end LocalJobRunner bounded run, and rerun equivalence (N1).

The reviewer was code-reviewer (Sonnet), read-only.
