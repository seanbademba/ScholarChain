#!/usr/bin/env bash
# Bounded, resumable, idempotent fetch of public ORCID records for ORCID iDs found in the
# OpenAlex author sample and the Crossref author lists.
#   GET https://pub.orcid.org/v3.0/{orcid}/record   Accept: application/json   (anonymous, no token)
# ~1 request/second, at most 2 retries, cap 100 iDs. No client id/secret is used or registered.
# Privacy (repair-02, human decision): fetched ORCID records are personal data and are written ONLY
# to the cache outside the repository ($SCHOLARCHAIN_DATASET_CACHE, default $TMPDIR/scholarchain-
# dataset-cache/orcid-records.jsonl), never into datasets/samples. Committed outputs are the sorted iD
# list (samples/orcid/orcid-ids.txt) and the fetch log (iD and HTTP status only).
# Data minimisation of the cached projection: iD, name fields, employment/education organisation
# summaries, up to 20 work summaries with external ids. No emails, addresses, researcher URLs,
# keywords or other identifiers.
# Usage: fetch_orcid.sh [--force] [--max-ids N]
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
MAX_IDS=100
while (( $# )); do
  case "$1" in
    --force) FORCE=1;;
    --max-ids) MAX_IDS="$2"; shift;;
    *) echo "unknown arg $1" >&2; exit 64;;
  esac
  shift
done
if (( MAX_IDS > 300 )); then echo "cap exceeded (300 ORCID iDs)" >&2; exit 64; fi
OA="$SAMPLES/openalex/authors.jsonl"; CR="$SAMPLES/crossref/works.jsonl"
if [[ ! -s "$OA" || ! -s "$CR" ]]; then echo "run fetch_crossref_openalex.sh first" >&2; exit 1; fi
mkdir -p "$SAMPLES/orcid" "$CACHE/orcid"
if [[ $FORCE == 1 ]]; then rm -rf "$CACHE/orcid"; mkdir -p "$CACHE/orcid"; fi

{ jq -r '.orcid // empty' "$OA" | sed 's#https://orcid.org/##';
  jq -r '.author[]? | .ORCID // empty' "$CR" | sed 's#https\?://orcid.org/##'; } \
  | grep -E '^[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]$' | awk -v n="$MAX_IDS" '!s[$0]++ && c < n {print; c++}' > "$WORK/orcid-ids.txt"
LC_ALL=C sort "$WORK/orcid-ids.txt" > "$SAMPLES/orcid/orcid-ids.txt"
log "ORCID iDs selected: $(wc -l < "$WORK/orcid-ids.txt" | tr -d ' ')"

: > "$SAMPLES/orcid/fetch-log.tsv"; : > "$WORK/orcid-records.jsonl.new"
while read -r oid; do
  f="$CACHE/orcid/$oid.json"
  if [[ -s "$f" ]]; then st=200; elif [[ -e "$f.err" ]]; then st=$(cat "$f.err"); else
    st=$(http_get "https://pub.orcid.org/v3.0/$oid/record" "$f" application/json 1)
    if [[ "$st" != 200 ]]; then printf '%s' "$st" > "$f.err"; fi
  fi
  printf '%s\t%s\n' "$oid" "$st" >> "$SAMPLES/orcid/fetch-log.tsv"
  if [[ -s "$f" ]]; then
    jq -c '{
      orcid: ."orcid-identifier".path,
      last_modified: .history."last-modified-date".value,
      given_names: .person.name."given-names".value,
      family_name: .person.name."family-name".value,
      credit_name: .person.name."credit-name".value,
      employments: [.["activities-summary"].employments."affiliation-group"[]?.summaries[]?."employment-summary" | {
        org: .organization.name, country: .organization.address.country,
        org_id: .organization."disambiguated-organization", role: ."role-title",
        start_year: ."start-date".year.value, end_year: ."end-date".year.value}],
      educations: [.["activities-summary"].educations."affiliation-group"[]?.summaries[]?."education-summary" | {
        org: .organization.name, country: .organization.address.country,
        org_id: .organization."disambiguated-organization"}],
      works_total: ((.["activities-summary"].works.group // []) | length),
      works: [(.["activities-summary"].works.group // [])[:20][] | {
        title: .["work-summary"][0].title.title.value,
        year: .["work-summary"][0]."publication-date".year.value,
        external_ids: [."external-ids"."external-id"[]? | {type: ."external-id-type", value: ."external-id-value"}]}]
    }' "$f" >> "$WORK/orcid-records.jsonl.new"
  fi
done < "$WORK/orcid-ids.txt"
mv "$WORK/orcid-records.jsonl.new" "$WORK/orcid-records.jsonl"
log "orcid records (cache only, not committed): $(wc -l < "$WORK/orcid-records.jsonl" | tr -d ' ')"
