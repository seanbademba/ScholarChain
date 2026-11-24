# ---- Round 6 mutations (appended to the r4 cases by r6/mk-neg.sh). Each must make the validator fail.
G6="$PROJ/.claude/hooks/guard-dangerous.sh"; E6="$PROJ/.claude/hooks/enforce-ownership.sh"
put() { chmod +x "$N/$1"; }
fresh; sed 's/^SG_DIFF_L="--patch /SG_DIFF_L="--output= --patch /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV15 'forbidden option --output'
fresh; sed 's/ "GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1")/)/' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV16 'GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS'
fresh; sed 's/^      opts_ok "$SORT_S0" "$SORT_S1" "$SORT_L" "${R\[@\]:1}"$/      return 0/' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV17 'opts_ok "\$SORT_S0"'
fresh; sed 's/^RG_L="--ignore-case /RG_L="--pre= --ignore-case /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV18 'forbidden option --pre'
fresh; sed 's/^RG_L="--ignore-case /RG_L="--hostname-bin= --ignore-case /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV19 'forbidden option --hostname-bin'
fresh; sed 's/^  SCRATCH) exit 0 ;;$/  SCRATCH|OUTSIDE) exit 0 ;;\n  OUTSIDE) exit 0 ;;/' "$E6" | awk '{gsub(/\\n/, "\n"); print}' > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV20 'allows OUTSIDE writes'
fresh; sed 's/infra\/\*\.scala|infra\/\*\.sc|/infra\/*.scala|/' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV21 'application-source denial missing or incomplete'
fresh; awk '/^    docs\/agent-runs\/\*\) echo EVIDENCE ;;$/ {print "    */target/*) echo GENERATED ;;"} {print}' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV22 'target/ classification is not limited'
fresh; jq '.hooks.PostToolUse[0].matcher = "Write|Edit"' "$PROJ/.claude/settings.json" > "$N/.claude/settings.json"; expect_fail NV23 'not wired for MultiEdit'
fresh; grep -v '^check_command_resolution "$CMD" 0$' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV24 'check_command_resolution'
fresh; grep -v 'deny "claude-config"' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV25 'claude-config'
fresh; sed 's/  abs="$(resolve_links "$abs")"/  abs="$abs"/' "$E6" > "$N/.claude/hooks/enforce-ownership.sh"; put .claude/hooks/enforce-ownership.sh; expect_fail NV26 'resolve_links'
fresh; grep -v '^check_glob_secrets "$CMD"$' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV27 'check_glob_secrets'
fresh; grep -v '    aws) check_aws_local_targets ;;' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV28 'check_aws_local_targets'
fresh; sed 's/^SG_DIFF_L="--patch /SG_DIFF_L="--ext-diff --patch /' "$G6" > "$N/.claude/hooks/guard-dangerous.sh"; put .claude/hooks/guard-dangerous.sh; expect_fail NV29 'forbidden option --ext-diff'
