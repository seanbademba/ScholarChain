#!/bin/bash
# Phase 1 round 6 hook-mode tests (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
#   Part A (finding 12): verify-tests-ran.sh target/ classification, in scratch git fixtures.
#   Part B (finding 14): format-scala.sh and validate-agent-files.sh with MultiEdit and
#                        NotebookEdit hook input shapes.
# Scratch only. Usage: bash hookmode-r6.sh <project-dir> <scratch-dir>
P="$1"; S="$2"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing: not session scratch"; exit 1 ;; esac
H="$P/.claude/hooks"
D="$S/r6/hookmode"
rm -rf "$D"; mkdir -p "$D"
pass=0; fail=0
res() { if [ "$2" = "$3" ]; then pass=$((pass+1)); echo "PASS $1 (got $3) $4"; else fail=$((fail+1)); echo "FAIL $1 want=$2 got=$3 $4"; fi; }

# ---- Part A: stop gate
gate() { # id expect(block|allow) relpath
  local id="$1" exp="$2" rel="$3" R="$D/gate-$1" out got
  mkdir -p "$R"; (cd "$R" && git init -q . && git -c user.name=t -c user.email=t@x commit -q --allow-empty -m init)
  mkdir -p "$R/$(dirname "$rel")"; printf 'x\n' > "$R/$rel"
  out="$(printf '%s' '{"hook_event_name":"SubagentStop","agent_type":"domain-engineer","last_assistant_message":"STATUS: COMPLETE"}' | CLAUDE_PROJECT_DIR="$R" "$H/verify-tests-ran.sh" 2>&1)"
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

# ---- Part B: formatter and validator with MultiEdit / NotebookEdit shapes
F="$D/fmtproj"; mkdir -p "$F/modules/core"; printf 'object X\n' > "$F/modules/core/X.scala"
out="$(jq -n --arg p "$F/modules/core/X.scala" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}' | CLAUDE_PROJECT_DIR="$F" "$H/format-scala.sh" 2>&1)"; rc=$?
res B01 0 "$rc" "format-scala MultiEdit .scala, no .scalafmt.conf (notice: $(printf '%s' "$out" | cut -c1-60))"
printf '%s' "$out" | grep -q 'scalafmt.conf not found' && res B01b yes yes "MultiEdit file_path reached the formatter (notice printed)" || res B01b yes no "MultiEdit file_path did not reach the formatter"
out="$(jq -n --arg p "$F/nb.ipynb" '{tool_name:"NotebookEdit",tool_input:{notebook_path:$p,new_source:"x"}}' | CLAUDE_PROJECT_DIR="$F" "$H/format-scala.sh" 2>&1)"; rc=$?
res B02 0 "$rc" "format-scala NotebookEdit .ipynb exits 0 harmlessly (output: '${out}')"
# Validator: copy the control plane to scratch; MultiEdit / NotebookEdit on a control-plane path triggers validation.
V="$D/valproj"; mkdir -p "$V"
(cd "$P" && tar cf - CLAUDE.md docs/agents.md docs/agent-runs/README.md .mcp.json .claude/agents .claude/hooks .claude/commands .claude/settings.json) | (cd "$V" && tar xf -)
out="$(jq -n --arg p "$V/.claude/settings.json" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}' | CLAUDE_PROJECT_DIR="$V" "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B03 0 "$rc" "validator MultiEdit on valid copy"
out="$(jq -n --arg p "$V/.claude/x.ipynb" '{tool_name:"NotebookEdit",tool_input:{notebook_path:$p}}' | CLAUDE_PROJECT_DIR="$V" "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B04 0 "$rc" "validator NotebookEdit on valid copy"
printf '{ broken' > "$V/.mcp.json"
out="$(jq -n --arg p "$V/.mcp.json" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}' | CLAUDE_PROJECT_DIR="$V" "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B05 2 "$rc" "validator MultiEdit after breaking .mcp.json reports failure ($(printf '%s' "$out" | grep -o 'FAIL  .mcp.json[^:]*' | head -1))"
out="$(jq -n --arg p "$V/.claude/nb.ipynb" '{tool_name:"NotebookEdit",tool_input:{notebook_path:$p}}' | CLAUDE_PROJECT_DIR="$V" "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B06 2 "$rc" "validator NotebookEdit (notebook_path in .claude/) after breaking .mcp.json reports failure"
out="$(jq -n --arg p "$V/README.md" '{tool_name:"MultiEdit",tool_input:{file_path:$p,edits:[]}}' | CLAUDE_PROJECT_DIR="$V" "$V/.claude/hooks/validate-agent-files.sh" 2>&1)"; rc=$?
res B07 0 "$rc" "validator MultiEdit on a non-control-plane path is a no-op"
echo "SUMMARY hook-mode r6: $pass passed, $fail failed"
