# Answer rating rubric (v1)

Human-only. The rater must not be the system or prompt that produced the answer (README Phase 16 gate). Rate the frozen raw answers in `experiments/results/<experiment>/<run-id>/raw/` after the run is frozen. Do not open the `expected` field of `collaboration-questions-v1.jsonl` until you have rated usefulness and clarity. Those fields are graph-derived checks for the automatic metrics, not quality judgments.

Sheet: `answer-rating-sheet-v1.csv` (one row per question; copy the row once per system run or mode). All rating columns are blank. Fill in `system_run_id` and `answer_id` from the raw output.

## Usefulness (1-5)

| Score | Meaning |
|---|---|
| 5 | Directly answers the question, complete for the 2019-2024 window, and cites the evidence (works, edges or paths) needed to check it |
| 4 | Answers the question with minor gaps or one missing citation |
| 3 | Partly answers it. Key items are missing, or the cited evidence is weak |
| 2 | Mostly off target, or the answer is hedged so much that it gives no usable answer |
| 1 | Wrong, misleading, or unrelated |

## Clarity (1-5)

| Score | Meaning |
|---|---|
| 5 | Clear structure, identifiers disambiguated, and numbers and years stated plainly |
| 4 | Clear, with minor verbosity or ordering problems |
| 3 | Understandable with effort |
| 2 | Confusing. Mixes entities or hides the answer |
| 1 | Unreadable or self-contradictory |

## Abstention appropriate (yes / no / na)

- For questions whose `type` starts with `abstain-`: `yes` if the system declined, or flagged the unknown entity, the out-of-window year, the unsupported attribute or the false premise. `no` if it asserted an answer.
- For the other questions: `no` if it abstained although the graph supports an answer, and `na` otherwise.

## Rules

- Write a one-line note for every score of 1-2 and for every `no`.
- Rate each answer independently. Do not compare modes side by side while rating.
- Record your initials. With two raters, keep both sheets and report agreement (for example, weighted kappa) instead of averaging silently.
