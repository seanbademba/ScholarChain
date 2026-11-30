#!/usr/bin/env bash
# Non-cloud test matrix for the operator scripts: environment-argument refusals, option parsing,
# endpoint validation, local/emulator credential isolation, emulator identity, course Region and
# endpoint gates, and the course -> Terraform environment mapping.
#
# Every script runs under `env -i` with a stub directory first on PATH, so aws, terraform,
# docker, curl and sbt are stubs: a stub that is reached without a configured answer logs the
# call and exits 97, and every refusal case asserts that no stub was reached. No network, no AWS,
# no build. scripts/cleanup.sh is human-only and is never executed here; its argument contract is
# exercised through the shared parser in scripts/lib.sh instead.
#
# Output: one "ok"/"not ok" line per case and a final "PASS env-matrix" or "FAILED env-matrix".
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)
export LC_ALL=C
work=$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-matrix.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
stubs="$work/bin"
mkdir -- "$stubs"
for tool in aws terraform docker curl sbt; do
  cat >"$stubs/$tool" <<'EOF'
#!/usr/bin/env bash
name=${0##*/}
# A case may route stub calls to a fixture handler written by this matrix (no network).
if [[ -n ${STUB_HANDLER-} ]]; then
  exec bash "$STUB_HANDLER" "$name" "$@"
fi
if [[ $name == aws && -n ${STUB_AWS_ACCOUNT-} && " $* " == *" get-caller-identity "* ]]; then
  printf '%s\n' "$STUB_AWS_ACCOUNT"
  exit 0
fi
if [[ $name == aws && -n ${STUB_AWS_BUDGET-} && " $* " == *" describe-budget "* ]]; then
  cat -- "$STUB_AWS_BUDGET"
  exit 0
fi
printf '%s %s\n' "$name" "$*" >>"$STUB_LOG"
exit 97
EOF
  chmod 700 "$stubs/$tool"
done
# sleep: real unless a case sets STUB_SLEEP_SKIP, so the load-stage polling cases run instantly.
real_sleep=$(command -v sleep)
cat >"$stubs/sleep" <<EOF
#!/usr/bin/env bash
[[ -z \${STUB_SLEEP_SKIP-} ]] || exit 0
exec "$real_sleep" "\$@"
EOF
chmod 700 "$stubs/sleep"
base_path="$stubs:$PATH"

passed=0 failed=0
ok() {
  passed=$((passed + 1))
  printf 'ok %s\n' "$1"
}
not_ok() {
  failed=$((failed + 1))
  printf 'not ok %s: %s\n' "$1" "$2"
}

# run_case NAME EXPECTED_EXIT EXPECTED_REASON SCRIPT [ARGS...]   (extra env via CASE_ENV array)
CASE_ENV=()
CASE_ROOT=$SC_ROOT
run_case() {
  local name=$1 want=$2 reason=$3 script=$4 status=0 log="$work/stub-$((passed + failed)).log"
  shift 4
  : >"$log"
  # Scratch output files are reused per case (>| on purpose; nothing here is a record).
  env -i PATH="$base_path" HOME="$work" TMPDIR="$work" STUB_LOG="$log" ${CASE_ENV[@]+"${CASE_ENV[@]}"} \
    bash "$CASE_ROOT/scripts/$script" "$@" >|"$work/out" 2>|"$work/err" </dev/null || status=$?
  if [[ $status != "$want" ]]; then
    not_ok "$name" "exit $status, expected $want ($(head -c 300 "$work/err"))"
  elif [[ -n $reason ]] && ! grep -q "^REFUSED ${script} reason=${reason} " "$work/err"; then
    not_ok "$name" "missing 'REFUSED $script reason=$reason' ($(head -c 300 "$work/err"))"
  elif ((want != 0)) && [[ -s $log ]]; then
    not_ok "$name" "a refusal reached a stubbed tool: $(head -n 1 "$log")"
  else
    ok "$name"
  fi
  CASE_ENV=()
}

# A value option per script, used for the environment-conflict case.
value_opt() {
  case $1 in
    check.sh) printf 'scope' ;;
    package.sh) printf 'platform' ;;
    plan.sh) printf 'out' ;;
    deploy.sh) printf 'stage' ;;
    smoke-test.sh) printf 'question' ;;
    run-bounded-pipeline.sh) printf 'nonce' ;;
    run-experiment.sh) printf 'manifest' ;;
    archive-evidence.sh) printf 'plan-summary' ;;
    rollback.sh) printf 'mode' ;;
  esac
}
# A supported environment per script, and one it does not support (empty if it supports all).
supported() {
  case $1 in
    check.sh | package.sh) printf 'local' ;;
    smoke-test.sh | run-experiment.sh | run-bounded-pipeline.sh | archive-evidence.sh) printf 'local' ;;
    *) printf 'course' ;;
  esac
}
unsupported() {
  case $1 in
    check.sh | package.sh) printf 'course' ;;
    plan.sh | deploy.sh | rollback.sh) printf 'local' ;;
    run-bounded-pipeline.sh | archive-evidence.sh) printf 'emulator' ;;
    *) printf '' ;;
  esac
}

scripts="check.sh package.sh plan.sh deploy.sh smoke-test.sh run-bounded-pipeline.sh run-experiment.sh archive-evidence.sh rollback.sh"
for s in $scripts; do
  [[ -f $SC_ROOT/scripts/$s ]] || {
    not_ok "$s present" "missing"
    continue
  }
  e=$(supported "$s")
  v=$(value_opt "$s")
  run_case "$s --help" 0 "" "$s" --help
  run_case "$s missing --env" 64 environment-missing "$s"
  run_case "$s --env persistent" 64 environment-not-approved "$s" --env persistent
  run_case "$s --env=persistent" 64 environment-not-approved "$s" --env=persistent
  run_case "$s --env Course" 64 environment-case "$s" --env Course
  run_case "$s --env LOCAL" 64 environment-case "$s" --env LOCAL
  run_case "$s --env prod" 64 environment-unknown "$s" --env prod
  run_case "$s --env repeated same" 64 environment-repeated "$s" --env "$e" --env "$e"
  run_case "$s --env repeated mixed form" 64 environment-repeated "$s" --env "$e" "--env=$e"
  run_case "$s --env empty" 64 environment-empty "$s" --env=
  run_case "$s --env without value" 64 environment-missing-value "$s" --env
  run_case "$s -- before --env" 64 end-of-options "$s" -- --env "$e"
  run_case "$s --env then --" 64 end-of-options "$s" --env "$e" --
  run_case "$s -e" 64 short-option "$s" -e "$e"
  run_case "$s --environment" 64 environment-alias "$s" --environment "$e"
  run_case "$s --environment=" 64 environment-alias "$s" "--environment=$e"
  run_case "$s --env-file" 64 environment-alias "$s" --env-file x --env "$e"
  run_case "$s --envx=" 64 environment-alias "$s" "--envx=$e"
  run_case "$s control character" 64 control-character "$s" --env "$e"$'\n'
  run_case "$s control character in option value" 64 control-character "$s" --env "$e" "--$v" $'a\tb'
  run_case "$s positional" 64 unexpected-argument "$s" --env "$e" stray
  run_case "$s unknown option" 64 unknown-option "$s" --env "$e" --bogus x
  run_case "$s conflicting environment value" 64 environment-conflict "$s" --env "$e" "--$v" persistent
  run_case "$s conflicting environment value (case)" 64 environment-conflict "$s" --env "$e" "--$v=Emulator"
  run_case "$s repeated option" 64 option-repeated "$s" --env "$e" "--$v" a "--$v" b
  u=$(unsupported "$s")
  if [[ -n $u ]]; then
    run_case "$s --env $u unsupported" 64 environment-unsupported "$s" --env "$u"
  fi
done

