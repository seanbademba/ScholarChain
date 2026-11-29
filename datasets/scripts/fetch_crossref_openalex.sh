#!/usr/bin/env bash
# Bounded, resumable, idempotent fetch of Crossref and OpenAlex work records for the DOIs of the
# DBLP sample, and OpenAlex author records for their authorships.
#   Crossref : GET https://api.crossref.org/works/{doi}        ~1 request/second, no mailto
#   OpenAlex : GET https://api.openalex.org/works/doi:{doi}    <= 5 requests/second, no key, no mailto
#              GET https://api.openalex.org/authors/{id}
# Size trimming (documented in the manifest): Crossref drops .reference; OpenAlex works drop
# abstract_inverted_index, related_works, counts_by_year, concepts, locations, keywords; authors
# drop counts_by_year, x_concepts, topic_share, topics (the full cached responses are not committed).
# Raw responses are cached in $CACHE (one file per id) so reruns skip finished requests.
# Outputs (JSON Lines, deterministic order): samples/crossref/works.jsonl,
# samples/openalex/{works,authors}.jsonl, plus samples/*/fetch-log.tsv.
# --lean (optional; default off = the original trimming) replaces the OpenAlex trimming with an
# explicit field projection (lean-openalex-work.jq, lean-openalex-author.jq in this directory): every
# field the Hadoop OpenAlex normalizer reads plus identifying metadata (ids, dates, counts), so that a
# larger sample set stays under the 10,000,000-byte staged-input bound. Values are copied unchanged.
# Sample sets (SCHOLARCHAIN_SAMPLE_SET, see common.sh) may use up to 2000 DOIs / 4000 authors.
# Usage: fetch_crossref_openalex.sh [--force] [--lean] [--max-dois N] [--max-authors N]
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MAX_DOIS=150; MAX_AUTHORS=300; LEAN=0
while (( $# )); do
  case "$1" in
    --force) FORCE=1;;
    --lean) LEAN=1;;
    --max-dois) MAX_DOIS="$2"; shift;;
    --max-authors) MAX_AUTHORS="$2"; shift;;
    *) echo "unknown arg $1" >&2; exit 64;;
  esac
  shift
done
CAP_DOIS=500; CAP_AUTHORS=1000
if [[ -n "$SAMPLE_SET" ]]; then CAP_DOIS=2000; CAP_AUTHORS=4000; fi
if (( MAX_DOIS > CAP_DOIS || MAX_AUTHORS > CAP_AUTHORS )); then echo "caps exceeded ($CAP_DOIS DOIs / $CAP_AUTHORS authors)" >&2; exit 64; fi
WORK_TRIM='del(.abstract_inverted_index, .related_works, .counts_by_year, .concepts, .locations, .keywords)'
AUTHOR_TRIM='del(.counts_by_year, .x_concepts, .topic_share, .topics)'
if (( LEAN )); then
  WORK_TRIM=$(cat "$HERE/lean-openalex-work.jq"); AUTHOR_TRIM=$(cat "$HERE/lean-openalex-author.jq")
fi
XML="$SAMPLES/dblp/dblp-sample.xml"
if [[ ! -s "$XML" ]]; then echo "build the DBLP sample first (make_dblp_sample.sh)" >&2; exit 1; fi
mkdir -p "$SAMPLES/crossref" "$SAMPLES/openalex" "$CACHE/crossref" "$CACHE/openalex-works" "$CACHE/openalex-authors"
if [[ $FORCE == 1 ]]; then rm -rf "$CACHE/crossref" "$CACHE/openalex-works" "$CACHE/openalex-authors"; mkdir -p "$CACHE/crossref" "$CACHE/openalex-works" "$CACHE/openalex-authors"; fi

# path-safe DOI encoding: percent-encode everything except unreserved characters and "/"
enc_doi() { jq -rn --arg s "$1" '$s | @uri | gsub("%2F"; "/")'; }
safe() { printf '%s' "$1" | sed 's#/#%2F#g'; }

python3 -I "$HERE/dblp_dois.py" "$XML" "$MAX_DOIS" > "$WORK/dois.tsv"
log "DOIs selected: $(wc -l < "$WORK/dois.tsv" | tr -d ' ')"

