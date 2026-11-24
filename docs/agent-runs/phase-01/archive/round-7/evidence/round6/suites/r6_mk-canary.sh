#!/bin/bash
# Derives r6/canary-git-r6.sh from r3/canary-git.sh by inserting r6/canary-r6-block.sh
# before the "keys exercised" summary. Usage: bash mk-canary.sh <scratch>
S="$1"
awk -v blk="$S/r6/canary-r6-block.sh" '
  index($0, "echo \"== keys exercised by raw git") == 1 { while ((getline l < blk) > 0) print l }
  NR == 2 { print "# Phase 1 round 6: derived from r3/canary-git.sh with the round 6 block (r6/canary-r6-block.sh) inserted."; }
  { print }' "$S/r3/canary-git.sh" > "$S/r6/canary-git-r6.sh"
bash -n "$S/r6/canary-git-r6.sh" && echo "built $S/r6/canary-git-r6.sh"
