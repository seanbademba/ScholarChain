#!/bin/bash
# Phase 1 round 6 verification runner (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
# Scratch only. Writes every suite's raw output to <scratch>/r6/evidence/.
# Usage: bash verify-r6.sh <project-dir> <scratch-dir>
# The create-record suite has a phase 2 that needs fixtures planted by separate
# commands (the guard's record scan blocks ln/chmod on record paths inside
# scripts); see REPRODUCE.txt.
P="$1"; S="$2"; E="$S/r6/evidence"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing"; exit 1 ;; esac
mkdir -p "$E"; cd "$P" || exit 1
{
  echo "== jq empty"; for j in .claude/settings.json .mcp.json; do jq empty "$j" && echo "jq empty OK $j" || echo "jq empty FAIL $j"; done
  echo "== bash -n / test -x"; for h in .claude/hooks/*.sh; do bash -n "$h" && echo "bash -n OK $h" || echo "bash -n FAIL $h"; test -x "$h" && echo "test -x OK $h" || echo "test -x FAIL $h"; done
  echo "== referenced hooks executable"; for r in $(jq -r '.hooks[][].hooks[].command' .claude/settings.json | grep -Eo '\.claude/hooks/[A-Za-z0-9_.-]+' | sort -u); do test -x "$r" && echo "test -x OK (referenced) $r" || echo "test -x FAIL (referenced) $r"; done
  echo "== modes vs baseline-r6"; for h in .claude/hooks/*.sh; do echo "$(stat -f '%Lp' "$S/baseline-r6/$h") -> $(stat -f '%Lp' "$h") $h"; done
  echo "== shellcheck"; if command -v shellcheck >/dev/null 2>&1; then shellcheck -S warning .claude/hooks/*.sh && echo clean; else echo "shellcheck not installed"; fi
  echo "== frontmatter"; for f in .claude/agents/*.md; do n="$(awk 'NR>1&&/^---$/{exit} /^name:/{print}' "$f")"; d="$(awk 'NR>1&&/^---$/{exit} /^description:/{print "description: present"}' "$f")"; t="$(awk 'NR>1&&/^---$/{exit} /^tools:/{print}' "$f")"; echo "$f | $n | $d | $t"; done
} > "$E/static-checks-r6.txt" 2>&1
.claude/hooks/validate-agent-files.sh --all > "$E/validator-r6.txt" 2>&1
bash "$S/r6/run-new.sh" "$P" "$S" all > /dev/null 2>&1
bash "$S/r6/mk-canary.sh" "$S" > /dev/null && bash "$S/r6/canary-git-r6.sh" "$P/.claude/hooks/guard-dangerous.sh" "$S/r6/canary" > "$E/safegit-canary-r6.txt" 2>&1
bash "$S/r3/noclobber-test.sh" "$S/r6/nc" > "$E/noclobber-r6.txt" 2>&1
bash "$S/r6/hookmode-r6.sh" "$P" "$S" > "$E/hookmode-r6.txt" 2>&1
bash "$S/r6/mk-neg.sh" "$S" > /dev/null && bash "$S/r6/neg-validator-r6.sh" "$P" "$S" > "$E/neg-validator-r6.txt" 2>&1
bash "$S/r6/realbin.sh" "$S" > "$E/realbin-r6.txt" 2>&1
bash "$S/r3/create-record-test.sh" "$P/.claude/hooks" "$S/r6/cr" 1 > "$E/create-record-r6-phase1.txt" 2>&1
for f in static-checks-r6 validator-r6 probe-results-r6 safegit-canary-r6 noclobber-r6 hookmode-r6 neg-validator-r6 create-record-r6-phase1; do
  printf '%-28s %s\n' "$f" "$(grep -E 'SUMMARY' "$E/$f.txt" | tail -1)"
done
grep -E 'FAIL' "$E/static-checks-r6.txt" || echo "static checks: no FAIL"
