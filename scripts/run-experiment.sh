#!/usr/bin/env bash
# Manifest-driven experiment runner. Executes only an approved manifest: the manifest must say
# "approved": true, name the same environment as --env, and its SHA-256 must equal the
# independently recorded --approved-sha256. The runner it names must be a committed script under
# load-tests/ or experiments/runners/, and runs in a clean environment under a hard timeout of
# maxDurationSeconds; the runner itself must enforce maxRequests and maxConcurrency.
#
# Manifest (JSON, experiments/manifests/<id>.json, owned by experiment-engineer):
#   {"schemaVersion": 1, "id": "<[a-z0-9-]{1,48}>", "approved": true,
#    "environment": "local|emulator|course", "runner": "load-tests/<name>.sh",
#    "limits": {"maxDurationSeconds": 1-3600, "maxRequests": 1-100000, "maxConcurrency": 1-16,
#               "maxCostUsd": 0-25 (required above 0 for course)},
#    "metrics": ["<metric or log location>", ...],
#    "parameters": {"<KEY>": "<string>", ...}}
#
# Output: experiments/results/<id>/<run-id>/raw/ (written by the runner, then made read-only),
# SHA256SUMS over the raw files, and run-record.json with the commit SHA, limits, start and end
# times, Region and metric locations. Each run gets a new directory; nothing is overwritten.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/run-experiment.sh --env local|emulator|course --manifest experiments/manifests/ID.json
                                 --approved-sha256 HEX [--endpoint-url URL]

  --endpoint-url  emulator AWS endpoint (loopback; required for emulator, refused otherwise)

