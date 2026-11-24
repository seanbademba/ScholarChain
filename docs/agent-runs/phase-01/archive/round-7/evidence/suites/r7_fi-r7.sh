#!/bin/bash
# Round 7 finding B fault injection (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
# In the C locale no natural input made awk/sed/tr fail, so the fail-closed path
# is exercised by MUTANT COPIES of the guard (scratch only): r7/fi-inject.txt is
# inserted at the top of tokenize() and split_unquoted() and, controlled by
# FI_MODE, makes them
#   fail      exit 3 with no output (awk aborted)
#   nomarker  print the input but no end marker (output cut short)
#   empty     print no line at all (round 7 copy: only the end marker)
# The same mutation is applied to the round 6 guard (negative control) and the
# round 7 guard. Commands come from r7/fi-cases.txt (data; nothing is executed).
# Usage: bash fi-r7.sh <repo> <scratch> <round6-hooks> <round7-hooks>
P="$1"; S="$2"; H6="$3"; H7="$4"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing"; exit 1 ;; esac
export LC_ALL=C
D="$S/r7/fi"; rm -rf "$D"; mkdir -p "$D/r6" "$D/r7"
for v in r6 r7; do
  H="$H6"; [ "$v" = r7 ] && H="$H7"
  cp -p "$H/enforce-ownership.sh" "$D/$v/enforce-ownership.sh"
  sed -e "/^tokenize() {\$/r $S/r7/fi-inject.txt" -e "/^split_unquoted() {\$/r $S/r7/fi-inject.txt" "$H/guard-dangerous.sh" > "$D/$v/guard-dangerous.sh"
  chmod +x "$D/$v/guard-dangerous.sh"
  bash -n "$D/$v/guard-dangerous.sh" || { echo "mutant $v does not parse"; exit 1; }
  echo "mutant $v: $(grep -c 'FI_MODE' "$D/$v/guard-dangerous.sh") injection point(s)"
done
pass=0; fail=0; r6open=0
while IFS= read -r line; do
  case "$line" in ""|"#"*) continue ;; esac
  id="${line%%@@*}"; rest="${line#*@@}"; agent="${rest%%@@*}"; cmd="${rest#*@@}"
  for mode in fail nomarker empty; do
    j="$(jq -n --arg c "$cmd" --arg w "$P" '{tool_name:"Bash",tool_input:{command:$c},cwd:$w,hook_event_name:"PreToolUse"}')"
    [ "$agent" != "-" ] && j="$(printf '%s' "$j" | jq --arg a "$agent" '. + {agent_type:$a}')"
    e6="$(printf '%s' "$j" | env -u LC_ALL LANG=en_US.UTF-8 FI_MODE="$mode" CLAUDE_PROJECT_DIR="$P" "$D/r6/guard-dangerous.sh" 2>&1 >/dev/null)"; r6=$?
    e7="$(printf '%s' "$j" | env -u LC_ALL LANG=en_US.UTF-8 FI_MODE="$mode" FI_R7=1 CLAUDE_PROJECT_DIR="$P" "$D/r7/guard-dangerous.sh" 2>&1 >/dev/null)"; r7=$?
    rule7="$(printf '%s\n' "$e7" | sed -n 's/^BLOCKED by [^ ]* \[\([^]]*\)\].*/\1/p' | head -n 1)"
    rule6="$(printf '%s\n' "$e6" | sed -n 's/^BLOCKED by [^ ]* \[\([^]]*\)\].*/\1/p' | head -n 1)"
    [ "$r6" -eq 0 ] && r6open=$((r6open+1))
    if [ "$r7" -eq 2 ] && [ "$rule7" = "tokenizer-failure" ]; then st=PASS; pass=$((pass+1)); else st=FAIL; fail=$((fail+1)); fi
    who="$agent"; [ "$agent" = "-" ] && who=main
    printf '%s %-5s mode=%-8s who=%-16s r6=rc%s(%s) r7=rc%s(%s) %s\n' "$st" "$id" "$mode" "$who" "$r6" "${rule6:--}" "$r7" "${rule7:--}" "$cmd"
  done
done < "$S/r7/fi-cases.txt"
echo "SUMMARY fault-injection r7: $pass passed, $fail failed (round 7 must deny with tokenizer-failure); round 6 mutant allowed $r6open of $((pass+fail)) (fail-open control)"
