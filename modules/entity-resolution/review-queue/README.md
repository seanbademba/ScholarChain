# Entity-resolution review queue (version 1)

`er-review-queue-v1.csv` lists candidate pairs for HUMAN labeling. It is written by the
entity-resolution evaluation run (`--review-queue-out`). The system never fills a label:
`human_label`, `reviewer` and `notes` are blank in every row.

## Why

The Phase 5 evaluation uses SILVER labels derived from ORCID evidence. They are not human gold
labels, and the design was tuned with them in view. Human labels on this queue give the first
honest estimate of precision, recall and false-merge risk. The README Phase 5 gate asks for at
least 200 manually reviewed pairs.

## How to label

For each row, look up the two records through the source columns (`left_source`,
`left_source_record`, `left_work_id`, and the same for the right side) in the source datasets, and
decide whether both sides are the SAME real-world entity:

- `match`: the two author mentions are the same person (or, for `work-to-work` rows, the same work);
- `non-match`: they are different people or works (homonyms, similar names, a DOI shared in error);
- `unsure`: the evidence available to you is not enough. `unsure` rows are skipped by the metrics.

Fill `human_label` with exactly one of `match`, `non-match`, `unsure`. Put your name or initials in
`reviewer`. Use `notes` for the evidence you used (a quoted CSV field if it contains a comma). Do
not change any other column. Do not look at the system columns before you decide if you want an
unbiased label (`system_decision`, `system_confidence`, `match_path`, `heldout_decision`).

## Columns

`pair_id`, `candidate_id` (the Phase 4 match candidate), `kind`, `left_id`, `right_id`,
`left_name`, `right_name`, `left_work_id`, `right_work_id`, `left_source`, `right_source`,
`left_source_record`, `right_source_record` (provenance: source dataset and record ID),
`stratum` (why the pair is in the queue), `system_decision` and `system_confidence` (the
production run, ORCID visible), `match_path` (exact-id, hard-rule, score, adjudication,
bounded-candidate-cap), `heldout_decision` (the decision with ORCID hidden from the features),
`human_label`, `reviewer`, `notes`.

## Strata

False positives and false negatives of the ORCID-hidden run, highest-confidence abstentions,
homonym-risk name blocks, name variants, cross-source pairs, same-source pairs and DOI-linked work
pairs.

## Computing gold metrics

Run the evaluation with `--gold-labels <this file after labeling>`. It reports precision, recall,
F1 and the confusion matrix on a held-out split (by a hash of `candidate_id`), with the policy
weights frozen: nothing is fitted. Do not change `er-policy-v1.conf` after looking at the gold
results and then report them as held-out.
