# Repair 02 — independent Phase 9 findings

The independent reviewer requested three blocking fixes. The orchestrator routed all to rag-engineer. Unparsed scope markers and likely scope prepositions now reject before any backend lookup. Named direct collaboration uses the exact validated one-hop graph query and checks the pair endpoints. Explicit semantic windows now both filter and verify the stored window metadata, and multi-window comparisons omit the semantic context. Three regressions cover these fixes.

The reviewer also noted a nonblocking coverage limit. Ambiguous candidates retain source and affiliation evidence and confidence, but the workflow abstains before graph lookup, so candidate coauthor context is unavailable. This limitation is documented in the RAG README. The repair owner's static diff check passed. The orchestrator ran the focused, bounded, and full checks on the repaired tree.

During recheck, the reviewer found that bridge rankings could still bypass the apparent-scope guard. The same RAG owner applied the guard to bridge ranking and extended the existing regression with unquoted and quoted bridge scope variants. The orchestrator stopped the superseded full run to avoid repeating unrelated work on that tree. The reviewer independently verified static closure before the final test gate finished.
