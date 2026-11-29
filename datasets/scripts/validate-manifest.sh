#!/usr/bin/env bash
# Validates datasets/dataset-manifest.yaml against the files under datasets/.
# Read-only. Needs: bash, jq, ruby (stdlib YAML, only to convert YAML to JSON), shasum, xmllint (optional).
# Checks: required fields; snapshot is a concrete date (no latest/floating); S3 prefixes use the
# bucket placeholder; license URL and verification date; schema file exists; every sample file is
# listed with a matching sha256 and byte count; no unlisted sample files; size bounds; checksums.sha256
# agrees; JSONL lines parse; DBLP sample is well-formed XML with a >= 20-author record.
# Exit 0 = all checks passed, 1 = at least one check failed.
set -uo pipefail
DS="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MAN="$DS/dataset-manifest.yaml"
FAILS=0
pass() { printf 'PASS  %s\n' "$*"; }
fail() { printf 'FAIL  %s\n' "$*"; FAILS=$((FAILS + 1)); }

if [[ ! -s "$MAN" ]]; then fail "manifest missing: $MAN"; exit 1; fi
J=$(ruby -ryaml -rjson -e 'puts JSON.generate(YAML.safe_load(File.read(ARGV[0])))' "$MAN" 2>&1) || { fail "manifest is not valid YAML: $J"; exit 1; }
pass "manifest parses as YAML"

MAX_TOTAL=$(printf '%s' "$J" | jq -r '.limits.max_total_sample_bytes // empty')
MAX_FILE=$(printf '%s' "$J" | jq -r '.limits.max_file_sample_bytes // empty')
if [[ -z "$MAX_TOTAL" || -z "$MAX_FILE" ]]; then fail "limits.max_total_sample_bytes / max_file_sample_bytes missing"; MAX_TOTAL=5242880; MAX_FILE=5242880; fi

