#!/bin/bash
# Runs the round 6 new cases (new) or the full prior+new suite (all); writes outputs under r6/.
# Usage: bash run-new.sh <project> <scratch> [new|all]
P="$1"; S="$2"; M="${3:-new}"
O="$S/r6"
cat "$O/probe-cases-r6-new.txt" "$O/probe-cases-r6-new2.txt" > "$O/probe-cases-r6-newall.txt"
if [ "$M" = "new" ]; then
  NO_SANITIZER=1 bash "$O/probe-harness-r6.sh" "$P" "$S" "$O/probe-cases-r6-newall.txt" > "$O/new-run.txt" 2>&1
  grep -A1 -E '^FAIL' "$O/new-run.txt"; tail -1 "$O/new-run.txt"
else
  cat "$O/probe-cases-prior-r6.txt" "$O/probe-cases-r6-newall.txt" > "$O/probe-cases-r6-all.txt"
  bash "$O/probe-harness-r6.sh" "$P" "$S" "$O/probe-cases-r6-all.txt" > "$O/evidence/probe-results-r6.txt" 2>&1
  grep -A1 -E '^FAIL' "$O/evidence/probe-results-r6.txt"; tail -1 "$O/evidence/probe-results-r6.txt"
fi
