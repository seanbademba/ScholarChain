#!/usr/bin/env bash
# Prints cross-dataset linkage statistics for the committed samples. Read-only.
set -euo pipefail
S="$(cd "$(dirname "${BASH_SOURCE[0]}")/../samples" && pwd)"
# With SCHOLARCHAIN_SAMPLE_SET=<name>: statistics of datasets/samples/sets/<name>/ (default: the original sample).
SET_SUB=""
if [[ -n "${SCHOLARCHAIN_SAMPLE_SET:-}" ]]; then
  [[ "$SCHOLARCHAIN_SAMPLE_SET" =~ ^[a-z0-9][a-z0-9.-]{0,63}$ ]] || { echo "bad SCHOLARCHAIN_SAMPLE_SET" >&2; exit 64; }
  S="$S/sets/$SCHOLARCHAIN_SAMPLE_SET"; SET_SUB="/sets/$SCHOLARCHAIN_SAMPLE_SET"
fi
X="$S/dblp/dblp-sample.xml"
tmp="${TMPDIR:-/tmp}/scholarchain-linkage.$$"; mkdir -p "$tmp"; trap 'rm -rf "$tmp"' EXIT

echo "dblp.records            $(grep -c '^<article\|^<inproceedings' "$X")"
echo "dblp.articles           $(grep -c '^<article' "$X")"
echo "dblp.inproceedings      $(grep -c '^<inproceedings' "$X")"
grep -o 'https://doi.org/10\.[^<]*' "$X" | sed 's#https://doi.org/##' | tr 'A-Z' 'a-z' | sort -u > "$tmp/dblp.doi"
echo "dblp.distinct_dois      $(wc -l < "$tmp/dblp.doi" | tr -d ' ')"
echo "dblp.author_elements    $(grep -c '<author' "$X")"
echo "dblp.distinct_authors   $(grep -o '<author[^>]*>[^<]*' "$X" | sed 's/<author[^>]*>//' | sort -u | wc -l | tr -d ' ')"
echo "dblp.authors_with_orcid_attr $(grep -c '<author[^>]*orcid=' "$X" || true)"
echo "dblp.largest_team       $(awk '/^<(article|inproceedings) /{n=0} /<author/{n++; if(n>m)m=n} END{print m+0}' "$X")"
jq -r '.DOI | ascii_downcase' "$S/crossref/works.jsonl" | sort -u > "$tmp/cr.doi"
jq -r '.doi | sub("https://doi.org/"; "") | ascii_downcase' "$S/openalex/works.jsonl" | sort -u > "$tmp/oa.doi"
echo "crossref.records        $(wc -l < "$S/crossref/works.jsonl" | tr -d ' ')"
echo "crossref.dois_in_dblp   $(comm -12 "$tmp/cr.doi" "$tmp/dblp.doi" | wc -l | tr -d ' ')"
echo "openalex.works          $(wc -l < "$S/openalex/works.jsonl" | tr -d ' ')"
echo "openalex.dois_in_dblp   $(comm -12 "$tmp/oa.doi" "$tmp/dblp.doi" | wc -l | tr -d ' ')"
echo "dois_in_dblp_crossref_openalex $(comm -12 "$tmp/cr.doi" "$tmp/oa.doi" | comm -12 - "$tmp/dblp.doi" | wc -l | tr -d ' ')"
echo "openalex.authors        $(wc -l < "$S/openalex/authors.jsonl" | tr -d ' ')"
jq -r '.orcid // empty | sub("https://orcid.org/"; "")' "$S/openalex/authors.jsonl" | sort -u > "$tmp/oa.orcid"
jq -r '.author[]? | .ORCID // empty | sub("https?://orcid.org/"; "")' "$S/crossref/works.jsonl" | sort -u > "$tmp/cr.orcid"
echo "openalex.authors_with_orcid $(wc -l < "$tmp/oa.orcid" | tr -d ' ')"
echo "crossref.distinct_orcids    $(wc -l < "$tmp/cr.orcid" | tr -d ' ')"
echo "crossref.author_entries_total $(jq -r '[.author[]?] | length' "$S/crossref/works.jsonl" | paste -sd+ - | bc)"
echo "orcid_ids_union             $(sort -u "$tmp/oa.orcid" "$tmp/cr.orcid" | wc -l | tr -d ' ')"
echo "orcid_in_both_oa_and_crossref $(comm -12 "$tmp/oa.orcid" "$tmp/cr.orcid" | wc -l | tr -d ' ')"
# ORCID records are NOT committed (privacy). Committed: samples/orcid/orcid-ids.txt. Records are in the local cache.
LC_ALL=C sort -u "$S/orcid/orcid-ids.txt" > "$tmp/orcid.ids"
ORCID_CACHE="${SCHOLARCHAIN_DATASET_CACHE:-${TMPDIR:-/tmp}/scholarchain-dataset-cache}$SET_SUB/orcid-records.jsonl"
grep -o '<author orcid="[^"]*"' "$X" | sed 's/.*orcid="//; s/"//' | sort -u > "$tmp/dblp.orcid"
echo "dblp.distinct_orcids        $(wc -l < "$tmp/dblp.orcid" | tr -d ' ')"
echo "dblp_orcids_also_in_openalex_authors $(comm -12 "$tmp/dblp.orcid" "$tmp/oa.orcid" | wc -l | tr -d ' ')"
echo "dblp_orcids_also_in_crossref $(comm -12 "$tmp/dblp.orcid" "$tmp/cr.orcid" | wc -l | tr -d ' ')"
echo "orcid.ids_committed    $(wc -l < "$S/orcid/orcid-ids.txt" | tr -d ' ')"
echo "orcid.fetched_ids_in_openalex $(comm -12 "$tmp/orcid.ids" "$tmp/oa.orcid" | wc -l | tr -d ' ')"
echo "orcid.fetched_ids_in_crossref $(comm -12 "$tmp/orcid.ids" "$tmp/cr.orcid" | wc -l | tr -d ' ')"
if [[ -s "$ORCID_CACHE" ]]; then
  jq -r '.works[]?.external_ids[]? | select(.type=="doi") | .value | ascii_downcase' "$ORCID_CACHE" | sort -u > "$tmp/orcid.doi"
  echo "orcid.work_dois_in_dblp_sample $(comm -12 "$tmp/orcid.doi" "$tmp/dblp.doi" | wc -l | tr -d ' ') (from local cache)"
else
  echo "orcid.work_dois_in_dblp_sample n/a (ORCID records not in cache; run fetch_orcid.sh --force to regenerate)"
fi
