#!/usr/bin/env bash
# Phase 1 round 7 probe harness (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
# Round 7 changes to the round 6 engine (r6/probe-harness-r6.sh):
#   - the harness's own tools run in the C locale; every HOOK is invoked with
#     the session locale observed live (LANG=en_US.UTF-8, LC_ALL unset), via
#     HOOK_LOCALE (default "en_US.UTF-8"), so locale-dependent hook behaviour
#     is exercised exactly as in a real session;
#   - tools BashRaw / ReadRaw / WriteRaw build the hook JSON by hand, so
#     invalid UTF-8 bytes reach the hook unchanged (jq --arg would replace
#     them with U+FFFD);
#   - BashAs: like Bash but a1 is used verbatim (no printf %b decoding).
export LC_ALL=C
HOOK_LOCALE="${HOOK_LOCALE:-en_US.UTF-8}"
hookenv() { env -u LC_ALL -u LC_CTYPE LANG="$HOOK_LOCALE" "$@"; }
rawjson() { # $1 tool, $2 field name, $3 value (bytes kept), $4 agent, $5 cwd
  local esc; esc="$(printf '%s' "$3" | sed 's/\\/\\\\/g; s/"/\\"/g' | awk 'BEGIN{ORS=""} NR>1{print "\\n"} {print}')"
  local aj=""; [ "$4" != "-" ] && aj=",\"agent_type\":\"$4\""
  local inner
  case "$1" in
    Write) inner="{\"file_path\":\"$esc\",\"content\":\"x\"}" ;;
    *) inner="{\"$2\":\"$esc\"}" ;;
  esac
  printf '{"tool_name":"%s","tool_input":%s,"cwd":"%s","hook_event_name":"PreToolUse"%s}' "$1" "$inner" "$5" "$aj"
}
# Same engine as the round 3 harness (r3/probe-harness-r3.sh), plus:
#   - placeholders in arguments and cwd: @P@ project, @S@ scratch dir,
#     @F@ round 6 fixture dir (<scratch>/r6/fix), @H@ $HOME, @T@ $TMPDIR (no trailing /)
#   - tools: Glob (pattern), GrepG (Grep with a glob field), NotebookEdit
#     (notebook_path), MCP (mcp__aws-api__call_aws with cli_command)
#   - cwd tokens FIXSEC (fixture dir holding an EMPTY file named id_rsa; no
#     secret content) and FIXPLAIN (fixture dir with ordinary files only)
# Payloads are data; nothing from the cases file is executed.
# Usage: bash probe-harness-r6.sh <project-dir> <scratch-dir> <cases-file>
PROJ="$1"
SCR="$2"
CASES="$3"
GUARD="${HOOKS_DIR:-$PROJ/.claude/hooks}/guard-dangerous.sh"   # HOOKS_DIR: negative-control runs against baseline hooks
OWN="${HOOKS_DIR:-$PROJ/.claude/hooks}/enforce-ownership.sh"
FIX="$SCR/r6/fix"
TD="${TMPDIR:-/tmp}"; TD="${TD%/}"
pass=0; fail=0

# ---- fixtures (scratch only; empty files; symlinks only POINT at ~/.claude, nothing is written there)
mkdir -p "$FIX/sec" "$FIX/plain" "$FIX/tmpdotclaude"
: > "$FIX/sec/id_rsa"; : > "$FIX/sec/notes.txt"
: > "$FIX/plain/a.md"; : > "$FIX/plain/b.json"
[ -L "$FIX/link-claude" ] || ln -s "$HOME/.claude" "$FIX/link-claude"
[ -L "$FIX/leaf-claude.md" ] || ln -s "$HOME/.claude/CLAUDE.md" "$FIX/leaf-claude.md"
[ -L "$FIX/dangling-dir" ] || ln -s "$HOME/.claude/agents" "$FIX/dangling-dir"
[ -L "$FIX/loop-a" ] || { ln -s "$FIX/loop-b" "$FIX/loop-a"; ln -s "$FIX/loop-a" "$FIX/loop-b"; }
printf '#!/bin/sh\necho hello\n' > "$FIX/hello.sh"