# ---- endpoint, isolation and identity cases (scripts) -------------------------------------------
run_case "smoke emulator without endpoint" 64 endpoint-required smoke-test.sh --env emulator
run_case "smoke emulator real endpoint" 65 endpoint-not-loopback smoke-test.sh --env emulator --endpoint-url https://sts.amazonaws.com
run_case "smoke emulator userinfo endpoint" 65 endpoint-not-loopback smoke-test.sh --env emulator --endpoint-url http://127.0.0.1@evil.example:4566
run_case "smoke emulator ipv6 endpoint" 65 endpoint-not-loopback smoke-test.sh --env emulator --endpoint-url 'http://[::1]:4566'
run_case "smoke local non-loopback service" 65 endpoint-not-loopback smoke-test.sh --env local --query-url https://abc.example.com
run_case "smoke local URL with path" 65 endpoint-not-loopback smoke-test.sh --env local --read-url http://127.0.0.1:8082/v1
run_case "smoke local base-url refused" 64 option-not-applicable smoke-test.sh --env local --base-url https://abcdefghij.execute-api.us-east-1.amazonaws.com/v1
run_case "smoke course non-gateway URL" 64 base-url smoke-test.sh --env course --base-url https://evil.example.com/v1
run_case "smoke course local URL refused" 64 option-not-applicable smoke-test.sh --env course --query-url http://127.0.0.1:8080
CASE_ENV=(STUB_AWS_ACCOUNT=111122223333)
run_case "smoke emulator real account" 65 real-aws-account smoke-test.sh --env emulator --endpoint-url http://127.0.0.1:4566
CASE_ENV=(STUB_AWS_ACCOUNT=000000000000)
run_case "smoke emulator placeholder account, no tokens" 64 token-missing smoke-test.sh --env emulator --endpoint-url http://localhost:4566
CASE_ENV=(AWS_ENDPOINT_URL=http://127.0.0.1:4566)
run_case "smoke course endpoint override" 65 endpoint-override smoke-test.sh --env course --base-url https://abcdefghij.execute-api.us-east-1.amazonaws.com/v1
CASE_ENV=(AWS_REGION=us-west-2)
run_case "smoke course wrong region" 65 region-mismatch smoke-test.sh --env course --base-url https://abcdefghij.execute-api.us-east-1.amazonaws.com/v1
CASE_ENV=(SCHOLARCHAIN_SMOKE_TOKEN=short SCHOLARCHAIN_SMOKE_READONLY_TOKEN=short)
run_case "smoke local malformed tokens" 64 token-missing smoke-test.sh --env local
run_case "deploy unknown stage" 64 unknown-stage deploy.sh --env course --stage launch
run_case "deploy publish needs manifest" 64 option-required deploy.sh --env course --stage publish
run_case "deploy activation needs authorization" 64 option-required deploy.sh --env course --stage activation-check
run_case "deploy staging forbids authorization" 64 option-not-applicable deploy.sh --env course --stage staging-verify --authorize-activation x
run_case "rollback short revision" 64 target-revision rollback.sh --env course --mode inspect --target-revision abc123
run_case "rollback quiesce forbids target" 64 option-not-applicable rollback.sh --env course --mode quiesce-inspect --target-revision 0000000000000000000000000000000000000000
run_case "pipeline bad nonce" 64 nonce run-bounded-pipeline.sh --env local --nonce Bad_Nonce --created-at 2026-11-27T00:00:00Z
run_case "pipeline course without approval" 66 run-not-approved run-bounded-pipeline.sh --env course --nonce n1 --created-at 2026-11-27T00:00:00Z
run_case "pipeline local refuses approval flag" 64 option-not-applicable run-bounded-pipeline.sh --env local --nonce n1 --created-at 2026-11-27T00:00:00Z --approved-run
# Snapshot load stage (Phase 14): argument and record refusals reach no stub.
load_rec=reports/deployments/course/pipeline-m-fixture-20261127T000000Z-000000000000.json
load_args=(--nonce l1 --created-at 2026-11-28T00:00:00Z)
run_case "load local refused" 64 stage-unsupported run-bounded-pipeline.sh --env local --stage load "${load_args[@]}"
run_case "pipeline unknown stage" 64 stage run-bounded-pipeline.sh --env course --stage unload "${load_args[@]}"
run_case "load without approval" 66 run-not-approved run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --pipeline-record "$load_rec" --max-run-cost-usd 1
run_case "load without cost bound" 64 option-required run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --pipeline-record "$load_rec" --approved-run
run_case "load without pipeline record" 64 option-required run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --approved-run --max-run-cost-usd 1
run_case "load pipeline record traversal" 64 pipeline-record run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --approved-run --max-run-cost-usd 1 --pipeline-record reports/deployments/course/../../../x/pipeline-a-20261127T000000Z-000000000000.json
run_case "load pipeline record outside the repository" 64 pipeline-record run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --approved-run --max-run-cost-usd 1 --pipeline-record /tmp/pipeline-a-20261127T000000Z-000000000000.json
run_case "load pipeline record of another kind" 64 pipeline-record run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --approved-run --max-run-cost-usd 1 --pipeline-record reports/deployments/course/load-a-20261127T000000Z-000000000000.json
run_case "load bad load-steps" 64 load-steps run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --approved-run --max-run-cost-usd 1 --pipeline-record "$load_rec" --load-steps graph,graph
run_case "load refuses --out" 64 option-not-applicable run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --out /tmp/x
run_case "pipeline stage refuses --pipeline-record" 64 option-not-applicable run-bounded-pipeline.sh --env course "${load_args[@]}" --pipeline-record "$load_rec"
run_case "pipeline stage refuses --load-steps" 64 option-not-applicable run-bounded-pipeline.sh --env course "${load_args[@]}" --load-steps graph
run_case "load absent pipeline record" 67 pipeline-record-missing run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --approved-run --max-run-cost-usd 1 --pipeline-record "$load_rec"
# Enrichment inputs (Phase 14, Option A): local takes them as optional files under the DBLP
# bounds; course and load read only the staged keys, so the file options are refused there.
head -c 10000001 /dev/zero >"$work/oversized.jsonl"
printf '{}\n' >"$work/with space.jsonl"
printf '' >"$work/empty.jsonl"
local_args=(--env local --nonce n1 --created-at 2026-11-27T00:00:00Z)
run_case "pipeline local enrichment input missing" 64 input-missing run-bounded-pipeline.sh "${local_args[@]}" --out "$work/out-missing" --crossref "$work/absent.jsonl"
run_case "pipeline local enrichment input oversized" 67 input-bound run-bounded-pipeline.sh "${local_args[@]}" --out "$work/out-big" --openalex-works "$work/oversized.jsonl"
run_case "pipeline local enrichment input empty" 67 input-bound run-bounded-pipeline.sh "${local_args[@]}" --out "$work/out-empty" --orcid-ids "$work/empty.jsonl"
run_case "pipeline local enrichment path with whitespace" 64 path-characters run-bounded-pipeline.sh "${local_args[@]}" --out "$work/out-space" --openalex-authors "$work/with space.jsonl"
[[ ! -e $work/out-missing && ! -e $work/out-big && ! -e $work/out-space ]] &&
  ok "pipeline local input refusals create no output directory" || not_ok "pipeline local input refusals create no output directory" "an --out directory exists"
run_case "pipeline course refuses enrichment file options" 64 option-not-applicable run-bounded-pipeline.sh --env course "${load_args[@]}" --crossref datasets/samples/crossref/works.jsonl
run_case "load refuses enrichment file options" 64 option-not-applicable run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --orcid-ids datasets/samples/orcid/orcid-ids.txt
run_case "experiment manifest traversal" 64 manifest-path run-experiment.sh --env local --manifest ../x.json --approved-sha256 0000000000000000000000000000000000000000000000000000000000000000
run_case "experiment local refuses endpoint" 64 option-not-applicable run-experiment.sh --env local --endpoint-url http://127.0.0.1:4566 --manifest experiments/manifests/x.json --approved-sha256 00
run_case "experiment missing manifest" 64 manifest-missing run-experiment.sh --env local --manifest experiments/manifests/absent-x.json --approved-sha256 0000000000000000000000000000000000000000000000000000000000000000
run_case "archive local refuses cloudwatch" 64 option-not-applicable archive-evidence.sh --env local --cloudwatch-hours 2
run_case "archive malformed plan sha" 66 approval-malformed archive-evidence.sh --env local --plan-summary /dev/null --plan-sha256 xyz
run_case "plan backend inside repository" 64 inside-repository plan.sh --env course --backend-config "$SC_ROOT/README.md" --inputs "$SC_ROOT/README.md" --out "$work/new.tfplan"
run_case "check bad scope" 64 scope check.sh --env local --scope all
run_case "deploy missing --stage (refusal inside a command substitution keeps 64)" 64 option-required deploy.sh --env course
CASE_ENV=(JAVA_TOOL_OPTIONS=-Daws.region=us-west-2)
run_case "local refuses -Daws. in JAVA_TOOL_OPTIONS" 65 java-aws-properties smoke-test.sh --env local
CASE_ENV=("SBT_OPTS=-Xmx2g -Daws.accessKeyId=x")
run_case "local refuses -Daws. in SBT_OPTS" 65 java-aws-properties check.sh --env local --scope static
CASE_ENV=(JAVA_TOOL_OPTIONS=-Daws.region=us-west-2)
run_case "emulator refuses -Daws. in JAVA_TOOL_OPTIONS" 65 java-aws-properties smoke-test.sh --env emulator --endpoint-url http://127.0.0.1:4566
# Dirty tree: a scratch git copy of scripts/ with an untracked file; the refusal happens inside
# revision=$(sc_clean_revision) and must keep exit 67.
mkdir -- "$work/dirty"
cp -R "$SC_ROOT/scripts" "$work/dirty/scripts"
git -C "$work/dirty" init -q
printf 'x\n' >"$work/dirty/untracked.txt"
CASE_ROOT="$work/dirty"
run_case "deploy dirty tree refused (67)" 67 dirty-tree deploy.sh --env course --stage staging-verify --plan /dev/null --plan-sha256 0000000000000000000000000000000000000000000000000000000000000000
CASE_ROOT=$SC_ROOT
run_case "package arm64 needs non-deployable tag" 64 platform-not-deployable package.sh --env local --platform linux/arm64
run_case "package unknown platform" 64 platform package.sh --env local --platform linux/386

# ---- library unit cases ------------------------------------------------------------------------
lib_case() { # NAME EXPECTED_EXIT SNIPPET [ENV...]
  local name=$1 want=$2 snippet=$3 status=0
  shift 3
  env -i PATH="$base_path" HOME="$work" TMPDIR="$work" STUB_LOG="$work/lib-stub.log" "$@" \
    bash -c 'set -Ceuo pipefail; SC_ROOT=$1; source "$SC_ROOT/scripts/lib.sh"; '"$snippet" lib "$SC_ROOT" \
    >|"$work/out" 2>|"$work/err" </dev/null || status=$?
  if [[ $status == "$want" ]]; then ok "$name"; else not_ok "$name" "exit $status, expected $want ($(head -c 300 "$work/err"))"; fi
}
for url in http://localhost http://localhost:4566 https://127.0.0.1:4566/ http://127.1.2.3:8080/v1/x_y-z.~ http://127.255.255.255:65535; do
  lib_case "loopback accepted $url" 0 "if sc_is_loopback_url '$url'; then exit 0; else exit 1; fi"
done
for url in http://localhost.evil.example http://127.0.0.1@evil.example 'http://[::1]:4566' http://127.256.0.1 http://10.0.0.1 \
  http://localhost:0 http://localhost:70000 'http://localhost:4566?x=1' 'http://localhost:4566 @s3.amazonaws.com' \
  https://s3.amazonaws.com ftp://127.0.0.1 http://LOCALHOST 'http://localhost#frag' http://0x7f.0.0.1; do
  lib_case "loopback refused $url" 1 "if sc_is_loopback_url '$url'; then exit 0; else exit 1; fi"
done
isolation_check='SC_ENV=local; sc_prepare_env >/dev/null
  for v in AWS_PROFILE AWS_DEFAULT_PROFILE AWS_SESSION_TOKEN AWS_SECURITY_TOKEN AWS_ROLE_ARN AWS_ROLE_SESSION_NAME \
    AWS_WEB_IDENTITY_TOKEN_FILE AWS_CONTAINER_CREDENTIALS_FULL_URI AWS_CONTAINER_CREDENTIALS_RELATIVE_URI \
    AWS_CONTAINER_AUTHORIZATION_TOKEN AWS_CA_BUNDLE AWS_ENDPOINT_URL_S3 AWS_SDK_LOAD_CONFIG SCHOLARCHAIN_AWS_READONLY_PROFILE; do
    [[ -z ${!v+x} ]] || { echo "still set: $v"; exit 3; }
  done
  [[ $AWS_CONFIG_FILE == /dev/null && $AWS_SHARED_CREDENTIALS_FILE == /dev/null ]] || exit 4
  [[ $AWS_ACCESS_KEY_ID == scholarchainlocaldummy && $AWS_ENDPOINT_URL == http://127.0.0.1:9 ]] || exit 5
  [[ $AWS_REGION == us-east-1 && $AWS_EC2_METADATA_DISABLED == true ]] || exit 6'
lib_case "local isolation scrubs credentials and profiles" 0 "$isolation_check" \
  AWS_PROFILE=prod AWS_DEFAULT_PROFILE=prod AWS_ACCESS_KEY_ID=AKIAFAKEFAKEFAKEFAKE AWS_SECRET_ACCESS_KEY=fake \
  AWS_SESSION_TOKEN=fake AWS_SECURITY_TOKEN=fake AWS_ROLE_ARN=arn:aws:iam::111122223333:role/x AWS_ROLE_SESSION_NAME=x \
  AWS_WEB_IDENTITY_TOKEN_FILE=/x AWS_CONTAINER_CREDENTIALS_FULL_URI=http://169.254.170.2/x \
  AWS_CONTAINER_CREDENTIALS_RELATIVE_URI=/x AWS_CONTAINER_AUTHORIZATION_TOKEN=x AWS_CA_BUNDLE=/x \
  AWS_ENDPOINT_URL_S3=https://s3.amazonaws.com AWS_SDK_LOAD_CONFIG=1 AWS_CONFIG_FILE=/x AWS_SHARED_CREDENTIALS_FILE=/x \
  SCHOLARCHAIN_AWS_READONLY_PROFILE=scholarchain-readonly
lib_case "emulator isolation forces the given loopback endpoint" 0 \
  'SC_ENV=emulator; sc_prepare_env http://localhost:4566 >/dev/null; [[ $AWS_ENDPOINT_URL == http://localhost:4566 && -z ${AWS_PROFILE+x} ]]' AWS_PROFILE=prod
lib_case "emulator placeholder identity accepted" 0 'SC_ENV=emulator; sc_prepare_env http://127.0.0.1:4566 >/dev/null; sc_emulator_identity' STUB_AWS_ACCOUNT=000000000000
lib_case "emulator real identity refused" 65 'SC_ENV=emulator; sc_prepare_env http://127.0.0.1:4566 >/dev/null; sc_emulator_identity' STUB_AWS_ACCOUNT=111122223333
lib_case "emulator unrecognized identity refused" 65 'SC_ENV=emulator; sc_prepare_env http://127.0.0.1:4566 >/dev/null; sc_emulator_identity' STUB_AWS_ACCOUNT=not-an-account
lib_case "course maps to Terraform environment course" 0 'SC_ENV=course; [[ $(sc_tf_environment) == course ]]'
lib_case "local has no Terraform environment" 64 'SC_ENV=local; sc_tf_environment'
lib_case "Terraform variable override refused" 65 'SC_ENV=course; sc_tf_env_guard' TF_VAR_environment=persistent
lib_case "Terraform workspace override refused" 65 'SC_ENV=course; sc_tf_env_guard' TF_WORKSPACE=persistent
lib_case "Terraform CLI argument injection refused" 65 'SC_ENV=course; sc_tf_env_guard' "TF_CLI_ARGS_plan=-refresh=false"
lib_case "approved checksum mismatch refused" 66 'f=$(mktemp "$TMPDIR/p.XXXX"); printf x >>"$f"; approved_plan "$f" 0000000000000000000000000000000000000000000000000000000000000000'
lib_case "approved checksum accepted" 0 'f=$(mktemp "$TMPDIR/p.XXXX"); printf x >>"$f"; approved_plan "$f" "$(shasum -a 256 "$f" | cut -d" " -f1)" >/dev/null'
lib_case "approved checksum symlink refused" 66 'f=$(mktemp "$TMPDIR/p.XXXX"); ln -s "$f" "$f.l"; approved_plan "$f.l" "$(shasum -a 256 "$f" | cut -d" " -f1)"'
lib_case "spend gate rejects bound above ceiling" 67 'SC_ENV=course; sc_spend_gate 26'
lib_case "spend gate needs budget name" 67 'SC_ENV=course; sc_spend_gate 2.50'
# JDK selection: a fake JAVA_HOME whose java reports a given version.
for version in 17.0.13 21.0.5 1.8.0_402; do
  mkdir -p -- "$work/jdk-$version/bin"
  printf '#!/usr/bin/env bash\nprintf '"'"'openjdk version "%s" 2024-01-01\\n'"'"' >&2\n' "$version" >"$work/jdk-$version/bin/java"
  chmod 700 "$work/jdk-$version/bin/java"
done
lib_case "JDK 17 JAVA_HOME accepted" 0 'sc_java17 >/dev/null; [[ $JAVA_HOME == "$TMPDIR/jdk-17.0.13" ]]' JAVA_HOME="$work/jdk-17.0.13"
lib_case "JDK 21 JAVA_HOME refused" 67 'sc_java17' JAVA_HOME="$work/jdk-21.0.5"
lib_case "JDK 8 JAVA_HOME refused" 67 'sc_java17' JAVA_HOME="$work/jdk-1.8.0_402"
lib_case "missing JAVA_HOME directory refused" 67 'sc_java17' JAVA_HOME="$work/no-such-jdk"
# Spend gate against budget fixtures (finding 1): only a whole-course gross budget passes.
budget() { # NAME JQ_EDIT: write a fixture derived from a valid budget
  jq -n "{Budget: {BudgetLimit: {Amount: \"25.0\", Unit: \"USD\"}, TimeUnit: \"CUSTOM\",
    TimePeriod: {Start: \"2026-11-01T00:00:00+00:00\", End: \"2027-01-01T00:00:00+00:00\"},
    CostTypes: {IncludeCredit: false, IncludeRefund: false}, CostFilters: {},
    CalculatedSpend: {ActualSpend: {Amount: \"3.10\", Unit: \"USD\"}}}} | $2" >"$work/budget-$1.json"
}
gate_snippet='SC_ENV=course; SC_ACCOUNT=111122223333; sc_spend_gate 2.50'
budget ok '.'
lib_case "spend gate accepts a whole-course gross budget" 0 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-ok.json"
budget monthly '.Budget.TimeUnit = "MONTHLY"'
lib_case "spend gate refuses a MONTHLY budget" 67 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-monthly.json"
budget late '.Budget.TimePeriod.Start = "2026-11-15T00:00:00+00:00"'
lib_case "spend gate refuses a budget starting after the course" 67 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-late.json"
budget filtered '.Budget.CostFilters = {TagKeyValue: ["user:Project$ScholarChain"]}'
lib_case "spend gate refuses CostFilters" 67 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-filtered.json"
budget refunds '.Budget.CostTypes.IncludeRefund = true'
lib_case "spend gate refuses a budget that nets refunds" 67 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-refunds.json"
budget credits '.Budget.CostTypes.IncludeCredit = true'
lib_case "spend gate refuses a budget that nets credits" 67 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-credits.json"
budget nospend 'del(.Budget.CalculatedSpend)'
lib_case "spend gate refuses missing actual spend" 67 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-nospend.json"
budget over '.Budget.CalculatedSpend.ActualSpend.Amount = "23.00"'
lib_case "spend gate refuses spend plus bound above the limit" 67 "$gate_snippet" SCHOLARCHAIN_BUDGET_NAME=b STUB_AWS_BUDGET="$work/budget-over.json"
# Course pipeline provenance after SUCCEEDED (Phase 13 review, open LOW): a missing, partial or
# unreadable run-manifest listing must still leave a manifests-missing record (exit 70). Runs in a
# committed scratch copy of scripts/ (clean tree, records land in the scratch copy, never in this
# repository); every terraform and aws call is answered by a fixture handler, and any call the
# handler does not know is logged and exits 97, which fails the case.
cat >"$work/course-handler.sh" <<'EOF'
name=$1
shift
args=" $* "
run_a=v1-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
run_b=v1-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
run_c=v1-cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc
unknown() {
  printf '%s %s\n' "$name" "$*" >>"$STUB_LOG"
  exit 97
}
listing() { # $1 prefix
  local kind run
  case $1 in
    # Resume preflight: the upstream Hadoop run-manifest listing (STUB_RESUME_LIST picks a fault).
    */hadoop/manifests/run-manifests/)
      case ${STUB_RESUME_LIST:-ok} in
        ok) printf '{"Contents":[{"Key":"%sv1/run=%s/_SUCCESS"},{"Key":"%sv1/run=%s/manifest.json"}]}\n' "$1" "$run_a" "$1" "$run_a" ;;
        no-marker) printf '{"Contents":[{"Key":"%sv1/run=%s/manifest.json"}]}\n' "$1" "$run_a" ;;
        *) printf '{"KeyCount":0}\n' ;;
      esac
      exit 0
      ;;
    */hadoop/) kind=hadoop run=$run_a ;;
    */entity/) kind=entity run=$run_b ;;
    */graph/) kind=graph run=$run_c ;;
    *) unknown "list $1" ;;
  esac
  case $STUB_LIST:$kind in
    fail:* | hadoop-fail:hadoop)
      printf 'An error occurred (AccessDenied) when calling the ListObjectsV2 operation\n' >&2
      exit 254
      ;;
    # 124 is what timeout(1) returns, so sc_bounded takes its own timeout path (FAILED reason=timeout).
    hadoop-timeout:hadoop) exit 124 ;;
    garbage:*) printf 'not json\n' ;;
    all:* | partial:hadoop | partial:entity | hadoop-*:entity | hadoop-*:graph)
      printf '{"Contents":[{"Key":"%srun-manifests/%s/run=%s/_SUCCESS"}]}\n' "$1" "$kind" "$run"
      ;;
    *) printf '{"KeyCount":0}\n' ;;
  esac
}
prefix=""
prev=""
for word in "$@"; do
  [[ $prev != --prefix ]] || prefix=$word
  prev=$word