Environment (names only): course needs AWS_PROFILE or other short-lived course credentials and
SCHOLARCHAIN_BUDGET_NAME. The runner gets a clean environment: PATH, HOME, TMPDIR, LC_ALL, the
SCHOLARCHAIN_EXPERIMENT_* variables and the (isolated, or for course the operator's) AWS_*
variables. Only maxDurationSeconds is enforced by this script; the runner must enforce
maxRequests and maxConcurrency (passed as SCHOLARCHAIN_EXPERIMENT_MAX_REQUESTS/_CONCURRENCY).
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "local emulator course" "manifest approved-sha256 endpoint-url" "" "$@"
[[ $SC_ENV == emulator ]] || sc_forbid endpoint-url
sc_prepare_env "$(sc_opt endpoint-url "")"
need jq shasum git timeout od
sc_tmpdir

manifest_rel=$(sc_opt manifest)
[[ $manifest_rel =~ ^experiments/manifests/[a-z0-9-]{1,48}\.json$ ]] ||
  refuse "$EX_USAGE" manifest-path "the manifest must be experiments/manifests/<id>.json (repository-relative)"
manifest="$SC_ROOT/$manifest_rel"
[[ -f $manifest && ! -L $manifest ]] || refuse "$EX_USAGE" manifest-missing "manifest not found"
approved_plan "$manifest" "$(sc_opt approved-sha256)"
revision=$(sc_clean_revision)
sc_git ls-files --error-unmatch -- "$manifest_rel" >/dev/null 2>&1 || refuse "$EX_APPROVAL" manifest-untracked "the manifest must be committed"

jq -e --arg env "$SC_ENV" '
  .schemaVersion == 1 and (.id | type == "string" and test("^[a-z0-9-]{1,48}$")) and .approved == true and
  .environment == $env and (.runner | type == "string" and test("^(load-tests|experiments/runners)/[A-Za-z0-9._-]{1,64}\\.sh$")) and
  (.limits.maxDurationSeconds | type == "number" and . >= 1 and . <= 3600 and . == floor) and
  (.limits.maxRequests | type == "number" and . >= 1 and . <= 100000 and . == floor) and
  (.limits.maxConcurrency | type == "number" and . >= 1 and . <= 16 and . == floor) and
  (.limits.maxCostUsd | type == "number" and . >= 0 and . <= 25) and
  ((.metrics // []) | type == "array" and all(type == "string" and length <= 256)) and
  ((.parameters // {}) | type == "object" and (keys | all(test("^[A-Z][A-Z0-9_]{0,31}$"))) and
    ([.[]] | all(type == "string" and length <= 512 and (test("[[:cntrl:]]") | not))))
' "$manifest" >/dev/null || refuse "$EX_APPROVAL" manifest-invalid "the manifest is not an approved manifest for --env $SC_ENV (see the schema in this script)"
[[ $(jq -r '.id' "$manifest") == "$(basename "$manifest_rel" .json)" ]] || refuse "$EX_APPROVAL" manifest-id "the manifest id must equal its file name"

id=$(jq -er '.id' "$manifest")
runner_rel=$(jq -er '.runner' "$manifest")
runner="$SC_ROOT/$runner_rel"
[[ -f $runner && ! -L $runner ]] || refuse "$EX_APPROVAL" runner-missing "the runner is not a regular file"
sc_git ls-files --error-unmatch -- "$runner_rel" >/dev/null 2>&1 || refuse "$EX_APPROVAL" runner-untracked "the runner must be committed"
max_seconds=$(jq -er '.limits.maxDurationSeconds' "$manifest")
max_requests=$(jq -er '.limits.maxRequests' "$manifest")
max_concurrency=$(jq -er '.limits.maxConcurrency' "$manifest")
max_cost=$(jq -er '.limits.maxCostUsd' "$manifest")

if [[ $SC_ENV == course ]]; then
  need terraform aws
  match_account
  awk -v m="$max_cost" 'BEGIN { exit !(m > 0) }' || refuse "$EX_APPROVAL" cost-bound "course manifests must declare maxCostUsd above 0"
  sc_spend_gate "$max_cost"
  metrics_default='["CloudWatch namespace ScholarChain/course (us-east-1)","CloudWatch log groups /scholarchain/course/ecs/{query,jobs,read}","CloudWatch AWS/ApiGateway and AWS/ECS for the course stack"]'
elif [[ $SC_ENV == emulator ]]; then
  need aws
  sc_emulator_identity
  metrics_default='["emulator endpoint '"$SC_ENDPOINT"' (local only)"]'
else
  metrics_default='["local runner output only"]'
fi

run_id="$(sc_stamp)-$(sc_nonce)"
run_dir="$SC_ROOT/experiments/results/$id/$run_id"
[[ ! -e $run_dir ]] || fail "$EX_FAILED" run-exists "run directory already exists"
mkdir -p -- "$run_dir/raw"
started=$(sc_utc)
step "experiment-start id=$id run=$run_id limit_seconds=$max_seconds"

# Runner environment (env -i): PATH, HOME, TMPDIR, LC_ALL, the SCHOLARCHAIN_EXPERIMENT_*
# variables below, and the AWS_* variables present after sc_prepare_env. For local and emulator
# those are only the isolated dummy values and loopback endpoint; for course they are the
# operator's own course credential settings (AWS_PROFILE, keys or session token, config files),
# which a course experiment needs to reach the course stack. Nothing else is inherited.
# Only maxDurationSeconds is enforced here (hard timeout); maxRequests and maxConcurrency are
# passed to the runner, which must enforce them.
params=()
while IFS=$'\t' read -r key value; do
  [[ -n $key ]] && params+=("SCHOLARCHAIN_EXPERIMENT_PARAM_$key=$value")
done < <(jq -r '(.parameters // {}) | to_entries[] | [.key, .value] | @tsv' "$manifest")
for v in $(compgen -e); do
  case $v in AWS_*) params+=("$v=${!v}") ;; esac
done
status=0
env -i PATH="$PATH" HOME="${HOME:-/nonexistent}" TMPDIR="${TMPDIR:-/tmp}" LC_ALL=C \
  SCHOLARCHAIN_EXPERIMENT_ID="$id" SCHOLARCHAIN_EXPERIMENT_RUN_ID="$run_id" \
  SCHOLARCHAIN_EXPERIMENT_ENV="$SC_ENV" SCHOLARCHAIN_EXPERIMENT_OUTPUT_DIR="$run_dir/raw" \
  SCHOLARCHAIN_EXPERIMENT_MAX_REQUESTS="$max_requests" SCHOLARCHAIN_EXPERIMENT_MAX_CONCURRENCY="$max_concurrency" \
  SCHOLARCHAIN_EXPERIMENT_MAX_SECONDS="$max_seconds" SCHOLARCHAIN_EXPERIMENT_REGION="$SC_REGION" \
  ${params[@]+"${params[@]}"} \
  timeout -k 10 "$max_seconds" bash "$runner" </dev/null >"$run_dir/runner.log" 2>&1 || status=$?
ended=$(sc_utc)
outcome=succeeded
((status == 0)) || outcome=failed
((status != 124 && status != 137)) || outcome=timed-out

# Freeze the raw results: checksum list, then read-only.
(cd -- "$run_dir" && find raw -type f -print | LC_ALL=C sort | while IFS= read -r f; do shasum -a 256 -- "$f"; done) >"$run_dir/SHA256SUMS"
find "$run_dir/raw" -type f -exec chmod a-w {} +
jq -n --arg id "$id" --arg run "$run_id" --arg env "$SC_ENV" --arg rev "$revision" --arg m "$manifest_rel" \
  --arg msha "$(sha256 "$manifest")" --arg runner "$runner_rel" --arg rsha "$(sha256 "$runner")" \
  --arg start "$started" --arg end "$ended" --arg region "$SC_REGION" --arg outcome "$outcome" --arg status "$status" \
  --argjson limits "$(jq -c '.limits' "$manifest")" --argjson declared "$(jq -c '.metrics // []' "$manifest")" \
  --argjson defaults "$metrics_default" --arg sums "$(sha256 "$run_dir/SHA256SUMS")" \
  '{schemaVersion: 1, kind: "experiment-run", experimentId: $id, runId: $run, environment: $env,
    commitSha: $rev, manifest: $m, manifestSha256: $msha, runner: $runner, runnerSha256: $rsha,
    startedAt: $start, endedAt: $end, region: $region, limits: $limits, outcome: $outcome,
    exitStatus: ($status | tonumber), metricLocations: ($declared + $defaults),
    rawResults: "raw/", rawChecksums: "SHA256SUMS", rawChecksumsSha256: $sums}' >"$run_dir/run-record.json"
chmod a-w "$run_dir/run-record.json" "$run_dir/SHA256SUMS" "$run_dir/runner.log"
step "experiment-recorded dir=${run_dir#"$SC_ROOT"/} outcome=$outcome"
case $outcome in
  succeeded) done_ok "id=$id run=$run_id" ;;
  timed-out) fail "$EX_TIMEOUT" runner-timeout "the runner exceeded ${max_seconds}s; partial raw results were frozen" ;;
  *) fail "$EX_FAILED" runner-failed "the runner exited $status; raw results were frozen" ;;
esac
