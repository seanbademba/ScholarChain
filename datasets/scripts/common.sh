#!/usr/bin/env bash
# Shared helpers for ScholarChain dataset scripts. Source this file; do not execute it.
# No secrets, no tokens, no mailto parameter, generic User-Agent only.
UA="ScholarChain-course-project/0.1 (bounded sample script)"
DS_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SAMPLES="$DS_ROOT/samples"
CACHE="${SCHOLARCHAIN_DATASET_CACHE:-${TMPDIR:-/tmp}/scholarchain-dataset-cache}"
FORCE=0
# Optional versioned sample set (Phase 14). Unset (default) = the original fixed layout
# datasets/samples/<dataset>/ and the original cache list files. Set SCHOLARCHAIN_SAMPLE_SET=<name>
# to write datasets/samples/sets/<name>/<dataset>/ and keep the set's list files in $CACHE/sets/<name>.
# Per-id raw API responses stay shared in $CACHE (they are identical for the same request).
SAMPLE_SET="${SCHOLARCHAIN_SAMPLE_SET:-}"
WORK="$CACHE"
if [[ -n "$SAMPLE_SET" ]]; then
  if [[ ! "$SAMPLE_SET" =~ ^[a-z0-9][a-z0-9.-]{0,63}$ ]]; then echo "SCHOLARCHAIN_SAMPLE_SET must match [a-z0-9][a-z0-9.-]{0,63}" >&2; exit 64; fi
  SAMPLES="$DS_ROOT/samples/sets/$SAMPLE_SET"; WORK="$CACHE/sets/$SAMPLE_SET"
fi
mkdir -p "$SAMPLES" "$CACHE" "$WORK"

log() { printf '[%s] %s\n' "$(date -u +%H:%M:%S)" "$*" >&2; }

# http_get URL OUTFILE ACCEPT GAP
# GAP is the minimum seconds between requests (1 for Crossref/ORCID, 0.2 for OpenAlex).
# Prints the HTTP status on stdout. At most 2 retries on transient errors (429, 5xx, curl failure).
# 400/404/410 are returned as a status. The output file is written only for 200.
http_get() {
  local url="$1" out="$2" accept="${3:-application/json}" gap="${4:-1}"
  local attempt=0 code
  while :; do
    sleep "$gap"
    code=$(curl -sS -m 60 -A "$UA" -H "Accept: $accept" -o "$out.part" -w '%{http_code}' "$url" 2>/dev/null) || code=000
    if [[ "$code" == 200 ]]; then mv "$out.part" "$out"; echo 200; return 0; fi
    rm -f "$out.part"
    if [[ "$code" == 404 || "$code" == 400 || "$code" == 410 ]]; then echo "$code"; return 0; fi
    attempt=$((attempt + 1))
    if (( attempt > 2 )); then echo "$code"; return 0; fi
    sleep $((attempt * 3))
  done
}
