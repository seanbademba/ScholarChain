echo "== ROUND 6: abbreviated / unknown / forbidden option refusals (expect rc=64, no canary, no file) =="
OPEN="$(mkc open.pager 'exit 0')"
for c in "grep --open=$OPEN foo" "grep --op=$OPEN foo" "grep --open-files=$OPEN foo" "grep -O$OPEN foo" "grep -nO $OPEN foo" "log --out=$S/x6" "log --outp=$S/x6" "show --output=$S/x6 HEAD" "diff --ext" "show --tex HEAD~3" "diff --no-index a.txt b.dat" "grep --untracked foo" "describe --dirty" "log --show-signature -1" "blame --contents a.txt b.dat" "log --unknown-option" "status -sO" "log -n"; do
  # shellcheck disable=SC2086
  run wrap 0 $c
  if [ "$RC" -eq 64 ] && [ -z "$FIRED" ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s r6-refuse rc=%-3s %-48s canaries: %s\n' "$st" "$RC" "${c//$CB\//}" "${FIRED:-none}"
done
if [ -e "$S/x6" ]; then echo "FAIL a refused output option still wrote a file"; fail=$((fail+1)); else echo "PASS no file written by refused output options"; pass=$((pass+1)); fi
echo "-- raw git positive controls for the abbreviations (real git 2.54 behaviour; expected to fire / write)"
for c in "grep --open=$OPEN foo" "grep --op=$OPEN foo"; do
  # shellcheck disable=SC2086
  run raw 0 $c
  printf 'raw-control rc=%-3s %-40s canaries: %s\n' "$RC" "${c//$CB\//}" "${FIRED:-none}"
  fired_any="$fired_any $FIRED"
done
run raw 0 show --output="$S/x6raw" HEAD
if [ -e "$S/x6raw" ]; then echo "raw-control show --output=FILE wrote the file (positive control)"; else echo "raw-control show --output=FILE wrote nothing"; fi
echo "-- allowed forms still run under the wrapper (expect rc=0, no canary)"
for c in "status --short" "status -sb" "status --porcelain=v1" "diff --stat" "diff --name-only HEAD~1" "log --oneline -3" "log -n 2 --format=%H" "show --stat HEAD" "grep -n foo" "grep -o foo" "ls-files -o --exclude-standard" "rev-parse --abbrev-ref HEAD" "blame -L 1,1 b.dat" "describe --always" "rev-list --count HEAD" "shortlog -sn HEAD" "remote"; do
  # shellcheck disable=SC2086
  run wrap 0 $c
  if [ "$RC" -eq 0 ] && [ -z "$FIRED" ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s r6-allowed rc=%-3s %-36s canaries: %s\n' "$st" "$RC" "$c" "${FIRED:-none}"
done
