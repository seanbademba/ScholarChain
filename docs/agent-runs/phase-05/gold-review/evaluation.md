# Reproduce the gold evaluation

Run from the repository root with Python 3.10+, JDK 17, and the existing sbt toolchain. The Phase 5 preparation changed only evidence files. Use the pinned application revision identified in the [review protocol](README.md), default config with no overriding profiles, and the checksummed local data. Check in particular that no `SCHOLARCHAIN_ER__*` or JVM ER option overrides thresholds, policy, blocking or candidate caps. The primary analysis uses frozen predictions and needs no network or sbt.

## Validate and score the human export

Run these commands in Bash and replace the example input path with your own UTF-8 CSV. They create a fresh scratch output directory. The validation stops if there are fewer than 200 reviewed rows, invalid or duplicate IDs, labels without initials and notes, or unknown partitions. It reports the determinate count separately. The score reports grouped held-out and development results by entity kind for production and ORCID-hidden decisions, plus production path breakdowns. The CSV records every held-out error for inspection.

```bash
set -euo pipefail
export_csv=/absolute/path/to/completed-review.csv
prep=docs/agent-runs/phase-05/gold-review
queue=modules/entity-resolution/review-queue/er-review-queue-v1.csv
work=$(mktemp -d)
shasum -a 256 -c "$prep/frozen-inputs.sha256"
cp "$export_csv" "$work/human-review.csv"
shasum -a 256 "$work/human-review.csv" > "$work/human-review.sha256"
python3 - "$queue" "$prep/frozen-split.csv" "$work/human-review.csv" "$work" <<'PY'
import csv
import sys
from collections import Counter
from pathlib import Path

queue, split, reviews, output = map(Path, sys.argv[1:])
def keyed(path, required):
    with path.open(encoding="utf-8-sig", newline="") as file:
        table = csv.DictReader(file)
        if not required <= set(table.fieldnames or []):
            raise SystemExit(f"missing columns in {path.name}")
        by_id = {}
        for row in table:
            key = row["pair_id"]
            if not key or key in by_id or None in row or any(v is None for v in row.values()):
                raise SystemExit(f"malformed or duplicate pair at data line {table.line_num}")
            by_id[key] = row
        return by_id

predictions = keyed(queue, {"pair_id", "candidate_id", "kind", "system_decision",
                            "heldout_decision", "system_confidence", "match_path"})
partitions = keyed(split, {"pair_id", "partition", "component_id"})
human = keyed(reviews, {"pair_id", "human_label", "reviewer", "notes"})
if len(predictions) != 210 or predictions.keys() != partitions.keys() or human.keys() != predictions.keys():
    raise SystemExit("expected the exact 210 frozen pair IDs in each input")
if len({r["candidate_id"] for r in predictions.values()}) != len(predictions):
    raise SystemExit("duplicate candidate ID")
if set(r["partition"] for r in partitions.values()) != {"dev", "test"}:
    raise SystemExit("expected only dev and test partitions")
groups = {}
for r in partitions.values():
    if groups.setdefault(r["component_id"], r["partition"]) != r["partition"]:
        raise SystemExit("component overlaps partitions")

decisions = {"accepted", "rejected", "unresolved", "conflict"}
groups_of_rows = []
reviewed = Counter()
evaluator_csv = []
for key, submitted in sorted(human.items()):
    label = submitted["human_label"].strip().lower()
    if label not in {"match", "non-match", "unsure", ""}:
        raise SystemExit(f"{key}: invalid label")
    initials, notes = submitted["reviewer"].strip(), submitted["notes"].strip()
    if label and not (initials and notes):
        raise SystemExit(f"{key}: judged row needs reviewer and evidence note")
    p = predictions[key]
    if p["system_decision"] not in decisions or p["heldout_decision"] not in decisions:
        raise SystemExit(f"{key}: unknown frozen prediction")
    reviewed[label] += 1
    evaluator_csv.append([p["candidate_id"], label, initials, notes])
    if label in {"match", "non-match"}:
        groups_of_rows.append((partitions[key]["partition"], p, label, notes))
judged = sum(reviewed[k] for k in ("match", "non-match", "unsure"))
print(f"Reviewed {judged}/210, determinate {len(groups_of_rows)}, uncertain {reviewed['unsure']}, blank {reviewed['']}")
if judged < 200:
    raise SystemExit("need at least 200 human-reviewed rows")
if len(groups_of_rows) < 200:
    print("Fewer than 200 determinate judgments. Disclose the gap at the human gate.")

def ratio(numerator, denominator):
    return f"{numerator / denominator:.4f}" if denominator else "undefined"

def report(items, key):
    counts = Counter((label, p[key]) for _, p, label, _ in items)
    tp, fp = counts["match", "accepted"], counts["non-match", "accepted"]
    positives = sum(counts["match", d] for d in decisions)
    fn = positives - tp
    covered = sum(counts[y, d] for y in ("match", "non-match") for d in ("accepted", "rejected"))
    print(f"  n={len(items)} precision={ratio(tp, tp+fp)} recall={ratio(tp, positives)} "
          f"F1={ratio(2*tp, 2*tp+fp+fn)} coverage={ratio(covered, len(items))}")
    print("  true label | accepted | rejected | unresolved | conflict")
    for y in ("match", "non-match"):
        print("  " + " | ".join([y, *(str(counts[y, d]) for d in
                                     ("accepted", "rejected", "unresolved", "conflict"))]))

kinds = ("mention-to-mention", "work-to-work")
modes = {"production": "system_decision", "ORCID-hidden": "heldout_decision"}
for part in ("test", "dev"):
    for kind in kinds:
        items = [r for r in groups_of_rows if r[0] == part and r[1]["kind"] == kind]
        for mode, key in modes.items():
            print(f"\n{part} / {kind} / {mode}")
            report(items, key)
        if part == "test":
            paths = sorted({p["match_path"] for p in predictions.values() if p["kind"] == kind}
                           | {"exact-id", "hard-rule", "score", "adjudication"})
            for path in paths:
                print(f"\n{part} / {kind} / production path {path}")
                report([r for r in items if r[1]["match_path"] == path], "system_decision")

with (output / "gold-labels.csv").open("x", newline="", encoding="utf-8") as f:
    writer = csv.writer(f)
    writer.writerow(["candidate_id", "human_label", "reviewer", "notes"])
    writer.writerows(evaluator_csv)
with (output / "heldout-errors.csv").open("x", newline="", encoding="utf-8") as f:
    writer = csv.writer(f)
    evidence = ["left_source", "left_source_record", "right_source", "right_source_record"]
    writer.writerow(["kind", "mode", "error", "pair_id", "candidate_id", "human_label",
                     "decision", *evidence, "human_evidence"])
    for kind in kinds:
        for mode, key in modes.items():
            errors = Counter()
            for partition, p, label, notes in groups_of_rows:
                if partition != "test" or p["kind"] != kind:
                    continue
                actual = p[key]
                error = ("false-positive" if label == "non-match" and actual == "accepted"
                         else "false-negative" if label == "match" and actual != "accepted" else "")
                if error:
                    errors[error] += 1
                    writer.writerow([kind, mode, error, p["pair_id"], p["candidate_id"],
                                     label, actual, *(p[k] for k in evidence), notes])
            print(f"{kind} / {mode}: {errors['false-positive']} false positives, "
                  f"{errors['false-negative']} false negatives")
print(f"Artifacts in {output}")
PY
```