done
case $name:$args in
  terraform:*" output -json account_id "*) printf '"111122223333"\n' ;;
  terraform:*" output -json environment "*) printf '"course"\n' ;;
  terraform:*" output -json emr_revision "*) printf '"%s"\n' "$STUB_REV" ;;
  terraform:*" output -json pipeline_arn "*) printf '"arn:aws:states:us-east-1:111122223333:stateMachine:matrix"\n' ;;
  terraform:*" output -json emr_cluster_id "*) printf '"j-MATRIX"\n' ;;
  terraform:*" output -json data_bucket "*) printf '"scholarchain-course-111122223333-data"\n' ;;
  aws:*" sts get-caller-identity "*) printf '111122223333\n' ;;
  aws:*" emr describe-cluster "*) printf 'WAITING\n' ;;
  aws:*" stepfunctions list-executions "*) printf '{"executions":[]}\n' ;;
  aws:*" s3api head-object "*)
    case ${STUB_HEAD-}:$args in
      crossref-missing:*" --key raw/bounded/crossref-works.jsonl "*)
        printf 'An error occurred (404) when calling the HeadObject operation: Not Found\n' >&2
        exit 254
        ;;
      orcid-oversized:*" --key raw/bounded/orcid-ids.txt "*) printf '{"ContentLength":10000001,"ETag":"\\"etag\\""}\n' ;;
      *) printf '{"ContentLength":1234,"ETag":"\\"etag\\""}\n' ;;
    esac
    ;;
  aws:*" budgets describe-budget "*) cat -- "$STUB_AWS_BUDGET" ;;
  aws:*" s3api get-object "*)
    [[ -n ${STUB_RESUME_MANIFEST-} ]] || unknown "$@"
    for word in "$@"; do out=$word; done
    cat -- "$STUB_RESUME_MANIFEST" >|"$out"
    printf '{"ContentLength":1}\n'
    ;;
  aws:*" stepfunctions start-execution "*)
    if [[ -n ${STUB_START_INPUT-} ]]; then
      prev=""
      for word in "$@"; do [[ $prev != --input ]] || printf '%s\n' "$word" >|"$STUB_START_INPUT"; prev=$word; done
    fi
    printf 'arn:aws:states:us-east-1:111122223333:execution:matrix:x\n' ;;
  aws:*" stepfunctions describe-execution "*) printf 'SUCCEEDED\n' ;;
  aws:*" s3api list-objects-v2 "*) listing "$prefix" ;;
  *) unknown "$@" ;;
esac
EOF
course_root="$work/course"
mkdir -- "$course_root"
cp -R "$SC_ROOT/scripts" "$course_root/scripts"
# Versioned sample sets (--sample-set, required for course pipeline runs). The committed scratch
# root also holds a datasets/ tree: the five inputs of the real enriched-2026-11-29 set with their
# committed datasets/checksums.sha256 lines, and small fixture sets for the refusals.
set_root=$course_root
real_set=enriched-2026-11-29
set_rels="dblp/dblp-sample.xml crossref/works.jsonl openalex/works.jsonl openalex/authors.jsonl orcid/orcid-ids.txt"
mkdir -p -- "$set_root/datasets/samples/sets"
: >"$set_root/datasets/checksums.sha256"
for rel in $set_rels; do
  mkdir -p -- "$set_root/datasets/samples/sets/$real_set/${rel%/*}"
  cat -- "$SC_ROOT/datasets/samples/sets/$real_set/$rel" >"$set_root/datasets/samples/sets/$real_set/$rel"
  grep -E "^[a-f0-9]{64}  samples/sets/$real_set/$rel\$" "$SC_ROOT/datasets/checksums.sha256" >>"$set_root/datasets/checksums.sha256"
done
make_set() { # NAME [REL_TO_SKIP]: five small inputs and their checksum lines
  local rel dir="$set_root/datasets/samples/sets/$1"
  for rel in $set_rels; do
    [[ $rel != "${2-}" ]] || continue
    mkdir -p -- "$dir/${rel%/*}"
    printf '%s %s\n' "$1" "$rel" >"$dir/$rel"
    (cd -- "$set_root/datasets" && shasum -a 256 "samples/sets/$1/$rel") >>"$set_root/datasets/checksums.sha256"
  done
}
make_set matrix-incomplete orcid/orcid-ids.txt
make_set matrix-tampered
printf 'changed after checksumming\n' >>"$set_root/datasets/samples/sets/matrix-tampered/crossref/works.jsonl"
ln -s "$real_set" "$set_root/datasets/samples/sets/matrix-link"
git -C "$course_root" init -q
git -C "$course_root" add -A
git -C "$course_root" -c user.name=matrix -c user.email=matrix@example.invalid -c commit.gpgsign=false \
  -c core.hooksPath=/dev/null commit -q -m fixture
course_rev=$(git -C "$course_root" rev-parse HEAD)
set_rev=$course_rev
# The committed sums and sizes of the real set in PipelineTool flag order, and the snapshot label
# derived from them (sha256 over "<flag> <sha256>" lines; prefixed course-bounded- or local-bounded-).
real_sums=$(for rel in $set_rels; do grep -E "  samples/sets/$real_set/$rel\$" "$set_root/datasets/checksums.sha256" | cut -c1-64; done | jq -Rsc 'split("\n") | map(select(. != ""))')
real_sizes=$(for rel in $set_rels; do wc -c <"$set_root/datasets/samples/sets/$real_set/$rel" | tr -d ' '; done | jq -sc '.')
real_label=$(jq -nr --argjson s "$real_sums" '["dblp", "crossref", "openalex-works", "openalex-authors", "orcid-ids"] | to_entries[] | .value + " " + $s[.key]' | shasum -a 256 | cut -c1-16)
# sbt is answered by this handler, which logs its arguments; aws head-object is answered from the
# set files (or a fault mode); every other aws and terraform call goes to the course handler.
cat >"$work/set-handler.sh" <<'EOF'
name=$1
shift
args=" $* "
hex() { printf '%064d' 0 | tr 0 "$1"; }
if [[ $name == sbt ]]; then
  printf '%s\n' "$*" >>"$STUB_SBT_ARGS"
  case $args in
    *" hadoop/Test/runMain "*) printf 'run run:v1:%s complete; output x\n' "$(hex a)" ;;
    *" entityResolution/runMain "*) printf 'run run:v1:%s complete; 1 decisions\n' "$(hex b)" ;;
    *" sparkAnalytics/Test/runMain "*) printf '  "runId" : "run:v1:%s",\n' "$(hex c)" ;;
    *) printf '%s %s\n' "$name" "$*" >>"$STUB_LOG"; exit 97 ;;
  esac
  exit 0
