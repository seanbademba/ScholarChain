#!/bin/bash
# Phase 1 round 3: --create-record helper tests in a scratch fixture project.
# Usage: create-record-test.sh <real-hooks-dir> <scratch-dir> <phase 1|2>
# Phase 1: setup + C01-C20. Between phases the operator plants (as separate,
# guard-checked commands): a dangling symlink, a symlinked parent dir, and makes
# one record writable again. Phase 2: C21-C24 (incl. a concurrency race).
# The record-scan rule in guard-dangerous.sh blocks scripts that run ln/chmod on
# record paths, which is why those fixture steps are not in this script.
HOOKS="$1"; S="$2"; PHASE="$3"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing: not session scratch"; exit 1 ;; esac
H="$S/proj/.claude/hooks/guard-dangerous.sh"
if [ "$PHASE" = 1 ]; then
  rm -rf "$S"; mkdir -p "$S/proj/.claude/hooks" "$S/src" "$S/elsewhere"
  cp "$HOOKS/guard-dangerous.sh" "$HOOKS/enforce-ownership.sh" "$S/proj/.claude/hooks/"
  printf 'release v1\n' > "$S/src/a.md"; printf 'second content\n' > "$S/src/b.md"; : > "$S/src/empty.md"
  head -c 1048577 /dev/zero > "$S/src/big.bin"; printf 'x\n' > "$S/src/.env"; ln -s "$S/src/a.md" "$S/src/link.md"
  printf 'inside\n' > "$S/proj/inside.md"
fi
P="$(cd "$S/proj" && pwd -P)"
DEP="reports/deployments"
pass=0; fail=0
t() { # id expect-rc description -- dest-rel [args...]
  local id="$1" exp="$2" d="$3" out rc st; shift 4
  out="$(cd "$S/elsewhere" && "$H" --create-record "$@" 2>&1)"; rc=$?
  if [ "$rc" -eq "$exp" ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s %-4s rc=%-3s (want %s) %-50s %s\n' "$st" "$id" "$rc" "$exp" "$d" "$(printf '%s' "$out" | head -n 2 | tr '\n' ' ' | cut -c1-120)"
}
chk() { local n="$1"; shift; if "$@"; then pass=$((pass+1)); echo "PASS $n"; else fail=$((fail+1)); echo "FAIL $n"; fi; }
rec() { printf '%s/%s/%s' "$P" "$DEP" "$1"; }
if [ "$PHASE" = 1 ]; then
  t C01 0  "new record created (parents made)"        -- "$DEP/2026-11-22-dev.md" --from "$S/src/a.md"
  chk "C01b content equals source" cmp -s "$S/src/a.md" "$(rec 2026-11-22-dev.md)"
  chk "C01c record is read-only 0444" [ "$(stat -f %Lp "$(rec 2026-11-22-dev.md)")" = 444 ]
  t C02 65 "same path again -> record-immutable"       -- "$DEP/2026-11-22-dev.md" --from "$S/src/b.md"
  chk "C02b existing content unchanged" cmp -s "$S/src/a.md" "$(rec 2026-11-22-dev.md)"
  t C03 0  "releases prefix, nested dirs"              -- reports/releases/v1.0.0/manifest.json --from "$S/src/a.md"
  t C04 65 "outside the two prefixes (final-report)"   -- reports/final-report.md --from "$S/src/a.md"
  t C05 65 "docs path"                                 -- docs/agents.md --from "$S/src/a.md"
  t C06 65 "dot-dot component"                         -- "$DEP/../../CLAUDE.md" --from "$S/src/a.md"
  t C07 65 "hidden component"                          -- "$DEP/.x.md" --from "$S/src/a.md"
  t C08 65 "uppercase prefix"                          -- Reports/deployments/x.md --from "$S/src/a.md"
  t C09 65 "absolute destination"                      -- "$P/$DEP/abs.md" --from "$S/src/a.md"
  t C10 65 "trailing slash"                            -- "$DEP/dir/" --from "$S/src/a.md"
  t C11 65 "space in destination"                      -- "$DEP/a b.md" --from "$S/src/a.md"
  t C12 65 "relative source"                           -- "$DEP/c12.md" --from src/a.md
  t C13 65 "symlink source"                            -- "$DEP/c13.md" --from "$S/src/link.md"
  t C14 65 "source inside the project"                 -- "$DEP/c14.md" --from "$P/inside.md"
  t C15 65 "source outside scratch roots (/etc/hosts)" -- "$DEP/c15.md" --from /etc/hosts
  t C16 65 "secret-like source path (.env fixture)"    -- "$DEP/c16.md" --from "$S/src/.env"
  t C17 65 "empty source"                              -- "$DEP/c17.md" --from "$S/src/empty.md"
  t C18 65 "source over 1 MiB"                         -- "$DEP/c18.md" --from "$S/src/big.bin"
  t C19 64 "missing --from"                            -- "$DEP/c19.md" "$S/src/a.md" x
  t C20 64 "too few arguments"                         -- "$DEP/c20.md"
  for n in c12 c13 c14 c15 c16 c17 c18 c19 c20 abs; do chk "C2x no file created for refused $n" [ ! -e "$(rec "$n.md")" ]; done
else
  t C21 65 "dangling symlink at destination"           -- "$DEP/dangling.md" --from "$S/src/a.md"
  chk "C21b no file created through the dangling symlink" [ ! -e "$S/elsewhere/target.md" ]
  t C22 65 "symlinked parent directory"                -- "$DEP/linkdir/x.md" --from "$S/src/a.md"
  chk "C22b nothing written through the symlinked parent" [ ! -e "$S/elsewhere/real/x.md" ]
  t C23 65 "existing record made writable still refused" -- "$DEP/2026-11-22-dev.md" --from "$S/src/b.md"
  chk "C23b content unchanged" cmp -s "$S/src/a.md" "$(rec 2026-11-22-dev.md)"
  race_one() { (cd "$S/elsewhere" && "$H" --create-record "$1" --from "$2" > "$S/src/out.$3" 2>&1; echo $? > "$S/src/rc.$3"); }
  bad=0
  for r in $(seq 1 20); do
    for w in $(seq 1 15); do printf 'writer %s round %s\n' "$w" "$r" > "$S/src/w$r.$w.md"; done
    for w in $(seq 1 15); do race_one "$DEP/race-$r.md" "$S/src/w$r.$w.md" "$r.$w" & done
    wait
    wins=0; win=""; refused=0
    for w in $(seq 1 15); do
      case "$(cat "$S/src/rc.$r.$w")" in 0) wins=$((wins+1)); win=$w ;; 65) refused=$((refused+1)) ;; esac
    done
    if [ "$wins" -ne 1 ] || [ "$refused" -ne 14 ] || ! cmp -s "$S/src/w$r.$win.md" "$(rec "race-$r.md")"; then bad=$((bad+1)); echo "  round $r wins=$wins refused=$refused"; fi
  done
  chk "C24 race: 20 rounds x 15 concurrent helpers, exactly 1 created, 14 refused, content = winner's source" [ "$bad" -eq 0 ]
fi
echo "SUMMARY create-record phase $PHASE: $pass passed, $fail failed"
