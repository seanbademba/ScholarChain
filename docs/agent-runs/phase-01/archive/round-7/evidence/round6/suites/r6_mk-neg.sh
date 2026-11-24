#!/bin/bash
# Builds r6/neg-validator-r6.sh = r4/neg-validator-r4.sh (NV0-NV14, scratch dir moved to r6/nv)
# + r6/neg-validator-r6-extra.sh (NV15-NV29), then the summary line. Usage: bash mk-neg.sh <scratch>
S="$1"; OUT="$S/r6/neg-validator-r6.sh"
{
  sed -e 's#^N="$S/r4/nv"$#N="$S/r6/nv"#' -e 's/^# Round 4 validator negative tests/# Round 6 validator negative tests (r4 NV0-NV14 + round 6 NV15-NV29)/' "$S/r4/neg-validator-r4.sh" | grep -v '^echo "SUMMARY negative validator r4'
  cat "$S/r6/neg-validator-r6-extra.sh"
  echo 'echo "SUMMARY negative validator r6: $pass passed, $fail failed"'
} > "$OUT"
bash -n "$OUT" && echo "built $OUT"
