#!/usr/bin/env bash
# Phase 1 round 3 probe harness (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
# Same engine as the round 1/2 harness, plus a cases-file argument and the
# FIXREC fixture (r3/fixproj-records). Feeds synthetic PreToolUse JSON (with or
# without agent_type) into the hook scripts. Payloads are data; nothing is executed.
# Usage: bash probe-harness-r3.sh <project-dir> <scratch-dir> <cases-file>
PROJ="$1"
SCR="$2"
CASES="$3"
GUARD="$PROJ/.claude/hooks/guard-dangerous.sh"
OWN="$PROJ/.claude/hooks/enforce-ownership.sh"
pass=0; fail=0

fixdir() {
  case "$1" in
    -) printf '%s' "$PROJ" ;;
    FIXWRAP) printf '%s' "$SCR/fixproj-wraps-apply" ;;
    FIXCLEAN) printf '%s' "$SCR/fixproj-clean" ;;
    FIXREP) printf '%s' "$SCR/fixproj-reports" ;;
    FIXREC) printf '%s' "$SCR/r3/fixproj-records" ;;
    *) printf '%s' "$1" ;;
  esac
}

while IFS= read -r line; do
  case "$line" in ""|"#"*) continue ;; esac
  f=(); rest="$line"
  while :; do
    case "$rest" in
      *@@*) f+=("${rest%%@@*}"); rest="${rest#*@@}" ;;
      *) f+=("$rest"); break ;;
    esac
  done
  id="${f[0]}"; expect="${f[1]}"; rule="${f[2]}"; agent="${f[3]}"; tool="${f[4]}"
  a1="$(printf '%b' "${f[5]}")"; a2="$(printf '%b' "${f[6]}")"; a3="$(printf '%b' "${f[7]}")"
  cwd="$(fixdir "${f[8]}")"; pdir="$(fixdir "${f[9]}")"
  case "$tool" in
    Bash) hook="$GUARD"; j="$(jq -n --arg c "$a1" '{tool_name:"Bash",tool_input:{command:$c}}')" ;;
    Read) hook="$GUARD"; j="$(jq -n --arg p "$a1" '{tool_name:"Read",tool_input:{file_path:$p}}')" ;;
    Grep) hook="$GUARD"; j="$(jq -n --arg p "$a1" '{tool_name:"Grep",tool_input:{pattern:"url",path:$p}}')" ;;
    Write) hook="$OWN"; j="$(jq -n --arg p "$a1" --arg c "$a2" '{tool_name:"Write",tool_input:{file_path:$p,content:$c}}')" ;;
    Edit) hook="$OWN"; j="$(jq -n --arg p "$a1" --arg o "$a2" --arg n "$a3" '{tool_name:"Edit",tool_input:{file_path:$p,old_string:$o,new_string:$n}}')" ;;
    MultiEdit) hook="$OWN"; j="$(jq -n --arg p "$a1" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}')" ;;
    *) echo "BAD CASE $id"; fail=$((fail+1)); continue ;;
  esac
  j="$(printf '%s' "$j" | jq --arg w "$cwd" '. + {cwd:$w, hook_event_name:"PreToolUse"}')"
  if [ "$agent" != "-" ]; then j="$(printf '%s' "$j" | jq --arg a "$agent" '. + {agent_type:$a}')"; fi
  err="$(printf '%s' "$j" | CLAUDE_PROJECT_DIR="$pdir" "$hook" 2>&1 >/dev/null)"; rc=$?
  got="other($rc)"; [ "$rc" -eq 0 ] && got=allow; [ "$rc" -eq 2 ] && got=deny
  gotrule="$(printf '%s\n' "$err" | sed -n 's/^BLOCKED by [^ ]* \[\([^]]*\)\].*/\1/p' | head -n 1)"
  ok=1
  [ "$got" = "$expect" ] || ok=0
  if [ "$ok" -eq 1 ] && [ "$expect" = "deny" ] && [ "$rule" != "-" ] && [ "$gotrule" != "$rule" ]; then ok=0; fi
  who="${agent}"; [ "$who" = "-" ] && who="main"
  if [ "$ok" -eq 1 ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s %-4s %-6s got=%-6s rule=%-28s who=%-22s %s %s\n' "$st" "$id" "$expect" "$got" "${gotrule:--}" "$who" "$tool" "$(printf '%s' "$a1" | tr '\n' ' ' | cut -c1-70)"
done < "$CASES"

echo "---- sanitizer (--sanitized-remotes) in scratch fixture repo"
out="$(cd "$SCR/remote-fixture" && "$GUARD" --sanitized-remotes)"; src=$?
printf '%s\n' "$out"
norm() { tr -s ' \t' '  ' | sort; }
if [ "$src" -eq 0 ] && [ "$(printf '%s\n' "$out" | norm)" = "$(norm < "$SCR/sanitizer_expected.txt")" ]; then
  echo "PASS SAN1 output equals expected sanitized listing"; pass=$((pass+1))
else
  echo "FAIL SAN1 output differs from expected (rc=$src)"; fail=$((fail+1))
fi
leaks="$(printf '%s\n' "$out" | grep -Eci 'fake|ghp_|x-access-token|user:|p@ss|token|%40|local/')"
if [ "$leaks" -eq 0 ]; then echo "PASS SAN2 no credential, token, userinfo or local-path fragment in output"; pass=$((pass+1))
else echo "FAIL SAN2 $leaks leaking line(s)"; fail=$((fail+1)); fi
nout="$(cd "$SCR/not-a-repo" && GIT_CEILING_DIRECTORIES="$SCR" "$GUARD" --sanitized-remotes 2>&1)"; nrc=$?
if [ "$nrc" -ne 0 ] && ! printf '%s' "$nout" | grep -qi fake; then echo "PASS SAN3 outside a repository: rc=$nrc, no URL output ($nout)"; pass=$((pass+1))
else echo "FAIL SAN3 outside a repository: rc=$nrc output=$nout"; fail=$((fail+1)); fi
xout="$("$GUARD" --sanitized-remotes extra 2>&1)"; xrc=$?
if [ "$xrc" -eq 64 ]; then echo "PASS SAN4 extra arguments rejected (rc=64)"; pass=$((pass+1)); else echo "FAIL SAN4 rc=$xrc"; fail=$((fail+1)); fi

echo "SUMMARY: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