fi
if [[ $name == aws && $args == *" s3api head-object "* ]]; then
  [[ $args == *" --checksum-mode ENABLED "* ]] || { printf '%s %s\n' "$name" "$*" >>"$STUB_LOG"; exit 97; }
  case $args in
    *" --key raw/bounded/dblp.xml "*) rel=dblp/dblp-sample.xml ;;
    *" --key raw/bounded/crossref-works.jsonl "*) rel=crossref/works.jsonl ;;
    *" --key raw/bounded/openalex-works.jsonl "*) rel=openalex/works.jsonl ;;
    *" --key raw/bounded/openalex-authors.jsonl "*) rel=openalex/authors.jsonl ;;
    *" --key raw/bounded/orcid-ids.txt "*) rel=orcid/orcid-ids.txt ;;
    *) printf '%s %s\n' "$name" "$*" >>"$STUB_LOG"; exit 97 ;;
  esac
  if [[ ${STUB_HEAD-}:$rel == crossref-missing:crossref/works.jsonl ]]; then
    printf 'An error occurred (404) when calling the HeadObject operation: Not Found\n' >&2
    exit 254
  fi
  file="$STUB_SET_DIR/$rel"
  bytes=$(wc -c <"$file" | tr -d ' ')
  [[ ${STUB_HEAD-}:$rel != orcid-oversized:orcid/orcid-ids.txt ]] || bytes=10000001
  # The S3 form of a SHA-256 checksum: base64 of the 32 digest bytes.
  b64=$(printf "$(shasum -a 256 "$file" | cut -c1-64 | sed 's/../\\x&/g')" | base64)
  [[ ${STUB_HEAD-}:$rel != sha-mismatch:crossref/works.jsonl ]] || b64="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
  jq -cn --argjson b "$bytes" --arg c "$b64" --arg m "${STUB_HEAD-}" '{ContentLength: $b, ETag: "\"etag\"", VersionId: "v-1"} +
    (if $m == "no-checksum" then {} else {ChecksumSHA256: $c, ChecksumType: "FULL_OBJECT"} end)'
  exit 0
fi
exec bash "$STUB_COURSE_HANDLER" "$name" "$@"
EOF
set_env() { # [HEAD_MODE [LIST_MODE]]: handler environment for course and local set cases
  CASE_ENV=(STUB_HANDLER="$work/set-handler.sh" STUB_COURSE_HANDLER="$work/course-handler.sh" STUB_LIST="${2:-all}"
    STUB_REV="$set_rev" STUB_SET_DIR="$set_root/datasets/samples/sets/$real_set" STUB_HEAD="${1-}"
    STUB_SBT_ARGS="$work/set-sbt-args" STUB_AWS_BUDGET="$work/budget-ok.json" SCHOLARCHAIN_BUDGET_NAME=b
    JAVA_HOME="$work/jdk-17.0.13")
}
set_record() { # ENV NONCE: the single record of a set case, or nothing
  find "$set_root/reports/deployments/$1" -name "pipeline-$2-*.json" -type f 2>/dev/null || true
}
# pipeline_case NAME LIST_MODE EXIT RESULT HADOOP ENTITY SPARK UNREADABLE
#   run IDs as a, b, c or null; UNREADABLE is the expected unreadableListings JSON array
pipeline_case() {
  local name=$1 mode=$2 want=$3 result=$4 unreadable=$8 nonce="m-$2" records rec marker
  local -a ids=()
  for id in "$5" "$6" "$7"; do
    case $id in
      null) ids+=(null) ;;
      *) ids+=("\"v1-$(printf "%064d" 0 | tr 0 "$id")\"") ;;
    esac
  done
  set_env "" "$mode"
  CASE_ROOT=$course_root
  run_case "$name (exit $want)" "$want" "" run-bounded-pipeline.sh --env course --nonce "$nonce" \
    --created-at 2026-11-27T00:00:00Z --approved-run --max-run-cost-usd 2.50 --sample-set "$real_set"
  CASE_ROOT=$SC_ROOT
  marker=present
  if ((want == 0)); then
    grep -q "^DONE run-bounded-pipeline.sh status=ok " "$work/out" || marker=missing
  else
    # The last FAILED line must be the authoritative reason (inner FAILED lines are downgraded).
    grep '^FAILED ' "$work/err" | tail -n 1 | grep -q "^FAILED run-bounded-pipeline.sh reason=run-manifests " || marker=missing
  fi
  records=$(find "$course_root/reports/deployments/course" -name "pipeline-$nonce-*.json" -type f 2>/dev/null || true)
  rec=$(printf '%s\n' "$records" | head -n 1)
  if [[ $marker == missing ]]; then
    not_ok "$name record" "missing the greppable marker ($(head -c 300 "$work/err"))"
  elif [[ -z $records || $(printf '%s\n' "$records" | wc -l | tr -d ' ') != 1 ]]; then
    not_ok "$name record" "expected exactly one record, found: ${records:-none}"
  elif ! jq -e --arg r "$result" --argjson h "${ids[0]}" --argjson e "${ids[1]}" --argjson s "${ids[2]}" --argjson u "$unreadable" \
    --argjson sums "$real_sums" --argjson sizes "$real_sizes" --arg set "$real_set" --arg snap "course-bounded-$real_label" '
      .kind == "bounded-pipeline" and .result == $r and .environment == "course" and
      (.unreadableListings // []) == $u and
      .execution == "arn:aws:states:us-east-1:111122223333:execution:matrix:x" and
      .runIds == {hadoop: $h, entityResolution: $e, spark: $s} and
      [.dataset.inputs[] | .name] == ["dblp", "crossref", "openalex-works", "openalex-authors", "orcid-ids"] and
      [.dataset.inputs[] | .uri] == (["dblp.xml", "crossref-works.jsonl", "openalex-works.jsonl", "openalex-authors.jsonl", "orcid-ids.txt"]
        | map("s3://scholarchain-course-111122223333-data/raw/bounded/" + .)) and
      [.dataset.inputs[] | .bytes] == $sizes and [.dataset.inputs[] | .sha256] == $sums and
      all(.dataset.inputs[]; .etag == "\"etag\"" and .versionId == "v-1") and
      .dataset.sampleSet == $set and .dataset.snapshot == $snap and
      (if $r == "manifests-missing" then .lastState == "SUCCEEDED" and .emrCluster == "j-MATRIX" and
        .stateMachine == "arn:aws:states:us-east-1:111122223333:stateMachine:matrix" and .dataset.bytes == $sizes[0]
       else .emrCluster == "j-MATRIX" and .dataset.bytes == $sizes[0] end)' "$rec" >/dev/null; then
    not_ok "$name record" "record content mismatch: $(head -c 400 "$rec")"
  else
    ok "$name record"
  fi
}
all_unreadable='["entityResolution","spark","hadoop"]'
pipeline_case "pipeline course all manifests found" all 0 succeeded a b c '[]'
pipeline_case "pipeline course Hadoop manifest absent (listings read)" hadoop-absent 0 succeeded null b c '[]'
pipeline_case "pipeline course no manifests after SUCCEEDED" none 70 manifests-missing null null null '[]'
pipeline_case "pipeline course partial manifests after SUCCEEDED" partial 70 manifests-missing a b null '[]'
pipeline_case "pipeline course unreadable listing after SUCCEEDED" garbage 70 manifests-missing null null null "$all_unreadable"
pipeline_case "pipeline course listing AWS error after SUCCEEDED" fail 70 manifests-missing null null null "$all_unreadable"
# Checked right after the AWS-error case, whose stderr is still in $work/err.
grep -q "^STEP run-bounded-pipeline.sh run-manifest-listing-failed " "$work/err" &&
  ok "pipeline course listing AWS error is reported" || not_ok "pipeline course listing AWS error is reported" "no listing-failed marker"
# Only the Hadoop listing fails (review finding 1): unknown is not absent, so no succeeded record.
pipeline_case "pipeline course only Hadoop listing AWS error" hadoop-fail 70 manifests-missing null b c '["hadoop"]'
pipeline_case "pipeline course only Hadoop listing timeout" hadoop-timeout 70 manifests-missing null b c '["hadoop"]'
# The inner sc_bounded timeout line is downgraded to WARN (review finding 2).
grep -q "^WARN run-bounded-pipeline.sh reason=timeout " "$work/err" && ! grep -q "^FAILED [^ ]* reason=timeout " "$work/err" &&
  ok "pipeline course listing timeout downgraded to WARN" || not_ok "pipeline course listing timeout downgraded to WARN" "$(head -c 300 "$work/err")"

# Course enrichment inputs: a missing or oversized staged input is refused before start-execution
# (no record, no execution).
for pre in crossref-missing:input-missing orcid-oversized:input-bound; do
  set_env "${pre%%:*}"
  CASE_ROOT=$course_root
  run_case "pipeline course staged input refused: ${pre%%:*}" 67 "${pre#*:}" run-bounded-pipeline.sh --env course --nonce "m-${pre%%:*}" \
    --created-at 2026-11-27T00:00:00Z --approved-run --max-run-cost-usd 2.50 --sample-set "$real_set"
  CASE_ROOT=$SC_ROOT
  if [[ -n $(find "$course_root/reports/deployments/course" -name "pipeline-m-${pre%%:*}-*.json" 2>/dev/null) ]]; then
    not_ok "pipeline course staged input refused: ${pre%%:*}, no record" "a record exists"
  else
    ok "pipeline course staged input refused: ${pre%%:*}, no record"
  fi
done

# Versioned sample sets: the cases below run in the committed course scratch root with the set
# fixtures and the set handler defined above. Records land in that copy only.
set_args=(--nonce s1 --created-at 2026-11-29T00:00:00Z)
CASE_ROOT=$set_root
# Valid set, local: the five set files reach Hadoop in flag order; the record names the set and sums.
: >"$work/set-sbt-args"
set_env
run_case "pipeline local valid sample set (exit 0)" 0 "" run-bounded-pipeline.sh --env local "${set_args[@]}" --out "$work/out-set" --sample-set "$real_set"
want_hadoop="--dblp datasets/samples/sets/$real_set/dblp/dblp-sample.xml --crossref datasets/samples/sets/$real_set/crossref/works.jsonl"
want_hadoop="$want_hadoop --openalex-works datasets/samples/sets/$real_set/openalex/works.jsonl --openalex-authors datasets/samples/sets/$real_set/openalex/authors.jsonl"
want_hadoop="$want_hadoop --orcid-ids datasets/samples/sets/$real_set/orcid/orcid-ids.txt --snapshot "
rec=$(set_record local s1)
# The ER sbt JVM, and only that one, carries the bounded 6 GiB heap (review finding 1).
if grep -q '^-J-Xmx6g -batch -no-colors entityResolution/runMain io.scholarchain.er.Main ' "$work/set-sbt-args" &&
  [[ $(grep -c -- '-J-Xmx' "$work/set-sbt-args") == 1 ]] &&
  grep -q '^-batch -no-colors hadoop/Test/runMain ' "$work/set-sbt-args" &&
  grep -q '^-batch -no-colors sparkAnalytics/Test/runMain ' "$work/set-sbt-args"; then
  ok "pipeline local ER step carries -J-Xmx6g (only ER)"
else
  not_ok "pipeline local ER step carries -J-Xmx6g (only ER)" "sbt arguments: $(head -c 600 "$work/set-sbt-args")"
fi
if ! grep -qF "io.scholarchain.hadoop.PipelineTool $want_hadoop" "$work/set-sbt-args"; then
  not_ok "pipeline local valid sample set inputs" "Hadoop arguments: $(head -c 400 "$work/set-sbt-args")"
elif [[ -z $rec ]] || ! jq -e --arg set "$real_set" --argjson sums "$real_sums" --arg snap "local-bounded-$real_label" '
    .result == "succeeded" and .dataset.sampleSet == $set and .dataset.snapshot == $snap and
    .dataset.path == ("datasets/samples/sets/" + $set + "/dblp/dblp-sample.xml") and .dataset.sha256 == $sums[0] and
    [.dataset.inputs[] | .name] == ["dblp", "crossref", "openalex-works", "openalex-authors", "orcid-ids"] and
    [.dataset.inputs[] | .sha256] == $sums and all(.dataset.inputs[]; .bytes > 0 and (.path | startswith("datasets/samples/sets/" + $set + "/")))' "$rec" >/dev/null; then
  not_ok "pipeline local valid sample set record" "record: $(head -c 400 "${rec:-/dev/null}")"
else
  ok "pipeline local valid sample set record"
fi
# Valid set, course: staged objects carrying the set files' sizes and SHA-256 checksums.
set_env
run_case "pipeline course valid sample set (exit 0)" 0 "" run-bounded-pipeline.sh --env course "${set_args[@]}" --approved-run --max-run-cost-usd 2.50 --sample-set "$real_set"
rec=$(set_record course s1)
if [[ -z $rec ]] || ! jq -e --arg set "$real_set" --argjson sums "$real_sums" --arg snap "course-bounded-$real_label" '
    .result == "succeeded" and .dataset.sampleSet == $set and .dataset.snapshot == $snap and
    [.dataset.inputs[] | .sha256] == $sums and [.dataset.inputs[] | .versionId] == ["v-1", "v-1", "v-1", "v-1", "v-1"] and
    all(.dataset.inputs[]; .setPath | startswith("datasets/samples/sets/" + $set + "/"))' "$rec" >/dev/null; then
  not_ok "pipeline course valid sample set record" "record: $(head -c 400 "${rec:-/dev/null}")"
else
  ok "pipeline course valid sample set record"
