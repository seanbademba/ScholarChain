#!/bin/bash
# Phase 1 round 3: bash 3.2 noclobber (set -C) semantics, scratch fixtures only.
D="$1"; mkdir -p "$D"; cd "$D" || exit 1
pass=0; fail=0
ok(){ echo "PASS $*"; pass=$((pass+1)); }; no(){ echo "FAIL $*"; fail=$((fail+1)); }
echo "bash: $BASH_VERSION"
rm -f new exist dangling linkreg target race.*
# 1 new file created
( set -C; printf 'A' > new ) 2>/dev/null && [ "$(cat new)" = A ] && ok "1 new file created" || no "1"
# 2 existing regular file not overwritten
printf 'ORIG' > exist
( set -C; printf 'B' > exist ) 2>/dev/null && no "2 overwrite allowed" || { [ "$(cat exist)" = ORIG ] && ok "2 existing file refused, content intact" || no "2 content changed"; }
# 3 dangling symlink: must not create the link target
ln -s "$D/target" dangling
( set -C; printf 'C' > dangling ) 2>/dev/null && no "3 write through dangling symlink" || { [ ! -e target ] && ok "3 dangling symlink refused, no target created" || no "3 target created"; }
# 4 symlink to existing regular file
printf 'REG' > target; ln -s "$D/target" linkreg
( set -C; printf 'D' > linkreg ) 2>/dev/null && no "4 write through symlink" || { [ "$(cat target)" = REG ] && ok "4 symlink to regular refused" || no "4"; }
# 5 '>|' overrides noclobber (documents why scripts must never use it)
( set -C; printf 'E' >| exist ) 2>/dev/null; [ "$(cat exist)" = E ] && ok "5 '>|' overrides noclobber (must be banned in record scripts)" || no "5"
# 6 '>>' appends even under noclobber (documents why scripts must never use it)
( set -C; printf 'F' >> exist ) 2>/dev/null; [ "$(cat exist)" = EF ] && ok "6 '>>' appends under noclobber (must be banned)" || no "6"
# 7 race: 40 rounds x 25 concurrent creators of one path; exactly one wins, content = one writer
bad=0
for r in $(seq 1 40); do
  rm -f race.f race.ok.*
  for w in $(seq 1 25); do
    ( set -C; { printf 'writer-%s-' "$w"; head -c 4000 /dev/zero | tr '\0' "$((w % 10))"; } > race.f 2>/dev/null && touch "race.ok.$w" ) 2>/dev/null &
  done
  wait
  winners=$(ls race.ok.* 2>/dev/null | wc -l | tr -d ' ')
  wid=$(ls race.ok.* 2>/dev/null | sed 's/.*race.ok.//')
  if [ "$winners" -ne 1 ]; then bad=$((bad+1)); echo "  round $r winners=$winners"; continue; fi
  exp="$( { printf 'writer-%s-' "$wid"; head -c 4000 /dev/zero | tr '\0' "$((wid % 10))"; } )"
  [ "$(cat race.f)" = "$exp" ] || { bad=$((bad+1)); echo "  round $r content mismatch"; }
done
[ "$bad" -eq 0 ] && ok "7 race: 40 rounds x 25 concurrent creators, exactly one winner, uninterleaved content" || no "7 race bad=$bad"
# 8 /dev/fd identity check usable on this OS
printf 'S' > src; exec 3<src
[ src -ef /dev/fd/3 ] && ok "8 [ path -ef /dev/fd/3 ] identifies the opened file" || no "8 -ef /dev/fd unsupported"
printf 'T' > other; [ other -ef /dev/fd/3 ] && no "8b -ef false positive" || ok "8b -ef distinguishes a different file"
exec 3<&-
echo "SUMMARY noclobber: $pass passed, $fail failed"
