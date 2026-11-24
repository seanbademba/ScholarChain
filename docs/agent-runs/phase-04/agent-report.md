# Phase 4 agent report

## hadoop-engineer: STATUS COMPLETE

- **17 files** under `modules/hadoop`:
  - 7 main: Common, DblpInput, Dblp, Enrichment, Logic, Tasks, Pipeline;
  - 8 test suites;
  - 2 test resources (a synthetic ORCID list, a quiet log4j config).
- No core or build gap. LocalJobRunner works with the Provided Hadoop client.
- **Jobs:**
  1. normalize: DBLP splittable XML (StAX, embedded DTD entities, so no XXE), Crossref, OpenAlex works and authors; deterministic dedup.
  2. pairs: `Pairs.candidates`; teams over the cap become a reject plus a counter.
  3. blocking: `MatchCandidate.create` for exact-doi, exact-orcid and name-block, with a block cap.
- Output is staged, then promoted to the DatasetContract paths. Run ID from `RunManifest.create`. Driver: `io.scholarchain.hadoop.PipelineTool` (ToolRunner).
- **Bounded run (LocalJobRunner, real sample):**
  - 702 works (dblp 402, crossref 150, openalex 150) and 3,624 mentions;
  - 702 teams and 11,488 pairs (dblp 5,694). The maximum team is 33 authors, giving 528 pairs;
  - 64,039 candidates: exact-doi 450, exact-orcid 2,013, name-block 61,576;
  - 0 rejects;
  - a tiny-bound run showed the oversized team and block rejects match their counters.
- **Rerun equivalence (N1):** PASS. A different nonce gives logically equivalent output via DeterminismContract; the same nonce gives identical bytes.
- **Declared deviations:**
  - only 3 blocking types (no title, year, venue or affiliation keys);
  - an oversized team is kept but not expanded;
  - teams and pairs are emitted for all sources;
  - no ORCID WorkRecord (iDs only, by human decision);
  - `max-input-records` is not enforced;
  - the version labels are constants;
  - the manifest `createdAt` defaults to the wall clock (`--created-at` overrides it);
  - only LocalJobRunner was exercised.

## Orchestrator verification

- All changed paths are under `modules/hadoop`.
- An independent recount of n(n-1)/2 over the 402 raw DBLP teams gives **5,694**, which equals the job output.
- The check log was read: hadoop 51, total 314, markTestRun written, hadoop counts spark=0 hadoop=2.

## code-reviewer: APPROVE

See `review-report.md`.

No human or orchestrator edits to source.