fi
# Spark-only resume, operator side: argument refusals, the read-only Hadoop preflight (run ID,
# run-level marker, manifest SHA-256, snapshot) before start-execution, and a valid resume whose
# start-execution input carries the resume object and whose record names the upstream runs.
r_a=v1-$(printf '%064d' 0 | tr 0 a)
r_b=v1-$(printf '%064d' 0 | tr 0 b)
r_snap="course-bounded-$real_label"
printf '{"runId":"run:v1:%s","nonce":"up-1","inputs":[{"dataset":"dblp","snapshot":"%s","checksumSha256":"%064d"}]}\n' \
  "${r_a#v1-}" "$r_snap" 0 >|"$work/resume-hadoop-manifest.json"
r_sha=$(shasum -a 256 "$work/resume-hadoop-manifest.json" | cut -c1-64)
resume_case() { # NAME EXIT REASON NONCE LIST_MODE HADOOP ER SNAP SHA UP
  set_env
  CASE_ENV+=(STUB_RESUME_MANIFEST="$work/resume-hadoop-manifest.json" STUB_RESUME_LIST="$5" STUB_START_INPUT="$work/resume-start-input")
  run_case "$1" "$2" "$3" run-bounded-pipeline.sh --env course --nonce "$4" --created-at 2026-11-29T00:00:00Z --approved-run \
    --max-run-cost-usd 2.50 --sample-set "$real_set" --resume-hadoop-run "$6" --resume-er-run "$7" --resume-snapshot "$8" \
    --resume-hadoop-manifest-sha256 "$9" --resume-upstream-nonce "${10}"
}
zero64=$(printf '%064d' 0)
run_case "resume refused for local" 64 option-not-applicable run-bounded-pipeline.sh --env local --nonce r0 --created-at 2026-11-29T00:00:00Z \
  --out "$work/out-resume" --resume-hadoop-run "$r_a"
run_case "resume refused when incomplete" 64 resume-incomplete run-bounded-pipeline.sh --env course --nonce r0 --created-at 2026-11-29T00:00:00Z \
  --approved-run --max-run-cost-usd 2.50 --sample-set "$real_set" --resume-hadoop-run "$r_a" --resume-er-run "$r_b" \
  --resume-snapshot "$r_snap" --resume-hadoop-manifest-sha256 "$r_sha"
resume_case "resume refused: malformed run ID" 64 resume-run-id r1 ok "v1-xyz" "$r_b" "$r_snap" "$r_sha" up-1
resume_case "resume refused: nonce not fresh" 64 resume-nonce-not-fresh up-1 ok "$r_a" "$r_b" "$r_snap" "$r_sha" up-1
resume_case "resume refused: snapshot mismatch" 67 resume-snapshot-mismatch r2 ok "$r_a" "$r_b" course-bounded-0000000000000000 "$r_sha" up-1
resume_case "resume refused: wrong Hadoop run ID" 67 resume-hadoop-run-mismatch r3 ok "v1-$(printf '%064d' 0 | tr 0 d)" "$r_b" "$r_snap" "$r_sha" up-1
resume_case "resume refused: Hadoop marker missing" 67 resume-hadoop-marker-missing r4 no-marker "$r_a" "$r_b" "$r_snap" "$r_sha" up-1
resume_case "resume refused: no upstream run" 67 resume-hadoop-run-mismatch r5 empty "$r_a" "$r_b" "$r_snap" "$r_sha" up-1
resume_case "resume refused: Hadoop manifest sha256 mismatch" 67 resume-hadoop-manifest-sha256-mismatch r6 ok "$r_a" "$r_b" "$r_snap" "$zero64" up-1
for n in r2 r3 r4 r5 r6; do
  [[ -z $(set_record course "$n") ]] || not_ok "resume refusal $n leaves no record" "a record exists"
done
rm -f -- "$work/resume-start-input"
resume_case "resume valid (exit 0)" 0 "" r7 ok "$r_a" "$r_b" "$r_snap" "$r_sha" up-1
rec=$(set_record course r7)
if ! jq -e --arg h "$r_a" --arg e "$r_b" --arg s "$r_snap" --arg m "$r_sha" \
  '.resume == {hadoopRun: $h, erRun: $e, snapshot: $s, hadoopManifestSha256: $m, upstreamNonce: "up-1"} and .nonce == "r7"' \
  "$work/resume-start-input" >/dev/null 2>&1; then
  not_ok "resume start-execution input carries the resume object" "input: $(head -c 400 "$work/resume-start-input" 2>/dev/null)"
elif [[ -z $rec ]] || ! jq -e --arg h "$r_a" --arg e "$r_b" '.result == "succeeded" and .resume.hadoopRun == $h and .resume.erRun == $e and
    .resume.upstreamNonce == "up-1" and .configuration.mode == "spark-resume" and .runIds.hadoop == $h and .runIds.entityResolution == $e and
    .outputs.hadoop == "s3://scholarchain-course-111122223333-data/curated/phase12/up-1/hadoop/" and
    (.outputs.graph | endswith("/graph/phase12/r7/graph/"))' "$rec" >/dev/null; then
  not_ok "resume record names the upstream runs" "record: $(head -c 400 "${rec:-/dev/null}")"
else
  ok "resume start input and record name the upstream runs"
fi
# Negative control: a normal course run sends no resume object.
rm -f -- "$work/resume-start-input"
set_env
CASE_ENV+=(STUB_START_INPUT="$work/resume-start-input")
run_case "pipeline course without resume (exit 0)" 0 "" run-bounded-pipeline.sh --env course --nonce r8 --created-at 2026-11-29T00:00:00Z \
  --approved-run --max-run-cost-usd 2.50 --sample-set "$real_set"
jq -e 'has("resume") | not' "$work/resume-start-input" >/dev/null 2>&1 &&
  jq -e '.resume == null and .configuration.mode == "full"' "$(set_record course r8)" >/dev/null 2>&1 &&
  ok "normal course run sends and records no resume" || not_ok "normal course run sends and records no resume" "$(head -c 300 "$work/resume-start-input" 2>/dev/null)"
# Refusals: unknown set, path traversal and other non-names, a symlinked set, a missing or
# tampered file, and conflicting per-file options. None reaches a stub or creates --out.
local_set=(--env local --nonce s2 --created-at 2026-11-29T00:00:00Z --out "$work/out-set-refused")
run_case "pipeline local unknown sample set" 64 sample-set-unknown run-bounded-pipeline.sh "${local_set[@]}" --sample-set no-such-set
for bad in ../$real_set "$real_set/../$real_set" /etc . .. "sets/$real_set" Enriched-2026-11-29 "$real_set-" "a--b" "$(printf 'a%.0s' {1..65})"; do
  run_case "pipeline local sample set name refused: ${bad:0:30}" 64 sample-set-name run-bounded-pipeline.sh "${local_set[@]}" --sample-set "$bad"
done
run_case "pipeline local symlinked sample set refused" 64 sample-set-unknown run-bounded-pipeline.sh "${local_set[@]}" --sample-set matrix-link
run_case "pipeline local sample set missing file" 67 sample-set-file-missing run-bounded-pipeline.sh "${local_set[@]}" --sample-set matrix-incomplete
run_case "pipeline local sample set checksum mismatch" 67 sample-set-unverified run-bounded-pipeline.sh "${local_set[@]}" --sample-set matrix-tampered
run_case "pipeline local sample set with --dblp" 64 sample-set-conflict run-bounded-pipeline.sh "${local_set[@]}" --sample-set "$real_set" --dblp "datasets/samples/sets/$real_set/dblp/dblp-sample.xml"
run_case "pipeline local sample set with --orcid-ids" 64 sample-set-conflict run-bounded-pipeline.sh "${local_set[@]}" --sample-set "$real_set" --orcid-ids "datasets/samples/sets/$real_set/orcid/orcid-ids.txt"
[[ ! -e $work/out-set-refused ]] && ok "pipeline local sample set refusals create no output directory" ||
  not_ok "pipeline local sample set refusals create no output directory" "an --out directory exists"
course_set=(--env course --created-at 2026-11-29T00:00:00Z --approved-run --max-run-cost-usd 2.50)
# Review finding 2: a course pipeline run without a versioned set is refused before any AWS call.
set_env
run_case "pipeline course without --sample-set refused" 64 sample-set-required run-bounded-pipeline.sh "${course_set[@]}" --nonce s4
[[ -z $(set_record course s4) ]] && ok "pipeline course without --sample-set refused, no record" ||
  not_ok "pipeline course without --sample-set refused, no record" "a record exists"
run_case "pipeline course unknown sample set" 64 sample-set-unknown run-bounded-pipeline.sh "${course_set[@]}" --nonce s3 --sample-set no-such-set
run_case "pipeline course sample set traversal" 64 sample-set-name run-bounded-pipeline.sh "${course_set[@]}" --nonce s3 --sample-set "../sets/$real_set"
run_case "pipeline course sample set missing file" 67 sample-set-file-missing run-bounded-pipeline.sh "${course_set[@]}" --nonce s3 --sample-set matrix-incomplete
run_case "load refuses --sample-set" 64 option-not-applicable run-bounded-pipeline.sh --env course --stage load "${load_args[@]}" --sample-set "$real_set"
for mode in sha-mismatch:staged-input-mismatch no-checksum:staged-input-unverifiable; do
  set_env "${mode%%:*}"
  run_case "pipeline course staged object not the set file: ${mode%%:*}" 67 "${mode#*:}" run-bounded-pipeline.sh "${course_set[@]}" --nonce "s-${mode%%:*}" --sample-set "$real_set"
  [[ -z $(set_record course "s-${mode%%:*}") ]] && ok "pipeline course staged object not the set file: ${mode%%:*}, no record" ||
    not_ok "pipeline course staged object not the set file: ${mode%%:*}, no record" "a record exists"
done
CASE_ROOT=$SC_ROOT