: > "$SAMPLES/crossref/fetch-log.tsv"; : > "$SAMPLES/openalex/fetch-log.tsv"
while IFS=$'\t' read -r doi key na; do
  e=$(enc_doi "$doi"); f="$CACHE/crossref/$(safe "$doi").json"
  if [[ -s "$f" ]]; then st=200; elif [[ -e "$f.404" ]]; then st=404; else
    st=$(http_get "https://api.crossref.org/works/$e" "$f" application/json 1)
    if [[ "$st" == 404 ]]; then : > "$f.404"; fi
  fi
  printf '%s\t%s\t%s\n' "$doi" "$key" "$st" >> "$SAMPLES/crossref/fetch-log.tsv"
  f="$CACHE/openalex-works/$(safe "$doi").json"
  if [[ -s "$f" ]]; then st=200; elif [[ -e "$f.404" ]]; then st=404; else
    st=$(http_get "https://api.openalex.org/works/doi:$e" "$f" application/json 0.2)
    if [[ "$st" == 404 ]]; then : > "$f.404"; fi
  fi
  printf '%s\t%s\t%s\n' "$doi" "$key" "$st" >> "$SAMPLES/openalex/fetch-log.tsv"
done < "$WORK/dois.tsv"

# Crossref JSON Lines: the "message" object of each work, in DOI-list order
: > "$SAMPLES/crossref/works.jsonl.new"
while IFS=$'\t' read -r doi key na; do
  f="$CACHE/crossref/$(safe "$doi").json"
  if [[ -s "$f" ]]; then jq -c '.message | del(.reference)' "$f" >> "$SAMPLES/crossref/works.jsonl.new"; fi
done < "$WORK/dois.tsv"
mv "$SAMPLES/crossref/works.jsonl.new" "$SAMPLES/crossref/works.jsonl"

: > "$SAMPLES/openalex/works.jsonl.new"
while IFS=$'\t' read -r doi key na; do
  f="$CACHE/openalex-works/$(safe "$doi").json"
  if [[ -s "$f" ]]; then jq -c "$WORK_TRIM" "$f" >> "$SAMPLES/openalex/works.jsonl.new"; fi
done < "$WORK/dois.tsv"
mv "$SAMPLES/openalex/works.jsonl.new" "$SAMPLES/openalex/works.jsonl"

# OpenAlex authors: distinct author ids from authorships, in order of first appearance, capped
jq -r '.authorships[]?.author.id // empty' "$SAMPLES/openalex/works.jsonl" | awk -v n="$MAX_AUTHORS" '!s[$0]++ && c < n {print; c++}' > "$WORK/author-ids.txt"
log "OpenAlex author ids: $(wc -l < "$WORK/author-ids.txt" | tr -d ' ')"
: > "$SAMPLES/openalex/authors.jsonl.new"; : > "$SAMPLES/openalex/authors-fetch-log.tsv"
while read -r aid; do
  short="${aid##*/}"; f="$CACHE/openalex-authors/$short.json"
  if [[ -s "$f" ]]; then st=200; elif [[ -e "$f.404" ]]; then st=404; else
    st=$(http_get "https://api.openalex.org/authors/$short" "$f" application/json 0.2)
    if [[ "$st" == 404 ]]; then : > "$f.404"; fi
  fi
  printf '%s\t%s\n' "$short" "$st" >> "$SAMPLES/openalex/authors-fetch-log.tsv"
  if [[ -s "$f" ]]; then jq -c "$AUTHOR_TRIM" "$f" >> "$SAMPLES/openalex/authors.jsonl.new"; fi
done < "$WORK/author-ids.txt"
mv "$SAMPLES/openalex/authors.jsonl.new" "$SAMPLES/openalex/authors.jsonl"
log "crossref works: $(wc -l < "$SAMPLES/crossref/works.jsonl" | tr -d ' ')  openalex works: $(wc -l < "$SAMPLES/openalex/works.jsonl" | tr -d ' ')  openalex authors: $(wc -l < "$SAMPLES/openalex/authors.jsonl" | tr -d ' ')"
