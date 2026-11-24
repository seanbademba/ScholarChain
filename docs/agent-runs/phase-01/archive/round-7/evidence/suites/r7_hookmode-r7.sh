#!/bin/bash
# Phase 1 round 7 hook-mode tests (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
#   Parts A and B: the round 6 hook-mode cases (r6/hookmode-r6.sh), unchanged in substance.
#   Part C (round 7, finding B): verify-tests-ran.sh fails closed when git status
#     fails; non-ASCII relevant paths; format-scala.sh and validate-agent-files.sh
#     with non-ASCII paths; format-scala.sh restores the caller's locale for scalafmt.
# Hooks are invoked with LANG=en_US.UTF-8 and LC_ALL unset (session locale).
# Scratch only. Usage: bash hookmode-r7.sh <hooks-dir> <scratch-dir> <control-plane-source-dir>
H="$1"; S="$2"; CP="$3"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing: not session scratch"; exit 1 ;; esac
export LC_ALL=C
hk() { env -u LC_ALL LANG=en_US.UTF-8 "$@"; }
D="$S/r7/hookmode"
rm -rf "$D"; mkdir -p "$D"
pass=0; fail=0
res() { if [ "$2" = "$3" ]; then pass=$((pass+1)); echo "PASS $1 (got $3) $4"; else fail=$((fail+1)); echo "FAIL $1 want=$2 got=$3 $4"; fi; }
newrepo() { mkdir -p "$1"; (cd "$1" && git init -q . && git -c user.name=t -c user.email=t@x commit -q --allow-empty -m init); }

# ---- Part A: stop gate (round 6 cases)
gate() { # id expect(block|allow) relpath
  local id="$1" exp="$2" rel="$3" R="$D/gate-$1" out got
  newrepo "$R"
  mkdir -p "$R/$(dirname "$rel")"; printf 'x\n' > "$R/$rel"
  out="$(printf '%s' '{"hook_event_name":"SubagentStop","agent_type":"domain-engineer","last_assistant_message":"STATUS: COMPLETE"}' | CLAUDE_PROJECT_DIR="$R" hk "$H/verify-tests-ran.sh" 2>&1)"
  if printf '%s' "$out" | grep -q '"decision":"block"'; then got=block; else got=allow; fi
  res "$id" "$exp" "$got" "$rel"
}
gate A01 block modules/core/src/main/scala/target/X.scala
gate A02 allow modules/core/target/scala-3/classes/X.class
gate A03 allow target/x.txt
gate A04 allow project/target/x.txt
gate A05 allow project/project/x.txt
gate A06 block tests/contracts/src/test/scala/target/T.scala
gate A07 allow tests/contracts/target/x.txt
gate A08 block modules/spark/src/main/scala/scholarchain/target/Paths.scala
gate A09 block src/main/scala/target/Y.scala
gate A10 allow docs/target/x.md

# ---- Part B: formatter and validator with MultiEdit / NotebookEdit shapes (round 6 cases)
F="$D/fmtproj"; mkdir -p "$F/modules/core"; printf 'object X\n' > "$F/modules/core/X.scala"
out="$(jq -n --arg p "$F/modules/core/X.scala" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}' | CLAUDE_PROJECT_DIR="$F" hk "$H/format-scala.sh" 2>&1)"; rc=$?
res B01 0 "$rc" "format-scala MultiEdit .scala, no .scalafmt.conf"
printf '%s' "$out" | grep -q 'scalafmt.conf not found' && res B01b yes yes "MultiEdit file_path reached the formatter (notice printed)" || res B01b yes no "MultiEdit file_path did not reach the formatter"
out="$(jq -n --arg p "$F/nb.ipynb" '{tool_name:"NotebookEdit",tool_input:{notebook_path:$p,new_source:"x"}}' | CLAUDE_PROJECT_DIR="$F" hk "$H/format-scala.sh" 2>&1)"; rc=$?
res B02 0 "$rc" "format-scala NotebookEdit .ipynb exits 0 harmlessly (output: '${out}')"
V="$D/valproj"; mkdir -p "$V"
(cd "$CP" && tar cf - CLAUDE.md docs/agents.md docs/agent-runs/README.md .mcp.json .claude/agents .claude/commands .claude/settings.json) | (cd "$V" && tar xf -)
mkdir -p "$V/.claude/hooks"; for h in guard-dangerous.sh enforce-ownership.sh verify-tests-ran.sh validate-agent-files.sh format-scala.sh; do cp -p "$H/$h" "$V/.claude/hooks/$h"; done
out="$(jq -n --arg p "$V/.claude/settings.json" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}' | CLAUDE_PROJECT_DIR="$V" hk "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B03 0 "$rc" "validator MultiEdit on valid copy"
out="$(jq -n --arg p "$V/.claude/x.ipynb" '{tool_name:"NotebookEdit",tool_input:{notebook_path:$p}}' | CLAUDE_PROJECT_DIR="$V" hk "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B04 0 "$rc" "validator NotebookEdit on valid copy"
out="$(jq -n --arg p "$V/README.md" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}' | CLAUDE_PROJECT_DIR="$V" hk "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B07 0 "$rc" "validator MultiEdit on a non-control-plane path is a no-op"