REQ='["id","status","owner","source","license","snapshot","format","full_size","s3_prefix","checksums","subset_rule","schema","schema_version","retrieval_command","linkage_keys","update_method","limitations","privacy","validation_commands"]'
for id in $(printf '%s' "$J" | jq -r '.datasets[].id'); do
  d=$(printf '%s' "$J" | jq -c --arg id "$id" '.datasets[] | select(.id==$id)')
  missing=$(printf '%s' "$d" | jq -r --argjson r "$REQ" '. as $o | $r | map(select($o[.] == null or $o[.] == "" or $o[.] == [])) | join(",")')
  if [[ -n "$missing" ]]; then fail "$id: missing required fields: $missing"; else pass "$id: required fields present"; fi
  status=$(printf '%s' "$d" | jq -r '.status')
  case "$status" in used|considered-not-used) ;; *) fail "$id: status must be used|considered-not-used, got $status";; esac
  # license
  lurl=$(printf '%s' "$d" | jq -r '.license.url // ""'); lver=$(printf '%s' "$d" | jq -r '.license.verified_on // ""')
  lname=$(printf '%s' "$d" | jq -r '.license.name // ""')
  if [[ "$lurl" =~ ^https:// && "$lver" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ && -n "$lname" ]]; then pass "$id: license name, URL and verification date recorded"; else fail "$id: license.name/url/verified_on incomplete"; fi
  # snapshot
  sid=$(printf '%s' "$d" | jq -r '.snapshot.id // ""'); sret=$(printf '%s' "$d" | jq -r '.snapshot.retrieved_on // ""')
  if [[ "$sid" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ && "$sret" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]; then pass "$id: concrete snapshot $sid (retrieved $sret)"; else fail "$id: snapshot.id/retrieved_on must be YYYY-MM-DD, got '$sid' / '$sret'"; fi
  if printf '%s' "$d" | jq -e '[.snapshot | .. | strings] | any(test("\\b(latest|floating|current|head)\\b"; "i"))' >/dev/null 2>&1; then
    if printf '%s' "$d" | jq -e '.snapshot.floating_allowed == true' >/dev/null; then :; else fail "$id: snapshot mentions latest/floating/current/head"; fi
  fi
  # s3 prefix
  s3=$(printf '%s' "$d" | jq -r '.s3_prefix // ""')
  if [[ "$s3" == *'${SCHOLARCHAIN_RAW_BUCKET}/raw/'* && "$s3" != *s3://* && "$s3" == *"$sid"* ]]; then pass "$id: s3_prefix uses placeholder and snapshot"; else fail "$id: s3_prefix must be \${SCHOLARCHAIN_RAW_BUCKET}/raw/<id>/<snapshot>/ (no real bucket): $s3"; fi
  # schema pointer (only for used datasets)
  sch=$(printf '%s' "$d" | jq -r '.schema // ""')
  if [[ "$status" == used ]]; then
    if [[ -s "$DS/${sch#datasets/}" ]]; then pass "$id: schema file $sch exists"; else fail "$id: schema file missing: $sch"; fi
  fi
done

# Sample files
total=0
declare -a LISTED=()
while IFS=$'\t' read -r id path sha bytes; do
  f="$DS/${path#datasets/}"
  LISTED+=("$f")
  if [[ ! -f "$f" ]]; then fail "$id: sample file missing: $path"; continue; fi
  actual=$(shasum -a 256 "$f" | awk '{print $1}'); asz=$(wc -c < "$f" | tr -d ' ')
  if [[ "$actual" == "$sha" ]]; then pass "$id: sha256 matches $path"; else fail "$id: sha256 mismatch $path (manifest $sha, actual $actual)"; fi
  if [[ "$asz" == "$bytes" ]]; then :; else fail "$id: byte size mismatch $path (manifest $bytes, actual $asz)"; fi
  if (( asz > MAX_FILE )); then fail "$id: $path exceeds max_file_sample_bytes ($asz > $MAX_FILE)"; fi
  total=$((total + asz))
done < <(printf '%s' "$J" | jq -r '.datasets[] | .id as $id | (.samples // [])[] | [$id, .path, .sha256, (.bytes|tostring)] | @tsv')
if (( total <= MAX_TOTAL )); then pass "total sample bytes $total <= $MAX_TOTAL"; else fail "total sample bytes $total > $MAX_TOTAL"; fi

# Versioned sample sets (Phase 14): datasets/samples/sets/<id>/, each with its own limits. Their files
# count only against the set's limits (not the original limits above) but join every later check
# (unlisted files, checksums.sha256, JSON lines).
DS_IDS=$(printf '%s' "$J" | jq -c '[.datasets[].id]')
while IFS= read -r sj; do
  sid=$(printf '%s' "$sj" | jq -r '.id // ""'); ssnap=$(printf '%s' "$sj" | jq -r '.snapshot_id // ""')
  sroot=$(printf '%s' "$sj" | jq -r '.root // ""')
  smf=$(printf '%s' "$sj" | jq -r '.limits.max_file_bytes // 0'); smt=$(printf '%s' "$sj" | jq -r '.limits.max_total_bytes // 0')
  smr=$(printf '%s' "$sj" | jq -r '.limits.max_input_records // 0'); smrb=$(printf '%s' "$sj" | jq -r '.limits.max_record_bytes // 0')
  if [[ ! "$sid" =~ ^[a-z0-9][a-z0-9.-]{0,63}$ || "$sroot" != "datasets/samples/sets/$sid" ]]; then fail "sample set '$sid': id or root invalid (root must be datasets/samples/sets/<id>)"; continue; fi
  if [[ "$ssnap" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]; then pass "set $sid: concrete snapshot $ssnap"; else fail "set $sid: snapshot_id must be YYYY-MM-DD"; fi
  if (( smf > 0 && smt > 0 && smr > 0 && smrb > 0 )); then pass "set $sid: limits recorded (file $smf, total $smt, input records $smr, record bytes $smrb)"; else fail "set $sid: limits.max_file_bytes/max_total_bytes/max_input_records/max_record_bytes missing"; fi
  for k in license_status provenance; do
    if printf '%s' "$sj" | jq -e --arg k "$k" '.[$k] != null and .[$k] != "" and .[$k] != {}' >/dev/null; then :; else fail "set $sid: $k missing"; fi
  done
  stotal=0; sinrec=0; declare -a SLIST=()
  while IFS=$'\t' read -r dsid path sha bytes recs pin; do
    f="$DS/${path#datasets/}"; LISTED+=("$f"); SLIST+=("$f")
    case "$path" in "$sroot"/*) ;; *) fail "set $sid: $path is outside $sroot";; esac
    if ! printf '%s' "$DS_IDS" | jq -e --arg d "$dsid" 'index($d) != null' >/dev/null; then fail "set $sid: $path names unknown dataset '$dsid'"; fi
    if [[ ! -f "$f" ]]; then fail "set $sid: file missing: $path"; continue; fi
    actual=$(shasum -a 256 "$f" | awk '{print $1}'); asz=$(wc -c < "$f" | tr -d ' ')
    if [[ "$actual" == "$sha" && "$asz" == "$bytes" ]]; then pass "set $sid: sha256 and size match $path ($asz bytes)"; else fail "set $sid: sha256/size mismatch $path (manifest $sha/$bytes, actual $actual/$asz)"; fi
    if (( asz > smf )); then fail "set $sid: $path exceeds max_file_bytes ($asz > $smf)"; fi
    stotal=$((stotal + asz))
    if [[ "$recs" != null ]]; then
      case "$f" in
        *.xml) n=$(grep -c '^<article\|^<inproceedings' "$f" || true)
               lr=$(awk '/^<(article|inproceedings) /{b=0} {b+=length($0)+1} /^<\/(article|inproceedings)>/{if(b>m)m=b} END{print m+0}' "$f");;
        *) n=$(wc -l < "$f" | tr -d ' '); lr=$(awk '{if(length($0)+1>m)m=length($0)+1} END{print m+0}' "$f");;
      esac
      if [[ "$n" == "$recs" ]]; then pass "set $sid: $path holds $n records (manifest $recs)"; else fail "set $sid: $path holds $n records, manifest says $recs"; fi
      if (( lr <= smrb )); then pass "set $sid: largest record in $path is $lr bytes (<= $smrb)"; else fail "set $sid: a record in $path is $lr bytes (> $smrb)"; fi
      if [[ "$pin" == true ]]; then sinrec=$((sinrec + n)); fi
    fi
  done < <(printf '%s' "$sj" | jq -r '.files[] | [.dataset, .path, .sha256, (.bytes|tostring), (.records|tostring), ((.pipeline_input // false)|tostring)] | @tsv')
  if (( stotal <= smt )); then pass "set $sid: total bytes $stotal <= $smt"; else fail "set $sid: total bytes $stotal > $smt"; fi
  if (( sinrec <= smr )); then pass "set $sid: pipeline input records $sinrec <= $smr"; else fail "set $sid: pipeline input records $sinrec > $smr"; fi
  while IFS= read -r f; do
    found=0; for l in "${SLIST[@]}"; do [[ "$l" == "$f" ]] && found=1; done
    if (( found == 0 )); then fail "set $sid: unlisted file ${f#$DS/}"; fi
  done < <(find "$DS/${sroot#datasets/}" -type f ! -name '.DS_Store' 2>/dev/null | sort)
  SX="$DS/${sroot#datasets/}/dblp/dblp-sample.xml"
  if [[ -s "$SX" ]] && command -v xmllint >/dev/null 2>&1; then
    if (cd "$(dirname "$SX")" && xmllint --noout --loaddtd dblp-sample.xml >/dev/null 2>&1); then pass "set $sid: dblp-sample.xml is well-formed"; else fail "set $sid: dblp-sample.xml is not well-formed"; fi
  fi
  SO="$DS/${sroot#datasets/}/orcid/orcid-ids.txt"
  if [[ -s "$SO" ]]; then
    bad=$(LC_ALL=C grep -Evc '^[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]$' "$SO" || true)
    if [[ "$bad" == 0 ]] && LC_ALL=C sort -cu "$SO" 2>/dev/null; then pass "set $sid: orcid-ids.txt well-formed, sorted, unique"; else fail "set $sid: orcid-ids.txt malformed, unsorted or duplicated"; fi
  fi
  SD="$DS/${sroot#datasets/}"
  if [[ -s "$SD/crossref/works.jsonl" && -s "$SD/dblp/dblp-sample.xml" ]]; then
    ndup=$(jq -r '.DOI | ascii_downcase' "$SD/crossref/works.jsonl" | sort | uniq -d | wc -l | tr -d ' ')
    if [[ "$ndup" == 0 ]]; then pass "set $sid: Crossref DOIs unique"; else fail "set $sid: $ndup duplicated Crossref DOIs"; fi
  fi
  if [[ -s "$SD/openalex/works.jsonl" ]]; then
    ndup=$( { jq -r '.id' "$SD/openalex/works.jsonl"; jq -r '.id' "$SD/openalex/authors.jsonl" 2>/dev/null; } | sort | uniq -d | wc -l | tr -d ' ')
    if [[ "$ndup" == 0 ]]; then pass "set $sid: OpenAlex work and author ids unique"; else fail "set $sid: $ndup duplicated OpenAlex ids"; fi
  fi
  if [[ -s "$SX" ]]; then
    ndup=$(grep -o '^<[a-z]* [^>]*key="[^"]*"' "$SX" | sed 's/.*key="//' | sort | uniq -d | wc -l | tr -d ' ')
    if [[ "$ndup" == 0 ]]; then pass "set $sid: DBLP keys unique"; else fail "set $sid: $ndup duplicated DBLP keys"; fi
  fi
  unset SLIST
done < <(printf '%s' "$J" | jq -c '(.sample_sets // [])[]')

# No unlisted files under samples/
while IFS= read -r f; do
  found=0; for l in "${LISTED[@]}"; do [[ "$l" == "$f" ]] && found=1; done
  if (( found == 0 )); then fail "unlisted sample file: ${f#$DS/}"; fi
done < <(find "$DS/samples" -type f ! -name '.DS_Store' | sort)

# checksums.sha256 agrees (strict: malformed lines, missing or extra entries all fail)
CK="$DS/checksums.sha256"
if [[ -s "$CK" ]]; then
  bad=$(LC_ALL=C grep -Evc '^[0-9a-f]{64}  samples/[^[:space:]]+$' "$CK" || true)
  if [[ "$bad" == 0 ]]; then pass "checksums.sha256: every line is '<64 hex>  samples/<path>'"; else fail "checksums.sha256 has $bad malformed line(s)"; fi
  if (cd "$DS" && shasum -a 256 -c --strict checksums.sha256 >/dev/null 2>&1); then pass "checksums.sha256 verifies (shasum --strict)"; else fail "checksums.sha256 does not verify (shasum --strict)"; fi
  ck_paths=$(LC_ALL=C awk '{print $2}' "$CK" | LC_ALL=C sort)
  fs_paths=$(cd "$DS" && find samples -type f ! -name '.DS_Store' | LC_ALL=C sort)
  man_paths=$(for l in "${LISTED[@]}"; do printf '%s\n' "${l#$DS/}"; done | LC_ALL=C sort)
  if [[ "$ck_paths" == "$fs_paths" ]]; then pass "checksums.sha256 paths equal the sample files on disk"; else fail "checksums.sha256 paths differ from sample files on disk (missing or extra entries)"; fi
  if [[ "$ck_paths" == "$man_paths" ]]; then pass "checksums.sha256 paths equal the manifest sample list"; else fail "checksums.sha256 paths differ from the manifest sample list"; fi
else fail "datasets/checksums.sha256 missing"; fi

# Content sanity
for f in "${LISTED[@]}"; do
  case "$f" in
    *.jsonl)
      if [[ ! -s "$f" ]]; then continue; fi
      if jq -c . "$f" >/dev/null 2>&1; then pass "valid JSON lines: ${f#$DS/} ($(wc -l < "$f" | tr -d ' ') records)"; else fail "invalid JSON in ${f#$DS/}"; fi;;
  esac
done
X="$DS/samples/dblp/dblp-sample.xml"
if [[ -s "$X" ]] && command -v xmllint >/dev/null 2>&1; then
  if (cd "$DS/samples/dblp" && xmllint --noout --loaddtd dblp-sample.xml >/dev/null 2>&1); then pass "dblp-sample.xml is well-formed against dblp.dtd entities"; else fail "dblp-sample.xml is not well-formed"; fi
fi
if [[ -s "$X" ]]; then
  nrec=$(grep -c '^<article\|^<inproceedings' "$X" || true)
  maxteam=$(awk '/^<(article|inproceedings) /{n=0} /<author/{n++; if(n>m)m=n} END{print m+0}' "$X")
  if (( nrec >= 200 && nrec <= 500 )); then pass "dblp records in bounds: $nrec"; else fail "dblp record count $nrec outside 200-500"; fi
  if (( maxteam >= 20 )); then pass "largest DBLP author team: $maxteam (>= 20)"; else fail "largest DBLP author team is $maxteam (< 20)"; fi
fi

# ORCID privacy rule (repair-02): no named ORCID records under samples/; iD list sorted, unique, well-formed
OD="$DS/samples/orcid"
if find "$DS/samples" -type f \( -name 'records.jsonl' -o -iname '*orcid-records*' \) | grep -q .; then fail "named ORCID records must not be committed under samples/"; else pass "no named ORCID records under samples/"; fi
if [[ -s "$OD/orcid-ids.txt" ]]; then
  bad=$(LC_ALL=C grep -Evc '^[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]$' "$OD/orcid-ids.txt" || true)
  if [[ "$bad" == 0 ]] && LC_ALL=C sort -cu "$OD/orcid-ids.txt" 2>/dev/null; then pass "orcid-ids.txt: well-formed, sorted, unique ($(wc -l < "$OD/orcid-ids.txt" | tr -d ' ') iDs)"; else fail "orcid-ids.txt malformed, unsorted or duplicated"; fi
  if [[ -s "$OD/fetch-log.tsv" ]] && [[ "$(LC_ALL=C awk -F'\t' 'NF!=2 || $2 !~ /^[0-9]{3}$/{n++} END{print n+0}' "$OD/fetch-log.tsv")" == 0 ]]; then pass "orcid fetch-log.tsv has only iD and HTTP status"; else fail "orcid fetch-log.tsv has columns beyond iD and status"; fi
else fail "samples/orcid/orcid-ids.txt missing"; fi

# Fixtures: validated separately, never counted in real totals (not in datasets[], not in checksums.sha256)
nfx=$(printf '%s' "$J" | jq '(.fixtures // []) | length')
if (( nfx >= 1 )); then pass "fixtures section present ($nfx, synthetic, excluded from real totals)"; else fail "fixtures section missing"; fi
declare -a FXLISTED=()
while IFS=$'\t' read -r fid fpath fsha fbytes frecs fsyn fminteam; do
  f="$DS/${fpath#datasets/}"; FXLISTED+=("$f")
  if [[ "$fsyn" != true ]]; then fail "fixture $fid: synthetic must be true"; fi
  case "$fpath" in datasets/fixtures/*) ;; *) fail "fixture $fid: path must be under datasets/fixtures/";; esac
  if [[ ! -f "$f" ]]; then fail "fixture $fid: file missing: $fpath"; continue; fi
  if [[ "$(shasum -a 256 "$f" | awk '{print $1}')" == "$fsha" && "$(wc -c < "$f" | tr -d ' ')" == "$fbytes" ]]; then pass "fixture $fid: sha256 and size match"; else fail "fixture $fid: sha256 or size mismatch"; fi
  if grep -q 'SYNTHETIC' "$f" && grep -q 'SYNTHETIC' "$(dirname "$f")/README.md" 2>/dev/null; then pass "fixture $fid: labelled SYNTHETIC in XML comment and README"; else fail "fixture $fid: SYNTHETIC label missing in XML or README.md"; fi
  nr=$(grep -c '^<article ' "$f" || true)
  if [[ "$nr" == "$frecs" && "$nr" -ge 5 && "$nr" -le 10 ]]; then pass "fixture $fid: $nr article records (5-10)"; else fail "fixture $fid: record count $nr (manifest $frecs, bounds 5-10)"; fi
  team=$(awk '/^<article /{n=0} /<author/{n++; if(n>m)m=n} END{print m+0}' "$f")
  if (( team >= fminteam )); then pass "fixture $fid: largest author team $team (>= $fminteam)"; else fail "fixture $fid: largest team $team < $fminteam"; fi
  if [[ "$(grep -c 'key="synthetic/' "$f")" == "$nr" ]] && ! grep -o 'https://doi.org/[^<]*' "$f" | grep -qv '^https://doi.org/10\.5555/synthetic\.'; then pass "fixture $fid: keys synthetic/*, DOIs 10.5555/synthetic.*"; else fail "fixture $fid: key or DOI outside the synthetic namespace"; fi
  if command -v xmllint >/dev/null 2>&1; then
    if (cd "$(dirname "$f")" && xmllint --noout --valid "$(basename "$f")" >/dev/null 2>&1); then pass "fixture $fid: valid against dblp.dtd"; else fail "fixture $fid: xmllint --valid failed"; fi
  fi
  if grep -q "fixtures/" "$CK" 2>/dev/null; then fail "fixture $fid: must not be listed in checksums.sha256"; fi
done < <(printf '%s' "$J" | jq -r '(.fixtures // [])[] | [.id, .path, .sha256, (.bytes|tostring), (.records|tostring), (.synthetic|tostring), (.min_largest_team // 0|tostring)] | @tsv')
while IFS= read -r f; do
  found=0; for l in "${FXLISTED[@]:-}"; do [[ "$l" == "$f" ]] && found=1; done
  case "$f" in */README.md) found=1;; esac
  if (( found == 0 )); then fail "unlisted fixture file: ${f#$DS/}"; fi
done < <(find "$DS/fixtures" -type f ! -name '.DS_Store' 2>/dev/null | sort)

# At least DBLP + 3 used datasets
nused=$(printf '%s' "$J" | jq '[.datasets[] | select(.status=="used")] | length')
if (( nused >= 4 )); then pass "$nused datasets used (DBLP + >= 3)"; else fail "only $nused datasets used"; fi
if printf '%s' "$J" | jq -e '[.datasets[] | select(.id=="dblp" and .status=="used")] | length == 1' >/dev/null; then pass "DBLP present and used"; else fail "DBLP missing"; fi

echo
if (( FAILS == 0 )); then echo "RESULT: PASS"; exit 0; else echo "RESULT: FAIL ($FAILS failures)"; exit 1; fi
