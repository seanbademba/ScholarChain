# Entity-resolution test fixture

`hadoop-fixture/` is a SMALL SUBSET of REAL Phase 4 Hadoop output. It was produced by running the
committed pipeline once on the bounded sample (`datasets/samples/**`, snapshot 2026-11-24, nonce
`phase5-input`, createdAt 2026-11-24T00:00:00Z) and keeping only these records:

- match candidates of the blocks: exact-orcid `0000-0001-5469-312X`; exact-doi
  `10.1109/ijcnn52387.2021.9533675` (3 works, 3 candidates); name blocks `liu|j`, `wang|l`, `liu|z`
  (homonym risk: same name block, different ORCIDs), `arabzadeh|n` (same ORCID across sources); and
  the first 40 candidates (by candidateId) of the oversized name block `rijke|m`
  (`candidateBlockSize` 236, the largest block of the sample);
- the exact-orcid candidates of every mention below that carries an ORCID (85), so the fixture is
  closed under ORCID anchors;
- the author mentions those candidates reference, plus the mentions of the DOI works;
- the publication teams of all works of those mentions (94);
- the 3 normalized works of the DOI block;
- the Hadoop run manifest and the run-level `_SUCCESS`; every dataset directory has its `_SUCCESS`.

Records are unmodified (they keep the Hadoop run ID in their provenance). It is NOT the full output.

Everything hand-made for a test (for example the pairs built in `TestSupport`) is SYNTHETIC and is
built in code, never stored here.