For the write-up, capture stdout and keep `heldout-errors.csv` private until the labels are finalized. In each category inspect at least ten false positives and ten false negatives when available. Use all if there are fewer. The decision field distinguishes a wrong reject from an unresolved or conflict miss. Describe the observed cause and affected evidence, including identifier conflict, homonym, sparse context, author order or bibliographic ambiguity where applicable. Recall counts every known match that failed to be accepted. Coverage counts explicit accepts and rejects. Cases without a denominator are undefined.

## Replay and cross-check with the native Scala evaluator

Use the same Bash shell and `work` after validation. Set `JAVA_HOME` to JDK 17 before running. The replay uses the checked-in corpus and the default policy. Requesting `--evaluation-out` is required to emit the gold section. The regenerated queue must match the frozen queue exactly. The native report uses its own pooled candidate-hash split and also includes separate silver-only threshold sensitivity and a work proxy.

```bash
sbt -batch -no-colors "hadoop/Test/runMain io.scholarchain.hadoop.PipelineTool --dblp datasets/samples/dblp/dblp-sample.xml --crossref datasets/samples/crossref/works.jsonl --openalex-works datasets/samples/openalex/works.jsonl --openalex-authors datasets/samples/openalex/authors.jsonl --orcid-ids datasets/samples/orcid/orcid-ids.txt --snapshot phase5-gold-frozen --nonce phase5-input --created-at 2026-11-24T00:00:00Z --output-root $work/hadoop --reducers 2" | tee "$work/hadoop.log"
run=$(sed -nE 's/^run run:(v1):([a-f0-9]{64}) complete;.*$/\1-\2/p' "$work/hadoop.log")
test -n "$run"
sbt -batch -no-colors "entityResolution/runMain io.scholarchain.er.Main --input-root $work/hadoop --input-run $run --output-root $work/er --nonce phase5-gold-report --created-at 2026-11-24T00:00:00Z --gold-labels $work/gold-labels.csv --evaluation-out $work/native-gold.md --review-queue-out $work/replayed.csv"
cmp "$queue" "$work/replayed.csv"
sed -n '/^## Gold evaluation/,$p' "$work/native-gold.md"
```

The replay without `--gold-labels` was verified during preparation. After receiving the human labels, archive the input and output hashes, reviewer, grouped and native reports, and error analysis. Gold-specific threshold sensitivity beyond the frozen decisions and evaluation of live LLM adjudication remain outside this preparation. Any follow-up research must preserve or replace the held-out set before tuning.