# ---- Part C: round 7 (finding B)
# C01/C02: git status fails (corrupt index) while relevant source may have changed.
R="$D/gate-C01"; newrepo "$R"; mkdir -p "$R/modules/core"; printf 'x\n' > "$R/modules/core/A.scala"
printf 'not-an-index' > "$R/.git/index"
(cd "$R" && git status --porcelain >/dev/null 2>&1); echo "fixture: git status in the corrupt-index repo exits $?"
out="$(printf '%s' '{"hook_event_name":"SubagentStop","agent_type":"domain-engineer","last_assistant_message":"STATUS: COMPLETE"}' | CLAUDE_PROJECT_DIR="$R" hk "$H/verify-tests-ran.sh" 2>&1)"
if printf '%s' "$out" | grep -q '"decision":"block"'; then got=block; else got=allow; fi
res C01 block "$got" "git status fails + COMPLETE claim -> fail closed ($(printf '%s' "$out" | grep -o 'git status failed[^;]*' | head -1))"
out="$(printf '%s' '{"hook_event_name":"SubagentStop","agent_type":"domain-engineer","last_assistant_message":"STATUS: BLOCKED-ON\nBLOCKED-ON OWNER: build-engineer"}' | CLAUDE_PROJECT_DIR="$R" hk "$H/verify-tests-ran.sh" 2>&1)"
if printf '%s' "$out" | grep -q '"decision":"block"'; then got=block; else got=allow; fi
res C02 allow "$got" "git status fails + BLOCKED-ON report -> honest exit still allowed"
# C03: a non-ASCII relevant path is still relevant source (no marker -> block).
R="$D/gate-C03"; newrepo "$R"; mkdir -p "$R/modules/core"; printf 'x\n' > "$R/modules/core/$(printf '\xc3\xbcnicode').scala"
out="$(printf '%s' '{"hook_event_name":"Stop","last_assistant_message":"STATUS: COMPLETE"}' | CLAUDE_PROJECT_DIR="$R" hk "$H/verify-tests-ran.sh" 2>&1)"
if printf '%s' "$out" | grep -q '"decision":"block"'; then got=block; else got=allow; fi
res C03 block "$got" "non-ASCII *.scala under modules/ counts as relevant source"
# C04: format-scala with a non-ASCII .scala path (no .scalafmt.conf): exits 0 with the notice.
printf 'object U\n' > "$F/modules/core/$(printf '\xc3\xbc').scala"
out="$(jq -n --arg p "$F/modules/core/$(printf '\xc3\xbc').scala" '{tool_name:"Write",tool_input:{file_path:$p}}' | CLAUDE_PROJECT_DIR="$F" hk "$H/format-scala.sh" 2>&1)"; rc=$?
res C04 0 "$rc" "format-scala non-ASCII .scala path"
# C05: format-scala gives scalafmt the caller's locale (fake scalafmt in a scratch PATH records LC_ALL).
FB="$D/fakebin"; mkdir -p "$FB"; printf '#!/bin/sh\nprintf "%%s|%%s\\n" "${LC_ALL-UNSET}" "${LANG-UNSET}" > "%s/scalafmt-env.txt"\nexit 0\n' "$D" > "$FB/scalafmt"; chmod +x "$FB/scalafmt"
printf 'version = "3.8.3"\n' > "$F/.scalafmt.conf"
rm -f "$D/scalafmt-env.txt"
jq -n --arg p "$F/modules/core/X.scala" '{tool_name:"Write",tool_input:{file_path:$p}}' | CLAUDE_PROJECT_DIR="$F" env -u LC_ALL LANG=en_US.UTF-8 PATH="$FB:$PATH" "$H/format-scala.sh" >/dev/null 2>&1
res C05 "UNSET|en_US.UTF-8" "$(cat "$D/scalafmt-env.txt" 2>/dev/null)" "scalafmt sees the caller's locale (LC_ALL unset, LANG kept)"
rm -f "$D/scalafmt-env.txt"
jq -n --arg p "$F/modules/core/X.scala" '{tool_name:"Write",tool_input:{file_path:$p}}' | CLAUDE_PROJECT_DIR="$F" env LC_ALL=en_US.UTF-8 PATH="$FB:$PATH" "$H/format-scala.sh" >/dev/null 2>&1
res C06 "en_US.UTF-8|$LANG" "$(cat "$D/scalafmt-env.txt" 2>/dev/null | sed "s/|.*/|$LANG/")" "scalafmt sees the caller's LC_ALL when it was set"
rm -f "$F/.scalafmt.conf"
# C07: validator hook mode with a non-ASCII control-plane path: validates (rc 0 on the valid copy).
out="$(jq -n --arg p "$V/.claude/$(printf '\xe2\x80\x93').md" '{tool_name:"Write",tool_input:{file_path:$p}}' | CLAUDE_PROJECT_DIR="$V" hk "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res C07 0 "$rc" "validator hook mode, non-ASCII path under .claude/ (runs the checks; copy is valid)"
echo "SUMMARY hook-mode r7: $pass passed, $fail failed"
