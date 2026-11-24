#!/bin/bash
# Builds r7/neg-validator-r7.sh = r6/neg-validator-r6.sh (NV0-NV29; scratch dir moved to
# r7/nv; NV21 retargeted, see below) + r7/neg-validator-r7-extra.sh (NV30-NV43) + summary.
# NV21 changed expectation (round 7, finding C): the infra application-source
# extensions moved from a literal case row to the INFRA_APPSRC_EXTS list, so the
# mutation now removes "sc" from that list; the expected validator failure text is
# unchanged ("application-source denial missing or incomplete").
# Usage: bash mk-neg-r7.sh <scratch>
S="$1"; OUT="$S/r7/neg-validator-r7.sh"
{
  sed -e 's#^N="$S/r6/nv"$#N="$S/r7/nv"#' \
      -e 's/^# Round 6 validator negative tests (r4 NV0-NV14 + round 6 NV15-NV29)/# Round 7 validator negative tests (r4 NV0-NV14 + round 6 NV15-NV29 + round 7 NV30-NV43)/' \
      "$S/r6/neg-validator-r6.sh" \
  | grep -v '^echo "SUMMARY negative validator r6' \
  | awk '/expect_fail NV21 / { print "fresh; sed '"'"'s/^INFRA_APPSRC_EXTS=\"scala sc sbt /INFRA_APPSRC_EXTS=\"scala sbt /'"'"' \"$E6\" > \"$N/.claude/hooks/enforce-ownership.sh\"; put .claude/hooks/enforce-ownership.sh; expect_fail NV21 '"'"'application-source denial missing or incomplete'"'"'"; next } { print }'
  cat "$S/r7/neg-validator-r7-extra.sh"
  echo 'echo "SUMMARY negative validator r7: $pass passed, $fail failed"'
} > "$OUT"
bash -n "$OUT" && echo "built $OUT ($(grep -c 'expect_fail NV' "$OUT") expect_fail cases + NV0)"
