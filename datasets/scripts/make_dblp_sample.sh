#!/usr/bin/env bash
# Builds datasets/samples/dblp/{dblp-sample.xml,dblp.dtd,selection-report.json} from the cached
# dblp.xml.gz prefix (fetch_dblp.sh). Idempotent: skips if the sample exists unless --force.
# Usage: make_dblp_sample.sh [--force] [--cap N] [--extra-seeds K]   (defaults 400 and 0 = original sample)
# With SCHOLARCHAIN_SAMPLE_SET (common.sh) the output goes to samples/sets/<name>/dblp/ and the remote
# identification of the prefix (dblp.remote-info.txt, dblp.xml.gz.md5) is copied alongside.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SEL=()
while (( $# )); do
  case "$1" in
    --force) FORCE=1;;
    --cap|--extra-seeds) SEL+=("$1" "$2"); shift;;
    *) echo "unknown arg $1" >&2; exit 64;;
  esac
  shift
done
OUT="$SAMPLES/dblp"
mkdir -p "$OUT"
if [[ -s "$OUT/dblp-sample.xml" && $FORCE == 0 ]]; then log "dblp sample exists; use --force to rebuild"; exit 0; fi
if [[ ! -s "$CACHE/dblp.xml.gz.prefix" ]]; then bash "$HERE/fetch_dblp.sh"; fi
cp "$CACHE/dblp.dtd" "$OUT/dblp.dtd"
if [[ -n "$SAMPLE_SET" ]]; then cp "$CACHE/dblp.remote-info.txt" "$OUT/dblp.remote-info.txt"; cp "$CACHE/dblp.xml.gz.md5" "$OUT/dblp.xml.gz.md5"; fi
python3 -I "$HERE/select_dblp_sample.py" "$CACHE/dblp.xml.gz.prefix" "$OUT" ${SEL[@]+"${SEL[@]}"} >"$OUT/selection-report.json"
log "wrote $(grep -c '^<article\|^<inproceedings' "$OUT/dblp-sample.xml" || true) lines of records"
cat "$OUT/selection-report.json"
