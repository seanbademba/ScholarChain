#!/bin/bash
# Assembles <scratch>/r6/evidence/ (stable names) and its SHA256SUMS. Scratch only.
# REPRODUCE.txt is authored separately (r6/REPRODUCE.txt) and copied in.
S=/private/tmp/claude-501/-Users-bademba-Desktop-CS-441-Project-ScholarChain/fca04850-cfc9-457b-8e41-1c436036c7d0/scratchpad
E="$S/r6/evidence"
mkdir -p "$E/round3" "$E/round5" "$E/suites"
cp -p "$S/r3/canary-results.txt" "$E/round3/safegit-canary-r3.txt"
cp -p "$S/r3/create-record-results.txt" "$E/round3/create-record-r3.txt"
cp -p "$S/r3/noclobber-results.txt" "$E/round3/noclobber-r3.txt"
cp -p "$S/r3/probe-results-r3.txt" "$E/round3/probe-results-r3.txt"
cp -p "$S/r3/validator-r3.txt" "$E/round3/validator-r3.txt"
cp -p "$S/r3/neg-validator-r3.txt" "$E/round3/neg-validator-r3.txt"
cp -p "$S/r5/probe-results-r5.txt" "$E/round5/probe-results-r5.txt"
cp -p "$S/r5/validator-r5.txt" "$E/round5/validator-r5.txt"
cp -p "$S/r5/neg-validator-r5.txt" "$E/round5/neg-validator-r5.txt"
for f in r3/canary-git.sh r3/create-record-test.sh r3/noclobber-test.sh r3/probe-harness-r3.sh r3/probe-cases-r3.txt \
         r6/probe-harness-r6.sh r6/probe-cases-prior-r6.txt r6/probe-cases-r6-new.txt r6/probe-cases-r6-new2.txt r6/probe-cases-r6-all.txt \
         r6/mk-prior.awk r6/run-new.sh r6/canary-r6-block.sh r6/mk-canary.sh r6/canary-git-r6.sh r6/hookmode-r6.sh \
         r6/neg-validator-r6-extra.sh r6/mk-neg.sh r6/neg-validator-r6.sh r6/realbin.sh r6/verify-r6.sh r6/mkpatches-r6.sh r6/snapshot.sh r6/mk-evidence.sh; do
  cp -p "$S/$f" "$E/suites/$(echo "$f" | tr '/' '_')"
done
cp -p "$S/r6/phase01-round6.patch" "$E/phase01-round6.patch"
cp -p "$S/phase01-final-cumulative-r6.patch" "$E/phase01-final-cumulative-r6.patch"
cp -p "$S/r6/REPRODUCE.txt" "$E/REPRODUCE.txt"
cd "$E" && find . -type f ! -name SHA256SUMS | LC_ALL=C sort | xargs shasum -a 256 > SHA256SUMS
wc -l < SHA256SUMS
