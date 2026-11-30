# Relevance labeling instructions (v1)

Sheet: `relevance-labeling-sheet-v1.csv`. It holds one seed row per benchmark question. **Every label column is blank, and no judgment has been made.**

## Before labeling: pool the candidates (PENDING the retrieval run)

1. Run `exp-e-retrieval-modes` (PENDING AWS and the retrieval-mode hook, see `experiments/README.md`). Its frozen raw output gives a top-10 list per question for each of graph-only, vector-only and fused.
2. Pool the union of the three top-10 lists per question, deduplicated by `document_key`. Add one sheet row per pooled document, copying `question_id` and `question`. Leave `retrieval_mode` and `rank` **blank** in the copy you label, so the labeler is blind to the mode. Keep the mode and rank mapping in a separate file.
3. Fill in `document_key`, `document_type` (researcher-profile, paper-abstract, topic-institution, community, path) and `document_text_excerpt` from the frozen raw output only.

## Grades (`relevance_grade_0_to_3`)

| Grade | Meaning |
|---|---|
| 3 | The document alone supports the answer (for example, the profile of the asked researcher listing the coauthor, or the path document for the asked pair) |
| 2 | Directly about an asked entity and contributes needed evidence |
| 1 | Topically related (same community, venue or topic), but does not help answer |
| 0 | Not relevant |

For the abstain questions, grade any document that would wrongly support an answer as 0, and add a note.

## Metrics computed afterwards (by script, from the frozen labels)

- Binary relevance means grade 2 or higher.
- Recall@K uses the pooled relevant set as the denominator (pooling bias is a threat to validity).
- Precision@K, MRR and nDCG@10 use the graded labels.
- K is 5 and 10.

Record your initials on every row. Lock and hash the completed CSV (`shasum -a 256`) before joining it with the mode mapping.
