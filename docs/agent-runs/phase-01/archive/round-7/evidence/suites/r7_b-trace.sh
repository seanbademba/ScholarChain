#!/bin/bash
# Round 7 finding B diagnosis (scratch only): which awk step in the ROUND 6 guard
# aborts on non-ASCII input under the session locale, and what the strict fence
# sees as a result. Extracts the round 6 tokenizer functions (definitions only)
# and runs each on sample inputs under LANG=en_US.UTF-8 (LC_ALL unset).
# Usage: bash b-trace.sh <round6-guard>
G="$1"
FN="$(mktemp /tmp/r7-btrace.XXXXXX)"
for f in normalize_redirs segments tokenize unquoted split_unquoted glob_words split_cmd; do
  awk -v f="$f" '$0 ~ "^"f"\\(\\) \\{" {p=1} p {print} p && /^}$/ {p=0}' "$G" >> "$FN"
done
run() { # $1 label, $2 printf-%b input
  local in; in="$(printf '%b' "$2")"
  for f in segments tokenize unquoted split_unquoted glob_words split_cmd; do
    out="$(env -u LC_ALL LANG=en_US.UTF-8 bash -c ". '$FN'; $f \"\$1\"" _ "$in" 2>/tmp/r7-btrace-err.txt)"; rc=$?
    err="$(LC_ALL=C head -c 60 /tmp/r7-btrace-err.txt | LC_ALL=C tr '\n' ' ')"
    lines="$(printf '%s' "$out" | LC_ALL=C grep -c '')"
    printf '%-26s %-15s rc=%s lines=%s %s\n' "$1" "$f" "$rc" "$lines" "${err:+stderr: $err}"
  done
}
run "en dash + python"  'echo \xe2\x80\x93 && python3 -c 1'
run "invalid byte"      'echo \xff && python3 -c 1'
run "ascii control"     'echo - && python3 -c 1'
rm -f "$FN" /tmp/r7-btrace-err.txt