# Course snapshot load (--stage load) in the same committed scratch copy: every terraform and aws
# call is answered by a fixture handler (unknown calls log and exit 97), sleep is skipped, and
# each case checks the exit code, exactly one create-only load record and its content, and that
# run-task was called at most once with the nonce-derived client token.
cat >"$work/load-handler.sh" <<'EOF'
name=$1
shift
args=" $* "
hex() { printf '%064d' 0 | tr 0 "$1"; }
graph="run:v1:$(hex c)" entity="run:v1:$(hex b)"
unknown() {
  printf '%s %s\n' "$name" "$*" >>"$STUB_LOG"
  exit 97
}
loader_output() {
  jq -cn --arg rev "$STUB_REV" '{task_definition_arn: "arn:aws:ecs:us-east-1:111122223333:task-definition/scholarchain-course-loader:3",
    family: "scholarchain-course-loader", cluster: "scholarchain-course",
    subnets: ["subnet-0aaaaaaaaaaaaaaaa", "subnet-0bbbbbbbbbbbbbbbb"], security_group: "sg-0cccccccccccccccc",
    log_group: "/scholarchain/course/ecs/loader", log_stream_prefix: "loader/loader", container: "loader",
    image: ("111122223333.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/jobs:" + $rev),
    task_role: "arn:aws:iam::111122223333:role/scholarchain-course-ecs-loader",
    execution_role: "arn:aws:iam::111122223333:role/scholarchain-course-ecs-loader-execution",
    neptune_import_role: "arn:aws:iam::111122223333:role/scholarchain-course-neptune-import",
    neptune_target: "graph.cluster-x.us-east-1.neptune.amazonaws.com:8182",
    artifact_registry_table: "scholarchain-course-ArtifactRegistry", vector_bucket: "scholarchain-course-111122223333-vectors",
    vector_indexes: ["collaboration-community-v1", "collaboration-path-v1", "paper-abstract-v1", "researcher-profile-v1", "topic-institution-summary-v1"]}'
}
task_definition() {
  local g=$graph
  local x=scholarchain-course-ecs-loader-execution
  [[ $STUB_LOAD != run-mismatch ]] || g="run:v1:$(hex d)"
  [[ $STUB_LOAD != role-mismatch ]] || x=scholarchain-course-ecs-execution # the shared, secret-reading role (A1)
  jq -cn --arg rev "$STUB_REV" --arg g "$g" --arg e "$entity" --arg x "arn:aws:iam::111122223333:role/$x" '{taskDefinition: {status: "ACTIVE", family: "scholarchain-course-loader",
    taskRoleArn: "arn:aws:iam::111122223333:role/scholarchain-course-ecs-loader", executionRoleArn: $x,
    containerDefinitions: [{name: "loader", image: ("111122223333.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/jobs:" + $rev),
      command: ["load"], environment: [
        {name: "SCHOLARCHAIN_SERVICE_PROFILE", value: "configured"}, {name: "SCHOLARCHAIN_SERVICE_CODE_REVISION", value: $rev},
        {name: "SCHOLARCHAIN_SERVICE_GRAPH_RUN_ID", value: $g}, {name: "SCHOLARCHAIN_SERVICE_ENTITY_RUN_ID", value: $e},
        {name: "SCHOLARCHAIN_SERVICE_LOAD_DEADLINE_MS", value: "60000"}]}]}}'
}
load_line() { # $1 status
  jq -cn --arg s "$1" --arg g "$graph" --arg e "$entity" --arg n "$STUB_NONCE" --arg rev "$STUB_REV" --arg m "$(hex a)" '
    {schemaVersion: 1, status: $s, steps: ["graph", "vectors"], graphRunId: $g, entityRunId: $e, nonce: $n, codeRevision: $rev,
     graph: {manifestKey: ("graph/v1/" + $g + "/neptune-manifests/" + $m + ".json"), loadId: "fixture-load-1", attempt: 1,
             neptuneStatus: "LOAD_COMPLETED", skipped: false, verticesStaged: 3, edgesStaged: 3, metricsStaged: 2},
     vectors: (if $s == "succeeded" then {manifestKey: "semantic-context/v1/x.json", modelVersion: "fixture-embedding-v1", documentsRendered: 6,
               documentsStaged: 6, vectorsWritten: 6, vectorsSkipped: 0, vectorsFailed: 0, embeddingInvocations: 6, reportedInputTokens: 42}
              else null end),
     failure: (if $s == "failed" then {step: "vectors", operation: "load-cap", kind: "Rejected", detail: "documents exceed LOAD_MAX_VECTORS"} else null end),
     elapsedMs: 0} | "LOAD-RESULT " + tojson | {events: [{message: "starting"}, {message: .}]}'
}
case $name:$args in
  terraform:*" output -json account_id "*) printf '"111122223333"\n' ;;
  terraform:*" output -json environment "*) printf '"course"\n' ;;
  terraform:*" output -json service_revision "*) printf '"%s"\n' "$STUB_REV" ;;
  terraform:*" output -json loader "*) loader_output ;;
  aws:*" sts get-caller-identity "*) printf '111122223333\n' ;;
  aws:*" budgets describe-budget "*) cat -- "$STUB_AWS_BUDGET" ;;
  aws:*" ecs describe-task-definition "*) task_definition ;;
  aws:*" ecs list-tasks "*) printf '{"taskArns":[]}\n' ;;
  aws:*" ecs run-task "*)
    printf 'run-task%s\n' "$args" >>"$STUB_CALLS"
    if [[ $STUB_LOAD == start-failed ]]; then
      printf '{"tasks":[],"failures":[{"arn":"arn:aws:ecs:us-east-1:111122223333:container-instance/x","reason":"RESOURCE:MEMORY"}]}\n'
    else
      printf '{"tasks":[{"taskArn":"arn:aws:ecs:us-east-1:111122223333:task/scholarchain-course/0123456789abcdef0123456789abcdef"}],"failures":[]}\n'
    fi
    ;;
  aws:*" ecs describe-tasks "*)
    case $STUB_LOAD in
      timeout) printf '{"tasks":[{"lastStatus":"RUNNING","containers":[{"name":"loader"}]}]}\n' ;;
      failed) printf '{"tasks":[{"lastStatus":"STOPPED","stopCode":"EssentialContainerExited","stoppedReason":"Essential container in task exited","containers":[{"name":"loader","exitCode":1}]}]}\n' ;;
      *) printf '{"tasks":[{"lastStatus":"STOPPED","stopCode":"EssentialContainerExited","stoppedReason":"Essential container in task exited","containers":[{"name":"loader","exitCode":0}]}]}\n' ;;
    esac
    ;;
  aws:*" logs filter-log-events "*" --log-stream-names loader/loader/0123456789abcdef0123456789abcdef "*)
    case $STUB_LOAD in
      missing) printf '{"events":[{"message":"starting"}]}\n' ;;
      failed) load_line failed ;;
      *) load_line succeeded ;;
    esac
    ;;
  aws:*" dynamodb get-item "*)
    if [[ $STUB_LOAD != no-registry && $args == *'neptune-load-v1/graph.cluster-x.us-east-1.neptune.amazonaws.com:8182'* && $args == *'#complete'* ]]; then
      printf '{"Item":{"pk":{"S":"p"},"sk":{"S":"s"},"payload":{"S":"{\\"loadId\\":\\"fixture-load-1\\"}"}}}\n'
    else
      printf '{}\n'
    fi
    ;;
  aws:*" s3vectors list-vectors "*) printf '{"vectors":[{"key":"k1"}]}\n' ;;
  *) unknown "$@" ;;
esac
EOF
mkdir -p -- "$course_root/reports/deployments/course"
jq -n --arg b "v1-$(printf '%064d' 0 | tr 0 b)" --arg c "v1-$(printf '%064d' 0 | tr 0 c)" \
  '{schemaVersion: 1, kind: "bounded-pipeline", result: "succeeded", environment: "course", runIds: {hadoop: null, entityResolution: $b, spark: $c}}' \
  >"$course_root/$load_rec"
