#!/usr/bin/env bash
# Self-test for validate-manifest.sh. Copies datasets/ into a fresh mktemp directory, applies one
# corruption per case to the COPY, runs the copied validator, and asserts the exit code.
# Never modifies the real datasets/. Needs the same tools as validate-manifest.sh.
# Exit 0 = every case behaved as expected, 1 = at least one case failed.
set -uo pipefail
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ROOT="$(mktemp -d "${TMPDIR:-/tmp}/validate-manifest-test.XXXXXX")" || { echo "FAIL  cannot create temp dir"; exit 1; }
cleanup() { cd / && find "$ROOT" -depth -delete; }
trap cleanup EXIT
FAILS=0
CASES=0

# run_case NAME EXPECTED_EXIT CORRUPTION_FUNCTION
# Each case runs in its own mktemp directory; all writes use relative literal names after cd.
run_case() {
  local name="$1" want="$2" fn="$3" w got
  w="$(mktemp -d "$ROOT/case.XXXXXX")" || { echo "FAIL  $name (mktemp failed)"; FAILS=$((FAILS + 1)); return; }
  CASES=$((CASES + 1))
  cd "$w" || { echo "FAIL  $name (cd failed)"; FAILS=$((FAILS + 1)); return; }
  mkdir datasets && cp -R "$SRC/." datasets/ || { echo "FAIL  $name (copy failed)"; FAILS=$((FAILS + 1)); return; }
  ( cd datasets && "$fn" ) || { echo "FAIL  $name (corruption step failed)"; FAILS=$((FAILS + 1)); return; }
  bash datasets/scripts/validate-manifest.sh >out.txt 2>&1; got=$?
  if [[ "$got" == "$want" ]]; then echo "PASS  $name (exit $got)"; else echo "FAIL  $name (expected exit $want, got $got; tail of output follows)"; tail -n 5 out.txt; FAILS=$((FAILS + 1)); fi
  cd /
}

c_malformed()   { sed -i.bak '/crossref\/works.jsonl/s/^\(.\)./\1Z/' checksums.sha256 && rm -f checksums.sha256.bak; }
c_wronghash()   { sed -i.bak '/crossref\/works.jsonl/s/^[0-9a-f]\{64\}/0000000000000000000000000000000000000000000000000000000000000000/' checksums.sha256 && rm -f checksums.sha256.bak; }
c_missing()     { rm samples/crossref/works.jsonl; }
c_extra()       { echo extra > samples/crossref/unlisted.txt; }
c_appended()    { printf 'x' >> samples/crossref/works.jsonl; }
c_floating()    { awk '!d && /^      id: "2026-11-24"/ {sub(/2026-11-24/, "latest"); d=1} 1' dataset-manifest.yaml > manifest.new && mv manifest.new dataset-manifest.yaml; }
c_unmodified()  { :; }
c_fixture()     { sed -i.bak 's/Synthetic Author A05/Synthetic Author Z99/' fixtures/synthetic/dblp-articles.xml && rm -f fixtures/synthetic/dblp-articles.xml.bak; }
c_orcidrecords() { echo '{"orcid":"0000-0000-0000-0000"}' > samples/orcid/records.jsonl; }
# sample-set cases (Phase 14): one appended byte in a set file; an unlisted file inside a set
c_setappend()   { printf 'x' >> samples/sets/enriched-2026-11-29/crossref/works.jsonl; }
c_setextra()    { echo extra > samples/sets/enriched-2026-11-29/openalex/unlisted.txt; }

run_case "a: malformed checksum line"        1 c_malformed
run_case "b: well-formed wrong hash"         1 c_wronghash
run_case "c: missing sample file"            1 c_missing
run_case "d: extra unlisted sample file"     1 c_extra
run_case "e: one appended byte in a sample"  1 c_appended
run_case "f: floating snapshot (latest)"     1 c_floating
run_case "g: unmodified copy"                0 c_unmodified
run_case "h: fixture altered (stale hash)"   1 c_fixture
run_case "i: named ORCID records reappear"   1 c_orcidrecords
run_case "j: sample-set file appended byte"  1 c_setappend
run_case "k: unlisted file in a sample set"  1 c_setextra

echo
if (( FAILS == 0 )); then echo "SELF-TEST RESULT: PASS ($CASES/11 cases)"; exit 0; else echo "SELF-TEST RESULT: FAIL ($FAILS failing of $CASES)"; exit 1; fi
