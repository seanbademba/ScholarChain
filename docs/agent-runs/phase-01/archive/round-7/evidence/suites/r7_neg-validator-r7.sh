#!/bin/bash
# Round 7 validator negative tests (r4 NV0-NV14 + round 6 NV15-NV29 + round 7 NV30-NV43): each mutation of a scratch copy must make
# validate-agent-files.sh --all fail with the named finding. NV0-NV9 are the
# round 3 cases unchanged; NV10-NV14 are round 4 B5-label mutations.
# Usage: neg-validator-r4.sh <project-dir> <scratch-dir>
PROJ="$1"; S="$2"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing"; exit 1 ;; esac
N="$S/r7/nv"
pass=0; fail=0
fresh() { rm -rf "$N"; mkdir -p "$N"; (cd "$PROJ" && tar cf - CLAUDE.md docs/agents.md docs/agent-runs/README.md .mcp.json .claude/agents .claude/hooks .claude/commands .claude/settings.json) | (cd "$N" && tar xf -); }
expect_fail() { # id, grep pattern
  out="$(CLAUDE_PROJECT_DIR="$N" "$N/.claude/hooks/validate-agent-files.sh" --all 2>&1)"; rc=$?
  if [ "$rc" -ne 0 ] && printf '%s\n' "$out" | grep -E '^FAIL' | grep -Eq -- "$2"; then pass=$((pass+1)); echo "PASS $1 (validator rc=$rc: $(printf '%s\n' "$out" | grep -E '^FAIL' | grep -E -- "$2" | head -1))"
  else fail=$((fail+1)); echo "FAIL $1 rc=$rc"; printf '%s\n' "$out" | grep -E '^FAIL' | head -3; fi
}
fresh; out="$(CLAUDE_PROJECT_DIR="$N" "$N/.claude/hooks/validate-agent-files.sh" --all 2>&1)"; rc=$?
if [ "$rc" -eq 0 ]; then pass=$((pass+1)); echo "PASS NV0 unmodified copy validates (rc=0)"; else fail=$((fail+1)); echo "FAIL NV0 rc=$rc"; fi
fresh; jq '.permissions.allow += ["Bash(sbt check)"]' "$PROJ/.claude/settings.json" > "$N/.claude/settings.json"; expect_fail NV1 'sbt entry'
fresh; jq '.permissions.allow += ["Bash(python3 -m json.tool *)"]' "$PROJ/.claude/settings.json" > "$N/.claude/settings.json"; expect_fail NV2 'python entry'
fresh; jq '.permissions.allow += ["Bash(terraform validate *)"]' "$PROJ/.claude/settings.json" > "$N/.claude/settings.json"; expect_fail NV3 'terraform validate'
fresh; jq '.permissions.ask -= ["Bash(sbt *)"]' "$PROJ/.claude/settings.json" > "$N/.claude/settings.json"; expect_fail NV4 'ask lacks'
fresh; awk '/^strict_segment_ok\(\)/{f=1} f && /^    git\)/{g=1} g && /^      return 1 ;;$/{print "      return 0 ;;"; g=0; f=0; next} {print}' "$PROJ/.claude/hooks/guard-dangerous.sh" > "$N/.claude/hooks/guard-dangerous.sh"; chmod +x "$N/.claude/hooks/guard-dangerous.sh"; expect_fail NV5 'allows raw git'
fresh; grep -v 'deny "record-create-via-helper"' "$PROJ/.claude/hooks/enforce-ownership.sh" > "$N/.claude/hooks/enforce-ownership.sh"; chmod +x "$N/.claude/hooks/enforce-ownership.sh"; expect_fail NV6 'record-create-via-helper'
fresh; sed 's/-c core.fsmonitor=false/-c core.fsmonitor=true/' "$PROJ/.claude/hooks/guard-dangerous.sh" > "$N/.claude/hooks/guard-dangerous.sh"; chmod +x "$N/.claude/hooks/guard-dangerous.sh"; expect_fail NV7 'core.fsmonitor=false'
fresh; sed 's/( set -C; exec 4>"$CR_ABS" || exit 65/( exec 4>"$CR_ABS" || exit 65/' "$PROJ/.claude/hooks/guard-dangerous.sh" > "$N/.claude/hooks/guard-dangerous.sh"; chmod +x "$N/.claude/hooks/guard-dangerous.sh"; expect_fail NV8 'set -C'
fresh; grep -v 'check_record_writes "$content"' "$PROJ/.claude/hooks/guard-dangerous.sh" > "$N/.claude/hooks/guard-dangerous.sh"; chmod +x "$N/.claude/hooks/guard-dangerous.sh"; expect_fail NV9 'check_record_writes'
# ---- Round 4: B5 label mutations
CUR='B5\. Reports\. SPLIT APPROVED BY HUMAN ARCHITECT — PENDING PHASE 1 RATIFICATION\.'
fresh; sed "s/$CUR/B5. Reports. SPLIT RATIFIED BY HUMAN ARCHITECT./" "$PROJ/docs/agents.md" > "$N/docs/agents.md"; expect_fail NV10 'ACCEPTED or RATIFIED without PENDING'
fresh; sed "s/$CUR/B5. Reports. ACCEPTED./" "$PROJ/docs/agents.md" > "$N/docs/agents.md"; expect_fail NV11 'ACCEPTED or RATIFIED without PENDING'
fresh; sed "s/$CUR/B5. Reports. PROPOSED SPLIT IMPLEMENTED — PENDING HUMAN APPROVAL AT RATIFICATION./" "$PROJ/docs/agents.md" > "$N/docs/agents.md"; expect_fail NV12 'does not carry the B5 label'
fresh; { cat "$PROJ/docs/agents.md"; printf '%s\n' '- **B5. Reports. RATIFIED.** (injected second label)'; } > "$N/docs/agents.md"; expect_fail NV13 'ACCEPTED or RATIFIED without PENDING'
fresh; sed "s/$CUR/B5. Reports. SPLIT APPROVED BY HUMAN ARCHITECT — RATIFIED./" "$PROJ/docs/agents.md" > "$N/docs/agents.md"; expect_fail NV14 'ACCEPTED or RATIFIED without PENDING'
# ---- Round 6 mutations (appended to the r4 cases by r6/mk-neg.sh). Each must make the validator fail.
G6="$PROJ/.claude/hooks/guard-dangerous.sh"; E6="$PROJ/.claude/hooks/enforce-ownership.sh"
put() { chmod +x "$N/$1"; }
fresh; sed 's/^SG_DIFF_L="--patch /SG_DIFF_L="--output= --patch /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV15 'forbidden option --output'
fresh; sed 's/ "GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1")/)/' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV16 'GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS'
fresh; sed 's/^      opts_ok "$SORT_S0" "$SORT_S1" "$SORT_L" "${R\[@\]:1}"$/      return 0/' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV17 'opts_ok "\$SORT_S0"'
fresh; sed 's/^RG_L="--ignore-case /RG_L="--pre= --ignore-case /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV18 'forbidden option --pre'
fresh; sed 's/^RG_L="--ignore-case /RG_L="--hostname-bin= --ignore-case /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV19 'forbidden option --hostname-bin'
fresh; sed 's/^  SCRATCH) exit 0 ;;$/  SCRATCH|OUTSIDE) exit 0 ;;\n  OUTSIDE) exit 0 ;;/' "$E6" | awk '{gsub(/\\n/, "\n"); print}' > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV20 'allows OUTSIDE writes'
fresh; sed 's/^INFRA_APPSRC_EXTS="scala sc sbt /INFRA_APPSRC_EXTS="scala sbt /' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV21 'application-source denial missing or incomplete'
fresh; awk '/^    docs\/agent-runs\/\*\) echo EVIDENCE ;;$/ {print "    */target/*) echo GENERATED ;;"} {print}' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV22 'target/ classification is not limited'
fresh; jq '.hooks.PostToolUse[0].matcher = "Write|Edit"' "$PROJ/.claude/settings.json" > "$N/.claude/settings.json"; expect_fail NV23 'not wired for MultiEdit'
fresh; grep -v '^check_command_resolution "$CMD" 0$' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV24 'check_command_resolution'
fresh; grep -v 'deny "claude-config"' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV25 'claude-config'
fresh; sed 's/  abs="$(resolve_links "$abs")"/  abs="$abs"/' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV26 'resolve_links'
fresh; grep -v '^check_glob_secrets "$CMD"$' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV27 'check_glob_secrets'
fresh; grep -v '    aws) check_aws_local_targets ;;' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV28 'check_aws_local_targets'
fresh; sed 's/^SG_DIFF_L="--patch /SG_DIFF_L="--ext-diff --patch /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV29 'forbidden option --ext-diff'
# ---- Round 7 mutations (appended by r7/mk-neg-r7.sh). Each must make the validator fail.
G7="$PROJ/.claude/hooks/guard-dangerous.sh"; E7="$PROJ/.claude/hooks/enforce-ownership.sh"; V7="$PROJ/.claude/hooks/validate-agent-files.sh"
fresh; sed 's/ --unified? / --unified= /' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV30 'lists --unified with a separate value'
fresh; awk '/^    log\)/{f=1} f && / --format: /{sub(/ --format: /, " --format= "); f=0} {print}' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV31 'format takes a separate value'
fresh; awk '/^      case "\$a" in -\*\) return 1 ;; esac$/ && !d {d=1; next} {print}' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV32 'round 7 rule \(A\)'
fresh; grep -v 'block "safe-git-output"' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV33 'safe-git-output'
fresh; grep -v '^export LC_ALL=C$' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV34 'guard-dangerous.sh does not export LC_ALL=C'
fresh; awk '/^tokenize\(\) \{$/{t=1} t && /END \{ print "@@TOK_END_R7@@" \}/{sub(/  END \{ print "@@TOK_END_R7@@" \}/, ""); t=0} {print}' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV35 'without the end marker'
fresh; sed 's/^tok_run MAIN_SEGS segments "\$CMD"$/MAIN_SEGS="$(segments "$CMD")"/' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV36 'bare command substitution'
fresh; sed 's/application source (\$(infra_appsrc_list)) is never infrastructure/application source (*.scala, *.java, *.sbt) is never infrastructure/' "$E7" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV37 'finding C'
fresh; { cat "$PROJ/docs/agents.md"; printf '%s\n' '- Use a pipe (`2>&1 | tail`) instead.'; } > "$N/docs/agents.md"; expect_fail NV38 'round 7, D'
fresh; { cat "$PROJ/.claude/agents/code-reviewer.md"; printf '%s\n' '- It accepts only the exact options allowlisted for each subcommand: abbreviated, unknown, output-writing, pager and external-program options are refused.'; } > "$N/.claude/agents/code-reviewer.md"; expect_fail NV39 'round 7, E'
fresh; grep -v 'case "\$abs" in \*\[!\[:ascii:\]\]\*) echo NONASCII; return ;; esac' "$E7" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV40 'NONASCII'
fresh; grep -v '^export LC_ALL=C$' "$E7" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV41 'enforce-ownership.sh does not export LC_ALL=C'
fresh; sed 's/^    tok_run sb_toks tokenize "\$seg"$/    sb_toks="$(tokenize "$seg")"/' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV42 'bare command substitution'
fresh; grep -v 'block "readonly-bash-fence" "unquoted brace expansion' "$G7" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV43 'unquoted brace expansion'
echo "SUMMARY negative validator r7: $pass passed, $fail failed"