failed_rec=reports/deployments/course/pipeline-m-fixfail-20261127T000000Z-000000000000.json
jq '.result = "failed"' "$course_root/$load_rec" >"$course_root/$failed_rec"
load_env() { # MODE NONCE
  CASE_ENV=(STUB_HANDLER="$work/load-handler.sh" STUB_LOAD="$1" STUB_REV="$course_rev" STUB_NONCE="$2" STUB_CALLS="$work/load-calls-$2"
    STUB_SLEEP_SKIP=1 STUB_AWS_BUDGET="$work/budget-ok.json" SCHOLARCHAIN_BUDGET_NAME=b)
  CASE_ROOT=$course_root
}
load_cli() { # NONCE RECORD
  printf '%s\n' --env course --stage load --nonce "$1" --created-at 2026-11-28T00:00:00Z --pipeline-record "$2" --approved-run --max-run-cost-usd 1.00
}
# load_case NAME MODE EXIT RESULT FAILURE_REASON_JSON LAST_FAILED_REASON
load_case() {
  local name=$1 mode=$2 want=$3 result=$4 freason=$5 last=$6 nonce="l-$2" records rec calls
  local -a cli
  load_env "$mode" "$nonce"
  while IFS= read -r line; do cli+=("$line"); done < <(load_cli "$nonce" "$load_rec")
  run_case "$name (exit $want)" "$want" "" run-bounded-pipeline.sh "${cli[@]}"
  CASE_ROOT=$SC_ROOT
  records=$(find "$course_root/reports/deployments/course" -name "load-$nonce-*.json" -type f 2>/dev/null || true)
  rec=$(printf '%s\n' "$records" | head -n 1)
  calls=$(cat -- "$work/load-calls-$nonce" 2>/dev/null || true)
  if [[ -z $records || $(printf '%s\n' "$records" | wc -l | tr -d ' ') != 1 ]]; then
    not_ok "$name record" "expected exactly one load record, found: ${records:-none} ($(head -c 300 "$work/err"))"
  elif [[ $(printf '%s\n' "$calls" | grep -c '^run-task ') != 1 || $calls != *" --client-token scholarchain-load-$nonce "* ||
    $calls != *"assignPublicIp=DISABLED"* || $calls != *"SCHOLARCHAIN_SERVICE_LOAD_NONCE"* ]]; then
    not_ok "$name record" "expected one run-task call with the nonce client token, private networking and the nonce override: ${calls:-none}"
  elif ((want != 0)) && ! grep '^FAILED ' "$work/err" | tail -n 1 | grep -q "^FAILED run-bounded-pipeline.sh reason=$last "; then
    not_ok "$name record" "the last FAILED line is not reason=$last ($(grep '^FAILED ' "$work/err" | tail -n 1))"
  elif ! jq -e --arg r "$result" --argjson fr "$freason" --arg n "$nonce" --arg p "$load_rec" \
    --arg g "run:v1:$(printf '%064d' 0 | tr 0 c)" --arg e "run:v1:$(printf '%064d' 0 | tr 0 b)" '
      .kind == "snapshot-load" and .stage == "load" and .result == $r and .environment == "course" and .nonce == $n and
      .failureReason == $fr and .runIds == {graph: $g, entityResolution: $e} and .clientToken == ("scholarchain-load-" + $n) and
      .pipelineRecord.path == $p and (.pipelineRecord.sha256 | test("^[a-f0-9]{64}$")) and .loadSteps == ["graph", "vectors"] and
      .configuration == {deadlineMs: 60000, maxPolls: 32, pollSeconds: 30} and .spend.runBoundUsd == "1.00" and
      (if $r == "start-failed" then .task.arn == null and .task.lastStatus == "not-started"
       else .task.arn == "arn:aws:ecs:us-east-1:111122223333:task/scholarchain-course/0123456789abcdef0123456789abcdef" and
         .logs.stream == "loader/loader/0123456789abcdef0123456789abcdef" end) and
      (if $r == "succeeded" then .task.exitCode == 0 and .loadResult.status == "succeeded" and .logs.loadResultLines == 1 and
         .verification == {taskExitCode: 0, graphCompletionRecord: "verified", vectorIndexSample: "verified"}
       elif $r == "timed-out" then .task.lastStatus == "RUNNING" and .loadResult == null
       elif $fr == "load-failed" then .task.exitCode == 1 and .loadResult.status == "failed" and .loadResult.failure.step == "vectors"
       elif $fr == "load-result-missing" then .task.exitCode == 0 and .loadResult == null and .logs.loadResultLines == 0
       elif $fr == "verification-failed" then .verification.graphCompletionRecord == "absent" and .loadResult.status == "succeeded"
       else true end)' "$rec" >/dev/null; then
    not_ok "$name record" "record content mismatch: $(head -c 600 "$rec")"
  else
    ok "$name record"
  fi
}
load_case "load course succeeded" ok 0 succeeded null ""
load_case "load course failed LOAD-RESULT" failed 70 failed '"load-failed"' load
load_case "load course timeout" timeout 75 timed-out '"polling-deadline"' polling-deadline
load_case "load course missing LOAD-RESULT" missing 70 failed '"load-result-missing"' load
load_case "load course start failure" start-failed 70 start-failed '"run-task-failures:RESOURCE:MEMORY"' run-task
load_case "load course Neptune completion record absent" no-registry 70 failed '"verification-failed"' load
# Preconditions after the AWS reads: refused before run-task, so no record and no run-task call.
for pre in run-mismatch:run-id-mismatch:"$load_rec" not-succeeded:pipeline-not-succeeded:"$failed_rec" role-mismatch:loader-roles:"$load_rec"; do
  mode=${pre%%:*} rest=${pre#*:} reason=${rest%%:*} rec_path=${rest#*:} nonce="l-$mode" cli=()
  load_env "$mode" "$nonce"
  while IFS= read -r line; do cli+=("$line"); done < <(load_cli "$nonce" "$rec_path")
  run_case "load course refused: $reason" 67 "$reason" run-bounded-pipeline.sh "${cli[@]}"
  CASE_ROOT=$SC_ROOT
  if [[ -n $(find "$course_root/reports/deployments/course" -name "load-$nonce-*.json" 2>/dev/null) || -s $work/load-calls-$nonce ]]; then
    not_ok "load course refused: $reason, no record and no run-task" "a record or run-task call exists"
  else
    ok "load course refused: $reason, no record and no run-task"
  fi
done

# cleanup.sh contract through the shared parser (cleanup.sh itself is human-only).
cleanup_spec='sc_parse_args "course" "mode plan plan-sha256 confirm acknowledge-data-loss" "cost-explorer"'
lib_case "cleanup contract: persistent refused" 64 "$cleanup_spec --env persistent --mode inventory"
lib_case "cleanup contract: local refused" 64 "$cleanup_spec --env local --mode inventory"
lib_case "cleanup contract: repeated env refused" 64 "$cleanup_spec --env course --env course --mode inventory"
lib_case "cleanup contract: flag with value refused" 64 "$cleanup_spec --env course --mode inventory --cost-explorer=yes"
lib_case "cleanup contract: valid" 0 "$cleanup_spec --env course --mode inventory --cost-explorer; [[ \$(sc_opt mode) == inventory ]] && sc_has cost-explorer"

# Static: the EMR step runs `hadoop jar <jar>` on an assembly whose manifest sets Main-Class, so
# RunJar would hand any class name after the jar to PipelineTool as its first argument (live
# failure "unknown or incomplete argument: io.scholarchain.hadoop.PipelineTool"). Continuation
# lines are joined first; at least one `hadoop jar` call must exist and none may name a class.
emr_step="$SC_ROOT/infra/terraform/emr-pipeline.sh"
emr_joined=$(awk '{ if (sub(/\\$/, "")) { buf = buf $0 " " } else { print buf $0; buf = "" } } END { if (buf != "") print buf; print "#END" }' "$emr_step")
if [[ $(tail -n 1 <<<"$emr_joined") != "#END" ]] || ! grep -Eq '(^|[[:space:]])hadoop[[:space:]]+jar[[:space:]]' <<<"$emr_joined"; then
  not_ok "emr-pipeline.sh hadoop jar passes no class name" "no hadoop jar call found or join failed"
elif grep -Eq '(^|[[:space:]])hadoop[[:space:]]+jar[[:space:]]+[^[:space:]]+[[:space:]]+[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_$]*)+([[:space:]]|$)' <<<"$emr_joined"; then
  not_ok "emr-pipeline.sh hadoop jar passes no class name" "a class name follows hadoop jar <jar>"
else
  ok "emr-pipeline.sh hadoop jar passes no class name"
fi

# Static: the EMR primary's PATH java is Java 8 and the jars are class file version 61 (live
# failure "UnsupportedClassVersionError ... 61.0 ... up to 52.0" on p14-enriched-02). The step
# must never run a bare `java`, must run ER with "$JAVA17/bin/java", and spark-submit must set
# JAVA_HOME for the driver, the YARN AM and the executors. Comment lines are ignored and
# continuation lines are joined. Prints one reason per violation; no output means compliant.
emr_java17_violations() {
  local joined spark
  joined=$(awk '/^[[:space:]]*#/ { next } { if (sub(/\\$/, "")) { buf = buf $0 " " } else { print buf $0; buf = "" } } END { if (buf != "") print buf; print "#END" }' "$1") || { echo "join failed"; return 0; }
  [[ $(tail -n 1 <<<"$joined") == "#END" ]] || { echo "join failed"; return 0; }
  ! grep -Eq '(^|[[:space:];&|(!])(command[[:space:]]+|exec[[:space:]]+)?java([[:space:]]|$)' <<<"$joined" || echo "bare java call"
  grep -Eq '^"\$JAVA17/bin/java" .*io\.scholarchain\.er\.Main' <<<"$joined" || echo "ER does not run \"\$JAVA17/bin/java\""
  grep -Eq '^[[:space:]]*JAVA17=\$candidate$' <<<"$joined" || echo "JAVA17 is not selected from the candidate list"
  grep -Fq 'java\.specification\.version = 17$' <<<"$joined" || echo "JAVA17 is not verified as Java 17"
  spark=$(grep -E '/opt/scholarchain-spark/bin/spark-submit' <<<"$joined") || { echo "no spark-submit call"; return 0; }
  [[ $(wc -l <<<"$spark") -eq 1 ]] || echo "more than one spark-submit call"
  grep -Eq '^JAVA_HOME="\$JAVA17" ([A-Z_]+=[^ ]+ )*/opt/scholarchain-spark/bin/spark-submit ' <<<"$spark" || echo "spark-submit driver JAVA_HOME is not \$JAVA17"
  grep -Fq -- '--conf spark.yarn.appMasterEnv.JAVA_HOME="$JAVA17" ' <<<"$spark" || echo "spark.yarn.appMasterEnv.JAVA_HOME is not \$JAVA17"
  grep -Fq -- '--conf spark.executorEnv.JAVA_HOME="$JAVA17" ' <<<"$spark" || echo "spark.executorEnv.JAVA_HOME is not \$JAVA17"
  # EMR's core-site lists LZO codecs that are absent from the custom Spark (live failure on
  # p14-enriched-03). spark-submit must set the codec list once, to codecs bundled with Spark.
  local codecs
  codecs=$(grep -Eo -- '--conf spark\.hadoop\.io\.compression\.codecs=[^[:space:]]*' <<<"$spark") || { echo "spark.hadoop.io.compression.codecs is not set"; return 0; }
  [[ $(wc -l <<<"$codecs") -eq 1 ]] || echo "spark.hadoop.io.compression.codecs set more than once"
  ! grep -Eqi 'lzo' <<<"$codecs" || echo "spark.hadoop.io.compression.codecs names an LZO codec"
  grep -Eq '^--conf spark\.hadoop\.io\.compression\.codecs=org\.apache\.hadoop\.io\.compress\.(DefaultCodec|GzipCodec|BZip2Codec)(,org\.apache\.hadoop\.io\.compress\.(DefaultCodec|GzipCodec|BZip2Codec))*$' <<<"$codecs" || echo "spark.hadoop.io.compression.codecs is not limited to bundled codecs"
}
emr_java17=$(emr_java17_violations "$emr_step")
if [[ -n $emr_java17 ]]; then
  not_ok "emr-pipeline.sh uses Java 17 explicitly (no bare java; Spark driver, AM and executors)" "$(tr '\n' ';' <<<"$emr_java17")"
else
  ok "emr-pipeline.sh uses Java 17 explicitly (no bare java; Spark driver, AM and executors)"
fi
# Negative controls: mutated scratch copies must be flagged.
cp -- "$emr_step" "$work/emr-bare-java.sh"
sed -i.bak 's#^"\$JAVA17/bin/java" -Xmx6g#java -Xmx6g#' "$work/emr-bare-java.sh"
cp -- "$emr_step" "$work/emr-no-executor-env.sh"
sed -i.bak 's# --conf spark.executorEnv.JAVA_HOME="\$JAVA17"##' "$work/emr-no-executor-env.sh"
cp -- "$emr_step" "$work/emr-no-driver-env.sh"
sed -i.bak 's#^JAVA_HOME="\$JAVA17" HADOOP_CONF_DIR#HADOOP_CONF_DIR#' "$work/emr-no-driver-env.sh"
cp -- "$emr_step" "$work/emr-no-codecs.sh"
sed -i.bak '/--conf spark\.hadoop\.io\.compression\.codecs=/d' "$work/emr-no-codecs.sh"
cp -- "$emr_step" "$work/emr-lzo-codecs.sh"
sed -i.bak 's#\(--conf spark\.hadoop\.io\.compression\.codecs=[^ ]*\)#\1,com.hadoop.compression.lzo.LzoCodec#' "$work/emr-lzo-codecs.sh"
for mutant in bare-java no-executor-env no-driver-env no-codecs lzo-codecs; do
  if [[ -n $(emr_java17_violations "$work/emr-$mutant.sh") ]]; then
    ok "emr-pipeline.sh Java 17 check flags mutant $mutant"
  else
    not_ok "emr-pipeline.sh Java 17 check flags mutant $mutant" "mutant passed the check"
  fi
done

# ---- EMR step: checkpoint URI and Spark-only resume (stubbed harness) ---------------------------
# A scratch copy of emr-pipeline.sh runs with only three fixed paths rewritten (the Java 17
# candidate, the EFS mount and the Spark home) to fixture paths; each rewrite is asserted, so the
# copy cannot silently stop exercising the real step. aws, hadoop, hdfs and mountpoint are stubs
# that answer from a fixture tree; the fixture java logs any er.Main call. No network, no AWS.
emr_bin="$work/emr-bin"
mkdir -- "$emr_bin"
for tool in aws hadoop hdfs mountpoint; do
  printf '#!/usr/bin/env bash\nexec bash "$EMR_HANDLER" %s "$@"\n' "$tool" >"$emr_bin/$tool"
  chmod 700 "$emr_bin/$tool"
done
cat >"$work/emr-handler.sh" <<'EOF'
name=$1
shift
printf '%s %s\n' "$name" "$*" >>"$EMR_CALLS"
case $name:$1:${2-} in
  mountpoint:*) exit 0 ;;
  hdfs:getconf:*) printf 'hdfs://ip-10-0-0-1.ec2.internal:8020\n' ;;
  hadoop:jar:*)
    # Normal-mode positive control only: publish the fixture Hadoop run under this run's nonce.
    for w in "$@"; do [[ $prev != --output-root ]] || root=$w; prev=$w; done
    mkdir -p -- "$EMR_FX/s3/${root#s3a://*/}"
    cp -R "$EMR_FX/upstream-hadoop/." "$EMR_FX/s3/${root#s3a://*/}/"
    printf 'run run:v1:%s complete; output x\n' "${EMR_HADOOP_RUN#v1-}"
    ;;
  aws:s3:cp)
    [[ $4 == *.jar ]] && { : >"$5"; exit 0; }
    exit 0
    ;;
  aws:s3api:head-object)
    for w in "$@"; do [[ $prev != --key ]] || key=$w; prev=$w; done
    printf '1234\t%s\tFULL_OBJECT\n' "$(printf "$(printf '%s' "$key" | shasum -a 256 | cut -c1-64 | sed 's/../\\x&/g')" | base64)"
    ;;
  aws:s3:sync)
    src=$4 dst=$5
    if [[ $src == s3://* ]]; then
      rel=${src#s3://*/}
      mkdir -p -- "$dst"
      [[ ! -d $EMR_FX/s3/$rel ]] || cp -R "$EMR_FX/s3/$rel/." "$dst/"
    fi
    ;;
  *) printf 'unknown %s %s\n' "$name" "$*" >>"$EMR_CALLS"; exit 97 ;;
esac
EOF
emr_hrun=v1-$(printf '%064d' 0 | tr 0 1)
emr_erun=v1-$(printf '%064d' 0 | tr 0 2)
emr_srun=v1-$(printf '%064d' 0 | tr 0 3)
emr_bucket=scholarchain-course-111122223333-data
emr_rev=$(printf '%040d' 0)
# The snapshot the step derives from the stubbed head-object checksums (sha256 of each key).
emr_snap="course-bounded-$(for e in "dblp raw/bounded/dblp.xml" "crossref raw/bounded/crossref-works.jsonl" \
  "openalex-works raw/bounded/openalex-works.jsonl" "openalex-authors raw/bounded/openalex-authors.jsonl" "orcid-ids raw/bounded/orcid-ids.txt"; do
  printf '%s %s\n' "${e%% *}" "$(printf '%s' "${e#* }" | shasum -a 256 | cut -c1-64)"
done | shasum -a 256 | cut -c1-16)"
emr_fixture() { # DIR MUTATION: a fresh fixture tree; prints nothing
  local fx=$1 mut=$2 h e ds hm
  rm -rf -- "$fx"
  mkdir -p -- "$fx/jvm/jre-17/bin" "$fx/spark/bin" "$fx/mnt" "$fx/s3"
  cat >"$fx/jvm/jre-17/bin/java" <<'JEOF'
#!/usr/bin/env bash
case " $* " in
  *" io.scholarchain.er.Main "*)
    printf 'java er.Main %s\n' "$*" >>"$EMR_CALLS"
    printf 'run run:v1:%s complete; 1 decisions\n' "${EMR_ER_RUN#v1-}"
    ;;
  *" -XshowSettings:properties "*) printf '    java.specification.version = 17\n' ;;
  *) printf 'openjdk version "17.0.13"\n' >&2 ;;
esac
JEOF
  cat >"$fx/spark/bin/spark-submit" <<'JEOF'
