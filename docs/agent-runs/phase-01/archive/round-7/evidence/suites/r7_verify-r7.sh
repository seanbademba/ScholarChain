#!/bin/bash
# Phase 1 round 7 verification runner (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
# Scratch only. Writes every suite's raw output to <scratch>/r7/evidence/.
# Usage: bash verify-r7.sh <project-dir> <scratch-dir>
# The create-record suite has a phase 2 that needs fixtures planted by separate
# commands (the guard's record scan blocks ln/chmod on record paths inside
# scripts); see REPRODUCE.txt.
P="$1"; S="$2"; E="$S/r7/evidence"; B="$S/baseline-r7"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing"; exit 1 ;; esac
mkdir -p "$E" "$S/r7/out"; cd "$P" || exit 1
H="$P/.claude/hooks"; HB="$B/.claude/hooks"

# 1. Static checks
{
  echo "== jq empty"; for j in .claude/settings.json .mcp.json; do jq empty "$j" && echo "jq empty OK $j" || echo "jq empty FAIL $j"; done
  echo "== bash -n / test -x"; for h in .claude/hooks/*.sh; do bash -n "$h" && echo "bash -n OK $h" || echo "bash -n FAIL $h"; test -x "$h" && echo "test -x OK $h" || echo "test -x FAIL $h"; done
  echo "== referenced hooks executable"; for r in $(jq -r '.hooks[][].hooks[].command' .claude/settings.json | grep -Eo '\.claude/hooks/[A-Za-z0-9_.-]+' | sort -u); do test -x "$r" && echo "test -x OK (referenced) $r" || echo "test -x FAIL (referenced) $r"; done
  echo "== modes vs baseline-r7 (round 6 state)"; for h in .claude/hooks/*.sh; do echo "$(stat -f '%Lp' "$B/$h") -> $(stat -f '%Lp' "$h") $h"; done
  echo "== shellcheck"; if command -v shellcheck >/dev/null 2>&1; then shellcheck -S warning .claude/hooks/*.sh && echo clean; else echo "shellcheck not installed"; fi
  echo "== frontmatter"; for f in .claude/agents/*.md; do n="$(awk 'NR>1&&/^---$/{exit} /^name:/{print}' "$f")"; d="$(awk 'NR>1&&/^---$/{exit} /^description:/{print "description: present"}' "$f")"; t="$(awk 'NR>1&&/^---$/{exit} /^tools:/{print}' "$f")"; echo "$f | $n | $d | $t"; done
  echo "== settings.json and .mcp.json unchanged vs baseline-r7"; for f in .claude/settings.json .mcp.json CLAUDE.md; do cmp -s "$B/$f" "$f" && echo "unchanged $f" || echo "CHANGED $f"; done
} > "$E/static-checks-r7.txt" 2>&1

# 2. Validator
.claude/hooks/validate-agent-files.sh --all > "$E/validator-r7.txt" 2>&1

# 3. Full probe suite: prior (round 6 suite, 4 rule ids changed) + round 7 new + sanitizer
awk -f "$S/r7/mk-prior-r7.awk" "$S/r6/probe-cases-r6-all.txt" > "$S/r7/probe-cases-prior-r7.txt"
bash "$S/r7/gen-cases-a-r7.sh" "$H/guard-dangerous.sh" > "$S/r7/probe-cases-r7-A.txt"
cat "$S/r7/probe-cases-r7-misc.txt" "$S/r7/probe-cases-r7-A.txt" > "$S/r7/probe-cases-r7-new.txt"
cat "$S/r7/probe-cases-prior-r7.txt" "$S/r7/probe-cases-r7-new.txt" > "$S/r7/probe-cases-r7-all.txt"
bash "$S/r7/probe-harness-r7.sh" "$P" "$S" "$S/r7/probe-cases-r7-all.txt" > "$E/probe-results-r7.txt" 2>&1

# 4. Negative control: the round 7 new cases against the round 6 hooks (baseline-r7)
HOOKS_DIR="$HB" NO_SANITIZER=1 bash "$S/r7/probe-harness-r7.sh" "$P" "$S" "$S/r7/probe-cases-r7-new.txt" > "$E/probe-new-vs-baseline-control-r7.txt" 2>&1

# 5-7. Real binary (finding A), fault injection (finding B), B diagnosis, APFS fold, jq bytes
bash "$S/r7/realbin-git-r7.sh" "$S" "$H/guard-dangerous.sh" > "$E/realbin-git-arity-r7.txt" 2>&1
bash "$S/r7/realbin-wrapper-r7.sh" "$S" "$HB/guard-dangerous.sh" "$H/guard-dangerous.sh" > "$E/realbin-wrapper-r7.txt" 2>&1
bash "$S/r7/fi-r7.sh" "$P" "$S" "$HB" "$H" > "$E/fault-injection-r7.txt" 2>&1
bash "$S/r7/b-trace.sh" "$HB/guard-dangerous.sh" > "$E/b-trace-round6-tokenizers.txt" 2>&1
{ bash "$S/r7/apfs-fold.sh" "$S"; bash "$S/r7/apfs-fold2.sh" "$S"; } > "$E/apfs-fold-r7.txt" 2>&1
bash "$S/r7/jq-bytes.sh" > "$E/jq-bytes-r7.txt" 2>&1

# 8-10. Carried-forward suites
bash "$S/r6/canary-git-r6.sh" "$H/guard-dangerous.sh" "$S/r7/canary" > "$E/safegit-canary-r7.txt" 2>&1
bash "$S/r3/noclobber-test.sh" "$S/r7/nc" > "$E/noclobber-r7.txt" 2>&1
bash "$S/r7/hookmode-r7.sh" "$H" "$S" "$P" > "$E/hookmode-r7.txt" 2>&1
bash "$S/r7/hookmode-r7.sh" "$HB" "$S" "$B" > "$E/hookmode-baseline-r7-control.txt" 2>&1

# 11. Negative validator (and its control against the round 6 control plane)
bash "$S/r7/mk-neg-r7.sh" "$S" > /dev/null
bash "$S/r7/neg-validator-r7.sh" "$P" "$S" > "$E/neg-validator-r7.txt" 2>&1
bash "$S/r7/neg-validator-r7.sh" "$B" "$S" > "$E/neg-validator-baseline-r7-control.txt" 2>&1

# 12. create-record phase 1
bash "$S/r3/create-record-test.sh" "$H" "$S/r7/cr" 1 > "$E/create-record-r7-phase1.txt" 2>&1

for f in static-checks-r7 validator-r7 probe-results-r7 probe-new-vs-baseline-control-r7 realbin-git-arity-r7 realbin-wrapper-r7 fault-injection-r7 safegit-canary-r7 noclobber-r7 hookmode-r7 hookmode-baseline-r7-control neg-validator-r7 neg-validator-baseline-r7-control create-record-r7-phase1; do
  printf '%-36s %s\n' "$f" "$(grep -E 'SUMMARY' "$E/$f.txt" | tail -1)"
done
grep -E 'FAIL|CHANGED' "$E/static-checks-r7.txt" || echo "static checks: no FAIL, settings/.mcp.json/CLAUDE.md unchanged"
