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
# cleanup.sh contract through the shared parser (cleanup.sh itself is human-only).
cleanup_spec='sc_parse_args "course" "mode plan plan-sha256 confirm acknowledge-data-loss" "cost-explorer"'
lib_case "cleanup contract: persistent refused" 64 "$cleanup_spec --env persistent --mode inventory"
lib_case "cleanup contract: local refused" 64 "$cleanup_spec --env local --mode inventory"
lib_case "cleanup contract: repeated env refused" 64 "$cleanup_spec --env course --env course --mode inventory"
lib_case "cleanup contract: flag with value refused" 64 "$cleanup_spec --env course --mode inventory --cost-explorer=yes"
lib_case "cleanup contract: valid" 0 "$cleanup_spec --env course --mode inventory --cost-explorer; [[ \$(sc_opt mode) == inventory ]] && sc_has cost-explorer"

printf '%s passed, %s failed\n' "$passed" "$failed"
if ((failed > 0)); then
  printf 'FAILED env-matrix\n'
  exit 1
fi
printf 'PASS env-matrix\n'