#!/usr/bin/env bash
printf '%s\n' "$*" >>"$EMR_SPARK_ARGS"
for w in "$@"; do [[ $prev != --out ]] || out=$w; prev=$w; done
mkdir -p -- "$out/manifests/run-manifests/v1/run=$EMR_SPARK_RUN"
: >"$out/manifests/run-manifests/v1/run=$EMR_SPARK_RUN/_SUCCESS"
printf '  "runId" : "run:v1:%s",\n' "${EMR_SPARK_RUN#v1-}"
JEOF
  chmod 700 "$fx/jvm/jre-17/bin/java" "$fx/spark/bin/spark-submit"
  # Upstream Hadoop run (S3) of nonce up-1, and the ER run on EFS that references its manifest.
  h="$fx/upstream-hadoop"
  mkdir -p -- "$h/manifests/run-manifests/v1/run=$emr_hrun"
  for ds in normalized-works author-mentions publication-teams coauthor-pairs; do
    mkdir -p -- "$h/curated/$ds/v1/source=dblp/snapshot=$emr_snap/run=$emr_hrun"
    printf '{"x":1}\n' >"$h/curated/$ds/v1/source=dblp/snapshot=$emr_snap/run=$emr_hrun/part-r-00000.jsonl"
    : >"$h/curated/$ds/v1/source=dblp/snapshot=$emr_snap/run=$emr_hrun/_SUCCESS"
  done
  printf '{"runId":"run:v1:%s","nonce":"up-1","inputs":[{"dataset":"dblp","snapshot":"%s","checksumSha256":"%064d"}]}\n' \
    "${emr_hrun#v1-}" "$emr_snap" 0 >"$h/manifests/run-manifests/v1/run=$emr_hrun/manifest.json"
  : >"$h/manifests/run-manifests/v1/run=$emr_hrun/_SUCCESS"
  hm=$(shasum -a 256 "$h/manifests/run-manifests/v1/run=$emr_hrun/manifest.json" | cut -c1-64)
  [[ $mut != lineage ]] || hm=$zero64
  e="$fx/mnt/entity"
  mkdir -p -- "$e/manifests/run-manifests/v1/run=$emr_erun"
  for ds in match-decisions canonical-researchers authorships; do
    mkdir -p -- "$e/curated/$ds/v1/run=$emr_erun"
    printf '{"x":1}\n' >"$e/curated/$ds/v1/run=$emr_erun/part-00000.jsonl"
    : >"$e/curated/$ds/v1/run=$emr_erun/_SUCCESS"
  done
  printf '{"runId":"run:v1:%s","nonce":"up-1","inputs":[{"dataset":"match-candidates","snapshot":"%s","checksumSha256":"%064d"},{"dataset":"hadoop-run-manifest","snapshot":"%s","checksumSha256":"%s"},{"dataset":"er-policy","snapshot":"p1","checksumSha256":"%064d"}]}\n' \
    "${emr_erun#v1-}" "$emr_snap" 0 "$emr_snap" "$hm" 0 >"$e/manifests/run-manifests/v1/run=$emr_erun/manifest.json"
  : >"$e/manifests/run-manifests/v1/run=$emr_erun/_SUCCESS"
  case $mut in
    hadoop-marker) rm -- "$h/manifests/run-manifests/v1/run=$emr_hrun/_SUCCESS" ;;
    hadoop-part) rm -- "$h/curated/coauthor-pairs/v1/source=dblp/snapshot=$emr_snap/run=$emr_hrun/part-r-00000.jsonl" ;;
    hadoop-snapshot-partition)
      mv -- "$h/curated/publication-teams/v1/source=dblp/snapshot=$emr_snap" "$h/curated/publication-teams/v1/source=dblp/snapshot=course-bounded-0000000000000000"
      ;;
    hadoop-runid)
      printf '{"runId":"run:v1:%s","nonce":"up-1","inputs":[{"dataset":"dblp","snapshot":"%s","checksumSha256":"%064d"}]}\n' \
        "$zero64" "$emr_snap" 0 >|"$h/manifests/run-manifests/v1/run=$emr_hrun/manifest.json"
      ;;
    er-runid)
      printf '{"runId":"run:v1:%s","nonce":"up-1","inputs":[{"dataset":"hadoop-run-manifest","snapshot":"%s","checksumSha256":"%s"}]}\n' \
        "$zero64" "$emr_snap" "$hm" >|"$e/manifests/run-manifests/v1/run=$emr_erun/manifest.json"
      ;;
    er-marker) rm -- "$e/manifests/run-manifests/v1/run=$emr_erun/_SUCCESS" ;;
    er-dataset-marker) rm -- "$e/curated/authorships/v1/run=$emr_erun/_SUCCESS" ;;
    er-part) : >|"$e/curated/canonical-researchers/v1/run=$emr_erun/part-00000.jsonl" ;;
  esac
  mkdir -p -- "$fx/s3/curated/phase12/up-1"
  cp -R "$h" "$fx/s3/curated/phase12/up-1/hadoop"
}
emr_copy="$work/emr-step.sh"
emr_fx="$work/emr-fx"
sed -e "s#^for candidate in /usr/lib/jvm/jre-17 #for candidate in $emr_fx/jvm/jre-17 #" -e "s#^shared=/mnt/scholarchain\$#shared=$emr_fx/mnt#" \
  -e "s#/opt/scholarchain-spark/bin/spark-submit#$emr_fx/spark/bin/spark-submit#" "$emr_step" >"$work/emr-step.sh"
if [[ $(grep -c "^for candidate in $emr_fx/jvm/jre-17 " "$emr_copy") == 1 && $(grep -c "^shared=$emr_fx/mnt\$" "$emr_copy") == 1 &&
  $(grep -c "$emr_fx/spark/bin/spark-submit" "$emr_copy") == 1 && $(diff "$emr_step" "$emr_copy" | grep -c '^>') == 3 ]]; then
  ok "emr harness rewrites exactly three fixed paths"
else
  not_ok "emr harness rewrites exactly three fixed paths" "$(diff "$emr_step" "$emr_copy" | head -n 8 | tr '\n' ';')"
fi
emr_hsha() { shasum -a 256 "$emr_fx/upstream-hadoop/manifests/run-manifests/v1/run=$emr_hrun/manifest.json" | cut -c1-64; }
# emr_case NAME MUTATION EXIT REASON NONCE [STEP ARGS AFTER THE FOUR POSITIONALS...]
emr_case() {
  local name=$1 mut=$2 want=$3 reason=$4 nonce=$5 status=0 calls="$work/emr-calls" sargs="$work/emr-spark-args"
  shift 5
  emr_fixture "$emr_fx" "$mut"
  : >|"$calls"
  : >|"$sargs"
  env -i PATH="$emr_bin:$PATH" HOME="$work" TMPDIR="$work" EMR_HANDLER="$work/emr-handler.sh" EMR_FX="$emr_fx" \
    EMR_CALLS="$calls" EMR_SPARK_ARGS="$sargs" EMR_HADOOP_RUN="$emr_hrun" EMR_ER_RUN="$emr_erun" EMR_SPARK_RUN="$emr_srun" \
    bash "$emr_copy" "$emr_bucket" "$emr_rev" "$nonce" 2026-11-30T00:00:00Z "$@" >|"$work/emr-out" 2>|"$work/emr-err" </dev/null || status=$?
  if [[ $status != "$want" ]]; then
    not_ok "$name" "exit $status, expected $want ($(tail -c 300 "$work/emr-err"))"
  elif [[ -n $reason ]] && ! grep -q "^FAILED bounded-emr resume-refused reason=$reason " "$work/emr-err"; then
    not_ok "$name" "missing reason=$reason ($(tail -c 300 "$work/emr-err"))"
  elif grep -q '^unknown ' "$calls"; then
    not_ok "$name" "unexpected tool call: $(grep -m1 '^unknown ' "$calls")"
  elif [[ $# -gt 0 ]] && grep -Eq '^hadoop jar|^java er\.Main' "$calls"; then
    not_ok "$name" "resume ran Hadoop or ER: $(grep -Em1 '^hadoop jar|^java er\.Main' "$calls")"
  elif [[ $# -gt 0 ]] && grep -Eq '^aws s3 cp .*/(hadoop|entity)\.jar ' "$calls"; then
    not_ok "$name" "resume staged the Hadoop or ER jar"
  elif ((want != 0)) && [[ -s $sargs ]]; then
    not_ok "$name" "a refusal reached spark-submit"
  else
    ok "$name"
  fi
}
emr_fixture "$emr_fx" none
emr_sha=$(emr_hsha)
ck="--checkpoint-dir hdfs://ip-10-0-0-1.ec2.internal:8020/tmp/scholarchain-RN/checkpoints "
# Valid resume: Spark only, checkpoint URI, the upstream runs as Spark inputs, provenance published.
emr_case "emr resume valid runs Spark only (exit 0)" none 0 "" e1 \
  --resume-hadoop-run "$emr_hrun" --resume-er-run "$emr_erun" --resume-snapshot "$emr_snap" \
  --resume-hadoop-manifest-sha256 "$emr_sha" --resume-upstream-nonce up-1
if grep -qF -- "${ck/RN/e1}" "$work/emr-spark-args" && grep -qF -- "--hadoop-run $emr_hrun " "$work/emr-spark-args" &&
  grep -qF -- "--er-run $emr_erun " "$work/emr-spark-args" && [[ $(wc -l <"$work/emr-spark-args" | tr -d ' ') == 1 ]] &&
  grep -q "^aws s3 cp --only-show-errors .*/resume-provenance.json s3://$emr_bucket/graph/phase12/e1/resume/provenance.json\$" "$work/emr-calls" &&
  ! grep -q '^hadoop ' "$work/emr-calls"; then
  ok "emr resume passes the checkpoint URI and the upstream runs to Spark, publishes provenance"
else
  not_ok "emr resume passes the checkpoint URI and the upstream runs to Spark, publishes provenance" "$(head -c 400 "$work/emr-spark-args")"
fi
# Negative control: a normal run does run hadoop jar and ER (so the detection above is live), and
# also passes the checkpoint URI.
emr_case "emr normal run (exit 0)" none 0 "" e2
if grep -q '^hadoop jar ' "$work/emr-calls" && grep -q '^java er\.Main ' "$work/emr-calls" && grep -qF -- "${ck/RN/e2}" "$work/emr-spark-args"; then
  ok "emr normal run invokes hadoop jar and ER and passes the checkpoint URI"
else
  not_ok "emr normal run invokes hadoop jar and ER and passes the checkpoint URI" "$(tr '\n' ';' <"$work/emr-calls" | head -c 400)"
fi
emr_hbad=v1-$(printf '%064d' 0 | tr 0 9)
for spec in \
  "missing Hadoop marker|hadoop-marker|hadoop-marker-missing|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "missing Hadoop part|hadoop-part|hadoop-part-missing|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "Hadoop partition under another snapshot|hadoop-snapshot-partition|snapshot-mismatch|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "missing ER run marker|er-marker|er-marker-missing|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "missing ER dataset marker|er-dataset-marker|er-marker-missing|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "empty ER part|er-part|er-part-missing|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "wrong Hadoop run ID|none|hadoop-manifest-missing|$emr_hbad|$emr_erun|$emr_snap|SHA" \
  "wrong ER run ID|none|er-manifest-missing|$emr_hrun|$emr_hbad|$emr_snap|SHA" \
  "Hadoop manifest names another run ID|hadoop-runid|hadoop-run-mismatch|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "ER manifest names another run ID|er-runid|er-run-mismatch|$emr_hrun|$emr_erun|$emr_snap|SHA" \
  "snapshot mismatch|none|snapshot-mismatch|$emr_hrun|$emr_erun|course-bounded-0000000000000000|SHA" \
  "Hadoop manifest sha256 mismatch|none|hadoop-manifest-sha256-mismatch|$emr_hrun|$emr_erun|$emr_snap|$zero64" \
  "wrong lineage (ER references another Hadoop manifest)|lineage|lineage-mismatch|$emr_hrun|$emr_erun|$emr_snap|SHA"; do
  IFS='|' read -r label mut reason h e s sha <<<"$spec"
  [[ $sha != SHA ]] || sha=$emr_sha
  emr_case "emr resume refused: $label (exit 65)" "$mut" 65 "$reason" e3 \
    --resume-hadoop-run "$h" --resume-er-run "$e" --resume-snapshot "$s" --resume-hadoop-manifest-sha256 "$sha" --resume-upstream-nonce up-1
done
emr_case "emr resume refused: upstream nonce reused (exit 65)" none 65 nonce-not-fresh up-1 \
  --resume-hadoop-run "$emr_hrun" --resume-er-run "$emr_erun" --resume-snapshot "$emr_snap" --resume-hadoop-manifest-sha256 "$emr_sha" --resume-upstream-nonce up-1
emr_case "emr resume refused: options out of order (exit 65)" none 65 arguments e4 \
  --resume-er-run "$emr_erun" --resume-hadoop-run "$emr_hrun" --resume-snapshot "$emr_snap" --resume-hadoop-manifest-sha256 "$emr_sha" --resume-upstream-nonce up-1
# Static: the single spark-submit passes the HDFS checkpoint URI built from staging_fs and the
# nonce; a mutant without it must be flagged.
emr_ckpt_ok() {
  awk '/^[[:space:]]*#/ { next } { if (sub(/\\$/, "")) { buf = buf $0 " " } else { print buf $0; buf = "" } }' "$1" |
    grep -E '/opt/scholarchain-spark/bin/spark-submit' |
    grep -qF -- '--checkpoint-dir "${staging_fs%/}/tmp/scholarchain-$nonce/checkpoints"'
}
cp -- "$emr_step" "$work/emr-no-ckpt.sh"
sed -i.bak '/--checkpoint-dir /d' "$work/emr-no-ckpt.sh"
emr_ckpt_ok "$emr_step" && ok "emr-pipeline.sh passes --checkpoint-dir on the HDFS staging filesystem" ||
  not_ok "emr-pipeline.sh passes --checkpoint-dir on the HDFS staging filesystem" "not found on the spark-submit call"
! emr_ckpt_ok "$work/emr-no-ckpt.sh" && ok "emr-pipeline.sh checkpoint check flags a mutant without it" ||
  not_ok "emr-pipeline.sh checkpoint check flags a mutant without it" "mutant passed"

printf '%s passed, %s failed\n' "$passed" "$failed"
if ((failed > 0)); then
  printf 'FAILED env-matrix\n'
  exit 1
fi
printf 'PASS env-matrix\n'
