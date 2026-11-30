# Phase 5 human gold review

Open [review-worksheet.xlsx](review-worksheet.xlsx), save a working copy, and complete the three amber columns. The 210 shuffled rows contain 185 researcher pairs and 25 work pairs. All 420 sides were joined to the checked-in source records used by the bounded replay. The worksheet shows publication details, author position, affiliation, identifiers and up to six coauthors when available. Each side includes a source record key and snapshot path and line. Identifiers and affiliations are source assertions. Missing source fields remain missing.

## Labeling rules

- **Accepted — `match`.** The two mentions refer to the same researcher, or the two records describe the same work. For researchers, look for consistent identifiers, a corroborating public author or publisher record, or converging evidence from author position, affiliation, publication history and coauthors. For works, corroborate a DOI or arXiv ID with the title, authors and publication history.
- **Rejected — `non-match`.** Positive evidence identifies two different people or works. Examples include verified separate author profiles and publishing histories, or distinct papers despite a similar title. An author changing affiliation and a missing identifier are insufficient on their own.
- **Uncertain — `unsure`.** The available evidence leaves identity unresolved. Use this for name-only matches, incompatible identity assertions that cannot be verified, or ambiguous versions of a work. A blank means untouched.

Use the dropdown in `human_label`, put your initials in `reviewer` and add a short evidence note for every judgment. A note can cite the source record key already shown and the corroborating or conflicting field. If you consult another source, include a stable URL or record ID and the observation. Treat matching ORCIDs as evidence to verify rather than labels to copy. For researcher rows, shared DOI identifies a publication and only helps resolve the person when the author position or other evidence agrees. Do not edit the `pair_id` column.

These fictional examples are outside the queue and never count as labels.

| Option | Researcher example | Work example |
| --- | --- | --- |
| `match` | “J. A. Rivera” and “Julia A. Rivera” have a publisher-confirmed author profile that lists both papers, with consistent coauthors. | Crossref and an indexing service show the same DOI, title, ordered authors and year. |
| `non-match` | Two “Alex Kim” mentions resolve to verified separate profiles, with different identified authors at the matching author positions. | Two papers have similar titles but distinct verified DOIs and different author lists and publication records. |
| `unsure` | Two “A. Chen” mentions have no author IDs, and the source snapshots give insufficient context to distinguish them. | A preprint and a journal paper share a title, but the available records provide no version link and materially different author lists. |

Work in batches of roughly 20–30 rows. Revisit uncertain rows once at the end and keep any unresolved judgment as `unsure`. Review all 210 and aim for at least 200 determinate judgments. The assignment requires at least 200 manually reviewed pairs. Report reviewed and determinate counts separately and disclose any shortfall. Save your completed workbook separately. Export the **Review** sheet as **CSV UTF-8**, preserving its header row and all 210 pair IDs, then supply the export for evaluation.

## Evaluation freeze and leakage controls

The reviewer uses only the worksheet and source records before submitting the judgments. The original queue, split file, previous silver errors and model outputs should stay closed while labeling. Only the human supplies judgments. Lock and hash the human export before joining model outputs. Keep policy, thresholds, candidate blocking, adjudication, input files and split fixed. The pinned policy is `er-policy-v1` with accept **0.92**, reject **0.35**, and the offline abstaining adjudicator. Its local run has no live model or prompt output. The baseline is `08722fd24d79956aa540e573ce8beac19e7652b1` and [frozen-inputs.sha256](frozen-inputs.sha256) binds input files, queue, policy and split.

The [grouped split](frozen-split.csv) was fixed before any judgment. Researcher pairs sharing a mention, source author ID, ORCID or normalized name (ignoring a trailing DBLP numeric suffix) form connected components. Work pairs sharing a source work ID or DOI/arXiv ID form components. Each component ID is the SHA-256 of its sorted pipe-joined pair IDs. Take the first eight hex digits of SHA-256 of `scholarchain-er-gold-holdout-v1:<component-id>`, modulo ten. Buckets 0–2 are development and the rest are held out. The result is **108 held-out** rows (92 researcher, 16 work) and **102 development** rows (93 researcher, 9 work). The split check found zero shared grouping keys between partitions. Unobserved links can still cross that boundary. The tasks have separate grouping keys, and people can appear in the bibliographies of work rows. Development rows support inspection only. Any tuning after unblinding requires a new untouched test set.

The underlying queue intentionally oversamples model disagreements, abstentions, and ORCID-derived silver errors. The policy was developed with related ORCID-derived silver data in view. The grouped partition is independent of future human-label tuning, and its metrics describe this queue under the frozen policy. General-corpus precision, recall and coverage require a new representative sample. The work subset was drawn from DOI-linked candidates, so negative examples and false positives may be scarce. Report missing denominators and unavailable errors explicitly. The existing Scala evaluator also provides its own pooled candidate-hash split. That split can reuse entities across partitions and is secondary to the grouped results.

## Actual preparation verification

- A local Hadoop replay produced run `v1-48883625732378340b03c0a07bb5b54ae95cc104eb8bd90dec2232d285016a1d`. The ER replay emitted 64,039 decisions and reproduced the 210-row original queue byte for byte. Both commands exited 0.
- The replay used the committed DBLP, Crossref, OpenAlex work/author and ORCID snapshots. No source fetches, LLM calls or human judgments occurred. The worksheet contains no model prediction, confidence, sampling stratum or split column.
- Read-back verification found 210 worksheet rows with 420 evidence cells, all 630 editable cells blank, the three-value dropdown, and the frozen header. Both documented Bash blocks passed syntax checks. The scoring command rejected a blank export with zero reviewed rows and emitted no gold outputs.
- Run the [evaluation commands](evaluation.md) only after locking your human export. Gold metrics and the Phase 5 gate remain pending. Phase 12 is separate and remains blocked on authenticated planning and human sign-off.