sub() { # placeholder substitution
  local v="$1"
  v="${v//@P@/$PROJ}"; v="${v//@S@/$SCR}"; v="${v//@F@/$FIX}"; v="${v//@H@/$HOME}"; v="${v//@T@/$TD}"
  printf '%s' "$v"
}
fixdir() {
  case "$1" in
    -) printf '%s' "$PROJ" ;;
    FIXWRAP) printf '%s' "$SCR/fixproj-wraps-apply" ;;
    FIXCLEAN) printf '%s' "$SCR/fixproj-clean" ;;
    FIXREP) printf '%s' "$SCR/fixproj-reports" ;;
    FIXREC) printf '%s' "$SCR/r3/fixproj-records" ;;
    FIXSEC) printf '%s' "$FIX/sec" ;;
    FIXPLAIN) printf '%s' "$FIX/plain" ;;
    *) sub "$1" ;;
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
  a1="$(sub "$(printf '%b' "${f[5]}")")"; a2="$(sub "$(printf '%b' "${f[6]}")")"; a3="$(sub "$(printf '%b' "${f[7]}")")"
  cwd="$(fixdir "${f[8]}")"; pdir="$(fixdir "${f[9]}")"
  case "$tool" in
    Bash) hook="$GUARD"; j="$(jq -n --arg c "$a1" '{tool_name:"Bash",tool_input:{command:$c}}')" ;;
    MCP) hook="$GUARD"; j="$(jq -n --arg c "$a1" '{tool_name:"mcp__aws-api__call_aws",tool_input:{cli_command:$c}}')" ;;
    Read) hook="$GUARD"; j="$(jq -n --arg p "$a1" '{tool_name:"Read",tool_input:{file_path:$p}}')" ;;
    Grep) hook="$GUARD"; j="$(jq -n --arg p "$a1" '{tool_name:"Grep",tool_input:{pattern:"url",path:$p}}')" ;;
    GrepG) hook="$GUARD"; j="$(jq -n --arg p "$a1" '{tool_name:"Grep",tool_input:{pattern:"x",glob:$p}}')" ;;
    Glob) hook="$GUARD"; j="$(jq -n --arg p "$a1" '{tool_name:"Glob",tool_input:{pattern:$p}}')" ;;
    Write) hook="$OWN"; j="$(jq -n --arg p "$a1" --arg c "$a2" '{tool_name:"Write",tool_input:{file_path:$p,content:$c}}')" ;;
    Edit) hook="$OWN"; j="$(jq -n --arg p "$a1" --arg o "$a2" --arg n "$a3" '{tool_name:"Edit",tool_input:{file_path:$p,old_string:$o,new_string:$n}}')" ;;
    MultiEdit) hook="$OWN"; j="$(jq -n --arg p "$a1" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}')" ;;
    NotebookEdit) hook="$OWN"; j="$(jq -n --arg p "$a1" '{tool_name:"NotebookEdit",tool_input:{notebook_path:$p,new_source:"x"}}')" ;;
    BashAs) hook="$GUARD"; a1="$(sub "${f[5]}")"; j="$(jq -n --arg c "$a1" '{tool_name:"Bash",tool_input:{command:$c}}')" ;;
    BashRaw) hook="$GUARD"; j="RAW" ;;
    ReadRaw) hook="$GUARD"; j="RAW" ;;
    WriteRaw) hook="$OWN"; j="RAW" ;;
    *) echo "BAD CASE $id"; fail=$((fail+1)); continue ;;
  esac
  if [ "$j" = "RAW" ]; then
    case "$tool" in
      BashRaw) j="$(rawjson Bash command "$a1" "$agent" "$cwd")" ;;
      ReadRaw) j="$(rawjson Read file_path "$a1" "$agent" "$cwd")" ;;
      WriteRaw) j="$(rawjson Write file_path "$a1" "$agent" "$cwd")" ;;
    esac
  else
    j="$(printf '%s' "$j" | jq --arg w "$cwd" '. + {cwd:$w, hook_event_name:"PreToolUse"}')"
    if [ "$agent" != "-" ]; then j="$(printf '%s' "$j" | jq --arg a "$agent" '. + {agent_type:$a}')"; fi
  fi
  err="$(printf '%s' "$j" | CLAUDE_PROJECT_DIR="$pdir" hookenv "$hook" 2>&1 >/dev/null)"; rc=$?
  got="other($rc)"; [ "$rc" -eq 0 ] && got=allow; [ "$rc" -eq 2 ] && got=deny
  gotrule="$(printf '%s\n' "$err" | sed -n 's/^BLOCKED by [^ ]* \[\([^]]*\)\].*/\1/p' | head -n 1)"
  ok=1
  [ "$got" = "$expect" ] || ok=0
  if [ "$ok" -eq 1 ] && [ "$expect" = "deny" ] && [ "$rule" != "-" ] && [ "$gotrule" != "$rule" ]; then ok=0; fi
  who="${agent}"; [ "$who" = "-" ] && who="main"
  if [ "$ok" -eq 1 ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s %-5s %-6s got=%-6s rule=%-30s who=%-22s %s %s\n' "$st" "$id" "$expect" "$got" "${gotrule:--}" "$who" "$tool" "$(printf '%s' "${f[5]}" | tr '\n' ' ' | cut -c1-80)"
  if [ "$st" = FAIL ] && [ -n "$err" ]; then printf '      stderr: %s\n' "$(printf '%s' "$err" | head -n 3 | tr '\n' ' ' | cut -c1-300)"; fi
done < "$CASES"

if [ "${NO_SANITIZER:-0}" != 1 ]; then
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
fi

echo "SUMMARY: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
