#!/usr/bin/env bash
# Bounded smoke test of the ScholarChain REST services (routes in modules/services HttpService).
#
# Checks, in order: liveness and readiness; authentication (missing and invalid bearer tokens are
# rejected with 401); authorization (a token without Submit gets 403 on POST /v1/query); a real
# bounded synchronous collaboration query with claims; evidence retrieval for a returned claim;
# idempotency (the same Idempotency-Key and body return the same job, a different body with that
# key is a 409 conflict, so no duplicate is created); the asynchronous lifecycle (submit, poll the
# job to a terminal state within a bound, fetch the result); and an expected error path
# (a malformed job id is a 400 INVALID_REQUEST with a trace id).
#
# local and emulator target the three role processes on loopback (default ports 8080, 8081,
# 8082); course targets the API Gateway stage URL (https://<id>.execute-api.us-east-1.amazonaws.com/v1).
# Every request has connect and total timeouts; the whole run is bounded by the poll limit.
#
# Record: one new file under reports/deployments/<env>/, created with '>' under set -C.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/smoke-test.sh --env local|emulator [--query-url URL] [--jobs-url URL] [--read-url URL]
                             [--endpoint-url URL] [--question TEXT] [--poll-seconds N]
       scripts/smoke-test.sh --env course --base-url https://<id>.execute-api.us-east-1.amazonaws.com/v1
                             [--question TEXT] [--poll-seconds N]

  --query-url/--jobs-url/--read-url  loopback origins of the three roles
                                     (defaults http://127.0.0.1:8080, :8081, :8082)
  --endpoint-url                     emulator AWS endpoint (loopback; required for emulator)
  --question                         bounded collaboration question (default: the fixture question)
  --poll-seconds                     asynchronous lifecycle bound, 5-120 (default 60)

Environment (names only, values are never printed):
  SCHOLARCHAIN_SMOKE_TOKEN           bearer token with Submit, Jobs and Read rights
  SCHOLARCHAIN_SMOKE_READONLY_TOKEN  bearer token with Read only (no Submit), for the 403 check
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "local emulator course" "base-url query-url jobs-url read-url endpoint-url question poll-seconds" "" "$@"
if [[ $SC_ENV == course ]]; then
  sc_forbid query-url jobs-url read-url endpoint-url
  base=$(sc_opt base-url)
  [[ $base =~ ^https://([a-z0-9]{10})\.execute-api\.us-east-1\.amazonaws\.com/v1$ ]] ||
    refuse "$EX_USAGE" base-url "course needs the API Gateway stage URL https://<id>.execute-api.us-east-1.amazonaws.com/v1"
  origin=${base%/v1}
  query_origin=$origin jobs_origin=$origin read_origin=$origin health_prefix=/v1
  proto='=https'
  sc_prepare_env
else
  sc_forbid base-url
  query_origin=$(sc_opt query-url http://127.0.0.1:8080)
  jobs_origin=$(sc_opt jobs-url http://127.0.0.1:8081)
  read_origin=$(sc_opt read-url http://127.0.0.1:8082)
  for url in "$query_origin" "$jobs_origin" "$read_origin"; do
    sc_is_loopback_url "$url" && [[ $url =~ ^https?://[^/]+$ ]] ||
      refuse "$EX_ENV" endpoint-not-loopback "$SC_ENV service URLs must be loopback origins without a path"
  done
  health_prefix=""
  proto='=http,https'
  sc_prepare_env "$(sc_opt endpoint-url "")"
  [[ $SC_ENV != emulator ]] || sc_emulator_identity
fi
poll=$(sc_opt poll-seconds 60)
[[ $poll =~ ^[0-9]{1,3}$ ]] && ((poll >= 5 && poll <= 120)) || refuse "$EX_USAGE" poll-bound "--poll-seconds must be 5-120"
question=$(sc_opt question 'Focus on direct collaborators between "Ada Fixture" and "Ben Fixture"')
((${#question} >= 1 && ${#question} <= 1500)) || refuse "$EX_USAGE" question-bound "the question must be 1-1500 characters"
need curl jq shasum git timeout od
sc_tmpdir

token_ok='^[A-Za-z0-9._~-]{32,256}$'
[[ ${SCHOLARCHAIN_SMOKE_TOKEN-} =~ $token_ok ]] || refuse "$EX_USAGE" token-missing "set SCHOLARCHAIN_SMOKE_TOKEN (32-256 URL-safe characters)"
[[ ${SCHOLARCHAIN_SMOKE_READONLY_TOKEN-} =~ $token_ok ]] || refuse "$EX_USAGE" token-missing "set SCHOLARCHAIN_SMOKE_READONLY_TOKEN"
[[ $SCHOLARCHAIN_SMOKE_TOKEN != "$SCHOLARCHAIN_SMOKE_READONLY_TOKEN" ]] || refuse "$EX_USAGE" token-reuse "the two smoke tokens must differ"
# Header files keep tokens off the process list. A random, unregistered token tests rejection.
printf 'Authorization: Bearer %s\n' "$SCHOLARCHAIN_SMOKE_TOKEN" >"$SC_TMP/auth-full"
printf 'Authorization: Bearer %s\n' "$SCHOLARCHAIN_SMOKE_READONLY_TOKEN" >"$SC_TMP/auth-read"
printf 'Authorization: Bearer smoke-invalid-%s%s\n' "$(sc_nonce)" "$(sc_nonce)" >"$SC_TMP/auth-invalid"
: >"$SC_TMP/auth-none"
unset SCHOLARCHAIN_SMOKE_TOKEN SCHOLARCHAIN_SMOKE_READONLY_TOKEN

revision=$(sc_revision_or_dirty)
results="$SC_TMP/results.jsonl"
: >"$results"
n=0
# req NAME AUTH METHOD URL [BODY_FILE [EXTRA_HEADER...]] -> sets code, body file $SC_TMP/body-<n>
req() {
  local name=$1 auth=$2 method=$3 url=$4 data=${5-} extra
  local -a cmd
  n=$((n + 1))
  body="$SC_TMP/body-$n"
  cmd=(curl -q --silent --show-error --noproxy '*' --proto "$proto" --connect-timeout 5 --max-time 30
    -o "$body" -w '%{http_code}' -X "$method" -H "@$SC_TMP/auth-$auth" -H 'Accept: application/json')
  if [[ -n $data ]]; then
    cmd+=(-H 'Content-Type: application/json' --data-binary "@$data")
  fi
  if (($# > 5)); then
    shift 5
    for extra in "$@"; do cmd+=(-H "$extra"); done
  fi
  code=$("${cmd[@]}" "$url") || fail "$EX_UNAVAILABLE" request-failed "$name: $method request did not complete"
  jq -cn --arg name "$name" --arg method "$method" --arg path "${url#*://*/}" --arg code "$code" \
    '{check: $name, method: $method, path: ("/" + $path), status: ($code | tonumber)}' >>"$results"
}
expect() { # expect NAME CODE [JQ_PREDICATE]
  local name=$1 want=$2 predicate=${3-}
  [[ $code == "$want" ]] || fail "$EX_FAILED" "check-$name" "expected HTTP $want, got $code"
  if [[ -n $predicate ]]; then
    jq -e "$predicate" "$body" >/dev/null 2>&1 || fail "$EX_FAILED" "check-$name" "response body failed: $predicate"
  fi
  pass "$name status=$code"
}
link() { # root-relative link -> absolute URL on the given origin
  [[ $2 =~ ^/v1/[A-Za-z0-9._:/-]{1,600}$ ]] || fail "$EX_FAILED" link-malformed "unexpected link form"
  printf '%s%s\n' "$1" "$2"
}

step "health env=$SC_ENV"
if [[ $SC_ENV == course ]]; then
  origins=("$query_origin")
else
  origins=("$query_origin" "$jobs_origin" "$read_origin")
fi
for o in "${origins[@]}"; do
  req healthz none GET "$o$health_prefix/healthz"
  expect healthz 200 '.status == "live"'
  ready=0
  for ((attempt = 1; attempt <= 6; attempt++)); do
    req readyz none GET "$o$health_prefix/readyz"
    if [[ $code == 200 ]] && jq -e '.status == "ready"' "$body" >/dev/null 2>&1; then
      ready=1
      break
    fi
    sleep 5
  done
  ((ready == 1)) || fail "$EX_FAILED" check-readyz "a role did not become ready within 30s"
  pass "readyz status=200"
done

step "authentication"
jq -cn --arg q "$question" '{question: $q, mode: "synchronous"}' >"$SC_TMP/sync.json"
req auth-missing none POST "$query_origin/v1/query" "$SC_TMP/sync.json"
expect auth-missing 401 '.error == "UNAUTHENTICATED"'
req auth-invalid invalid POST "$query_origin/v1/query" "$SC_TMP/sync.json"
expect auth-invalid 401 '.error == "UNAUTHENTICATED"'
req auth-missing-read none GET "$read_origin/v1/evidence/evidence:v1:$(printf 'a%.0s' {1..64})"
expect auth-missing-read 401

step "authorization"
req authz-forbidden read POST "$query_origin/v1/query" "$SC_TMP/sync.json"
expect authz-forbidden 403 '.error == "FORBIDDEN"'

step "bounded-collaboration-query"
sync_key="smoke-sync-$(sc_nonce)"
req query-sync full POST "$query_origin/v1/query" "$SC_TMP/sync.json" "Idempotency-Key: $sync_key"
expect query-sync 200 '(.claims | type == "array" and length > 0) and (.links.evidence | length > 0) and (.queryId | test("^qry-[0-9a-f]{64}$"))'
query_id=$(jq -er '.queryId' "$body")
claims=$(jq -er '.claims | length' "$body")
evidence_path=$(jq -er '.links.evidence[0]' "$body")

step "evidence-retrieval"
req evidence full GET "$(link "$read_origin" "$evidence_path")"
expect evidence 200 'type == "object" and length > 0'
evidence_sha=$(shasum -a 256 "$body" | cut -d' ' -f1)

step "idempotency-and-async-lifecycle"
async_key="smoke-async-$(sc_nonce)"
jq -cn --arg q "$question" '{question: $q, mode: "asynchronous"}' >"$SC_TMP/async.json"
req async-submit full POST "$query_origin/v1/query" "$SC_TMP/async.json" "Idempotency-Key: $async_key" "Prefer: respond-async"
expect async-submit 202 '(.jobId | test("^job-[0-9a-f]{64}$")) and .mode == "asynchronous"'
job_id=$(jq -er '.jobId' "$body")
req async-replay full POST "$query_origin/v1/query" "$SC_TMP/async.json" "Idempotency-Key: $async_key" "Prefer: respond-async"
[[ $code == 202 || $code == 200 ]] || fail "$EX_FAILED" check-idempotent-replay "expected 202 or 200, got $code"
[[ $(jq -r '.jobId // empty' "$body") == "$job_id" ]] || fail "$EX_FAILED" check-idempotent-replay "the replay created a different job"
pass "idempotent-replay status=$code same_job=true"
jq -cn --arg q "$question (different body)" '{question: $q, mode: "asynchronous"}' >"$SC_TMP/conflict.json"
req idempotency-conflict full POST "$query_origin/v1/query" "$SC_TMP/conflict.json" "Idempotency-Key: $async_key" "Prefer: respond-async"
expect idempotency-conflict 409 '.error == "CONFLICT"'

deadline=$((SECONDS + poll))
state=""
while ((SECONDS < deadline)); do
  req job-status full GET "$jobs_origin/v1/jobs/$job_id"
  expect job-status 200 '.jobId != null' >/dev/null
  state=$(jq -er '.state' "$body")
  case $state in SUCCEEDED | FAILED) break ;; QUEUED | RUNNING) sleep 2 ;; *) fail "$EX_FAILED" job-state "unexpected job state" ;; esac
done
[[ $state == SUCCEEDED ]] || fail "$EX_TIMEOUT" async-lifecycle "job did not succeed within ${poll}s (state=${state:-none})"
pass "async-terminal state=$state"
req job-result full GET "$jobs_origin/v1/jobs/$job_id/result"
expect job-result 200 '(.claims | type == "array" and length > 0) and .mode == "asynchronous"'

step "expected-error-path"
req malformed-job full GET "$jobs_origin/v1/jobs/not-a-job"
expect malformed-job 400 '.error == "INVALID_REQUEST" and (.traceId | type == "string")'

record_dir="$SC_ROOT/reports/deployments/$SC_ENV"
sc_check_record_root "$record_dir"
mkdir -p -- "$record_dir"
record="$record_dir/smoke-$(sc_stamp)-$(sc_nonce).json"
[[ ! -e $record ]] || fail "$EX_FAILED" record-exists "record path already exists"
jq -s --arg env "$SC_ENV" --arg revision "$revision" --arg at "$(sc_utc)" --arg qid "$query_id" --arg job "$job_id" \
  --arg claims "$claims" --arg esha "$evidence_sha" \
  '{schemaVersion: 1, kind: "smoke", environment: $env, sourceRevision: $revision, recordedAt: $at,
    result: "passed", queryId: $qid, jobId: $job, claimCount: ($claims | tonumber), evidenceSha256: $esha, checks: .}' \
  "$results" >"$record"
step "record-created path=${record#"$SC_ROOT"/} sha256=$(sha256 "$record")"
done_ok "env=$SC_ENV checks=$(wc -l <"$results" | tr -d ' ')"
