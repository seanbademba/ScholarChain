#!/bin/bash
# Builds the round 6 patch (vs baseline-r6) and the final cumulative Phase 1 patch
# (every control-plane file vs HEAD; new files as diffs against /dev/null; includes
# the seed factory-engineer.md diff). Same format as r5/mkpatches-r5.sh. Scratch only.
# Usage: bash mkpatches-r6.sh
set -u
P="/Users/bademba/Desktop/CS 441/Project/ScholarChain"
S=/private/tmp/claude-501/-Users-bademba-Desktop-CS-441-Project-ScholarChain/fca04850-cfc9-457b-8e41-1c436036c7d0/scratchpad
B="$S/baseline-r6"
R6="$S/r6/phase01-round6.patch"
CUM="$S/phase01-final-cumulative-r6.patch"
cd "$P" || exit 1
: > "$R6"
for f in $(cd "$B" && find . -type f | sed 's#^\./##' | LC_ALL=C sort); do
  if ! cmp -s "$B/$f" "$f"; then
    git diff --no-index -- "$B/$f" "$f" \
      | sed -e "s#^diff --git a$B/$f b/$f#diff --git a/$f b/$f#" -e "s#^--- a$B/$f#--- a/$f#" >> "$R6"
  fi
done
for f in $(find .claude -type f ! -name settings.local.json ! -name .last-test-run | LC_ALL=C sort); do [ -e "$B/$f" ] || echo "NEW FILE NOT IN BASELINE: $f"; done
: > "$CUM"
for f in $( { echo CLAUDE.md; echo docs/agents.md; echo docs/agent-runs/README.md; echo .mcp.json; find .claude -type f ! -name settings.local.json ! -name .last-test-run; } | sed 's#^\./##' | LC_ALL=C sort -u); do
  if git ls-files --error-unmatch -- "$f" >/dev/null 2>&1; then
    git diff HEAD -- "$f" >> "$CUM"
  else
    git diff --no-index -- /dev/null "$f" >> "$CUM"
  fi
done
echo "round6 files: $(grep -c '^diff --git' "$R6")"
echo "cumulative files: $(grep -c '^diff --git' "$CUM")"
for x in "$R6" "$CUM"; do echo "$(shasum -a 256 "$x" | cut -d' ' -f1) $(wc -l < "$x" | tr -d ' ') $x"; done
