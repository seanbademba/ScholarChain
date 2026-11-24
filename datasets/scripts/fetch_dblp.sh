#!/usr/bin/env bash
# Bounded DBLP fetch: downloads ONLY a byte-range prefix of dblp.xml.gz (default 64 MiB of ~1 GB),
# plus dblp.dtd and the published md5. Resumable. Never downloads the full file unless --full --yes
# is given; --full prints the size first. The DBLP search/person APIs sit behind a bot challenge
# (HTTP 202 "Making sure you're not a bot"), so they are not used and the challenge is not bypassed.
#
# Range safety (repair-02, F3): every range request uses curl --fail and --max-filesize equal to the
# requested range length, records the response headers, and is accepted ONLY if the status is 206, the
# Content-Range equals "bytes START-END/TOTAL" for the request and the known total, and the received
# byte count equals the range length. Otherwise the chunk is deleted, nothing is appended, exit 3.
# Resume aborts (exit 4) if the live Content-Length/Last-Modified differ from the cached remote info.
#
# Usage: fetch_dblp.sh [--prefix-mib N] [--prefix-bytes N] [--force] [--full --yes]
#   --prefix-bytes is for tests (same 256 MiB cap).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
BASE="https://dblp.org/xml"
PREFIX_BYTES=$((64 * 1024 * 1024)); FULL=0; YES=0
while (( $# )); do
  case "$1" in
    --force) FORCE=1;;
    --prefix-mib) PREFIX_BYTES=$(( $2 * 1024 * 1024 )); shift;;
    --prefix-bytes) PREFIX_BYTES="$2"; shift;;
    --full) FULL=1;;
    --yes) YES=1;;
    *) echo "unknown arg $1" >&2; exit 64;;
  esac
  shift
done
if (( PREFIX_BYTES > 256 * 1024 * 1024 )); then echo "prefix capped at 256 MiB" >&2; exit 64; fi
if (( PREFIX_BYTES < 1 )); then echo "prefix must be positive" >&2; exit 64; fi

fsize() { wc -c < "$1" | tr -d ' '; }   # portable (BSD and GNU); stat flags differ

hdr=$(curl -sS --fail -I -m 60 -A "$UA" "$BASE/dblp.xml.gz" | tr -d '\r') || { echo "HEAD request failed" >&2; exit 5; }
size=$(printf '%s\n' "$hdr" | awk 'tolower($1)=="content-length:"{print $2}' | tail -n 1)
lm=$(printf '%s\n' "$hdr" | awk 'tolower($1)=="last-modified:"{sub(/^[^:]*: /,"");print}' | tail -n 1)
if [[ ! "$size" =~ ^[0-9]+$ || -z "$lm" ]]; then echo "remote Content-Length/Last-Modified missing" >&2; exit 5; fi
log "dblp.xml.gz Content-Length=$size Last-Modified=$lm"

dest="$CACHE/dblp.xml.gz.prefix"; info="$CACHE/dblp.remote-info.txt"
if [[ $FORCE == 1 ]]; then rm -f "$dest" "$info"; fi
have=0
if [[ -f "$dest" ]]; then have=$(fsize "$dest"); fi
if (( have > 0 )); then
  if [[ ! -s "$info" ]]; then echo "cached prefix exists but dblp.remote-info.txt is missing; re-run with --force" >&2; exit 4; fi
  csize=$(sed -n 1p "$info"); clm=$(sed -n 2p "$info")
  if [[ "$csize" != "$size" || "$clm" != "$lm" ]]; then
    echo "ABORT: remote file changed since the cached prefix (cached $csize / $clm, live $size / $lm). Re-run with --force." >&2; exit 4
  fi
fi
printf '%s\n%s\n' "$size" "$lm" > "$info"
if (( FULL )); then
  if (( ! YES )); then echo "FULL download is $size bytes. Re-run with --full --yes to proceed." >&2; exit 2; fi
  PREFIX_BYTES=$size
fi
if (( PREFIX_BYTES > size )); then PREFIX_BYTES=$size; fi

if [[ ! -s "$CACHE/dblp.dtd" || $FORCE == 1 ]]; then curl -sS --fail -m 60 -A "$UA" -o "$CACHE/dblp.dtd" "$BASE/dblp.dtd"; fi
curl -sS --fail -m 60 -A "$UA" -o "$CACHE/dblp.xml.gz.md5" "$BASE/dblp.xml.gz.md5"

# fetch_range START END : downloads one range into $dest.new, verifies it, appends it. Exit 3 on any mismatch.
fetch_range() {
  local start="$1" end="$2" rc=0 hf="$dest.hdr" status cr got
  local len=$(( end - start + 1 ))
  rm -f "$dest.new" "$hf"
  curl -sS --fail -m 1200 -A "$UA" --max-filesize "$len" -D "$hf" -r "$start-$end" -o "$dest.new" "$BASE/dblp.xml.gz" || rc=$?
  status=$(tr -d '\r' < "$hf" 2>/dev/null | awk '/^HTTP\//{s=$2} END{print s}')
  cr=$(tr -d '\r' < "$hf" 2>/dev/null | awk 'tolower($1)=="content-range:"{c=$0} END{sub(/^[^:]*: */,"",c); print c}')
  got=0; if [[ -f "$dest.new" ]]; then got=$(fsize "$dest.new"); fi
  rm -f "$hf"
  if (( rc != 0 )); then rm -f "$dest.new"; echo "REJECTED range $start-$end: curl failed (exit $rc, HTTP ${status:-none})" >&2; exit 3; fi
  if [[ "$status" != 206 ]]; then rm -f "$dest.new"; echo "REJECTED range $start-$end: HTTP status ${status:-none}, expected 206" >&2; exit 3; fi
  if [[ "$cr" != "bytes $start-$end/$size" ]]; then rm -f "$dest.new"; echo "REJECTED range $start-$end: Content-Range '$cr', expected 'bytes $start-$end/$size'" >&2; exit 3; fi
  if (( got != len )); then rm -f "$dest.new"; echo "REJECTED range $start-$end: received $got bytes, expected $len" >&2; exit 3; fi
  cat "$dest.new" >> "$dest"; rm -f "$dest.new"
}

if (( have < PREFIX_BYTES )); then
  log "fetching bytes $have-$((PREFIX_BYTES - 1))"
  fetch_range "$have" "$((PREFIX_BYTES - 1))"
else
  log "prefix already present ($have bytes)"
fi
log "done: $(fsize "$dest") bytes in $dest"
