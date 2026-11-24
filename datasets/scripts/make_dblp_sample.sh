#!/usr/bin/env bash
# Builds datasets/samples/dblp/{dblp-sample.xml,dblp.dtd,selection-report.json} from the cached
# dblp.xml.gz prefix (fetch_dblp.sh). Idempotent: skips if the sample exists unless --force.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ "${1:-}" == "--force" ]]; then FORCE=1; fi
OUT="$SAMPLES/dblp"
mkdir -p "$OUT"
if [[ -s "$OUT/dblp-sample.xml" && $FORCE == 0 ]]; then log "dblp sample exists; use --force to rebuild"; exit 0; fi
if [[ ! -s "$CACHE/dblp.xml.gz.prefix" ]]; then bash "$HERE/fetch_dblp.sh"; fi
cp "$CACHE/dblp.dtd" "$OUT/dblp.dtd"
python3 -I "$HERE/select_dblp_sample.py" "$CACHE/dblp.xml.gz.prefix" "$OUT" > "$OUT/selection-report.json"
log "wrote $(grep -c '^<article\|^<inproceedings' "$OUT/dblp-sample.xml" || true) lines of records"
cat "$OUT/selection-report.json"
