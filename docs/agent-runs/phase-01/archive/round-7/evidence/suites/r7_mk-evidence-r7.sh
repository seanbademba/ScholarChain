#!/bin/bash
# Assembles <scratch>/r7/evidence/ (frozen round 3/5/6 outputs carried forward,
# round 7 suites, patches, REPRODUCE.txt) and its SHA256SUMS. Scratch only.
S=/private/tmp/claude-501/-Users-bademba-Desktop-CS-441-Project-ScholarChain/fca04850-cfc9-457b-8e41-1c436036c7d0/scratchpad
E="$S/r7/evidence"
mkdir -p "$E/round3" "$E/round5" "$E/round6" "$E/suites"
cp -p "$S/r6/evidence/round3/"* "$E/round3/"
cp -p "$S/r6/evidence/round5/"* "$E/round5/"
for f in "$S/r6/evidence/"*.txt "$S/r6/evidence/"*.patch "$S/r6/evidence/baseline-r6.sha256" "$S/r6/evidence/SHA256SUMS"; do
  [ -f "$f" ] && cp -p "$f" "$E/round6/$(basename "$f")"
done
cp -pR "$S/r6/evidence/suites" "$E/round6/suites"
cp -p "$S/baseline-r7.SHA256SUMS" "$E/baseline-r7.sha256"
for f in r7/probe-harness-r7.sh r7/probe-cases-r7-misc.txt r7/probe-cases-r7-A.txt r7/probe-cases-r7-new.txt r7/probe-cases-prior-r7.txt r7/probe-cases-r7-all.txt \
         r7/gen-cases-a-r7.sh r7/mk-prior-r7.awk r7/realbin-git-r7.sh r7/realbin-wrapper-r7.sh r7/fi-r7.sh r7/fi-inject.txt r7/fi-cases.txt \
         r7/b-trace.sh r7/apfs-fold.sh r7/apfs-fold2.sh r7/jq-bytes.sh r7/hookmode-r7.sh r7/neg-validator-r7-extra.sh r7/mk-neg-r7.sh r7/neg-validator-r7.sh \
         r7/mkval-r7.sh r7/verify-r7.sh r7/mkpatches-r7.sh r7/mk-evidence-r7.sh r7/smoke-cases.txt \
         r6/canary-git-r6.sh r3/noclobber-test.sh r3/create-record-test.sh r6/snapshot.sh; do
  cp -p "$S/$f" "$E/suites/$(echo "$f" | tr '/' '_')"
done
cp -p "$S/r7/phase01-round7.patch" "$E/phase01-round7.patch"
cp -p "$S/phase01-final-cumulative-r7.patch" "$E/phase01-final-cumulative-r7.patch"
cp -p "$S/r7/REPRODUCE.txt" "$E/REPRODUCE.txt"
cd "$E" && find . -type f ! -name SHA256SUMS | LC_ALL=C sort | xargs shasum -a 256 > SHA256SUMS
wc -l < SHA256SUMS
