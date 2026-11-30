#!/usr/bin/env bash
# ScholarChain operator library (Phase 13). Sourced by every scripts/*.sh entry point; never
# executed on its own. Succeeds scripts/phase12-common.sh.
#
# Contract for callers:
#   - the caller sets `set -Ceuo pipefail` itself (noclobber is required in every script file that
#     creates a record, docs/agents.md section 11) and defines SC_ROOT before sourcing;
#   - the caller calls sc_parse_args with its supported environments and options, then
#     sc_prepare_env, before doing anything else.
#
# Markers (greppable, one line each):
#   STEP <script> <name> [k=v...]     progress
#   PASS <script> <check> [k=v...]    a verified check
#   REFUSED <script> reason=<id> ...  a precondition, approval or argument gate refused the run
#   FAILED <script> reason=<id> ...   a check or dependency failed after the gates passed
#   DONE <script> status=ok ...       the script finished successfully
#
# Exit codes (identical in every script):
#   0  success
#   64 REFUSED argument or usage error (including every environment-argument refusal)
#   65 REFUSED environment isolation or identity (credential, endpoint, account, Region)
#   66 REFUSED approval (missing or mismatched plan checksum, manifest approval, authorization)
#   67 REFUSED precondition (dirty tree, wrong revision, spend ceiling, missing prior record)
#   69 FAILED  a required tool or remote service is unavailable
#   70 FAILED  a verification failed or an unexpected command failed
#   75 FAILED  a bounded operation timed out
#
# Nothing here prints secret values: tokens and credentials are read from named environment
# variables, written only to mode-0600 scratch files, and never echoed.

[[ -n ${SC_ROOT-} && -d $SC_ROOT ]] || { printf 'FAILED lib reason=internal SC_ROOT unset\n' >&2; exit 70; }
export LC_ALL=C
umask 077
set -E

readonly EX_USAGE=64 EX_ENV=65 EX_APPROVAL=66 EX_PRECONDITION=67 EX_UNAVAILABLE=69 EX_FAILED=70 EX_TIMEOUT=75
readonly SC_APPROVED_ENVS="local emulator course"
readonly SC_REGION=us-east-1
# Placeholder account IDs returned by common AWS emulators (LocalStack, moto). Anything else that
# looks like a 12-digit account is treated as real AWS and refused in local/emulator.
readonly SC_EMULATOR_ACCOUNTS="000000000000 123456789012"
# Default local endpoint: the discard port on loopback, so an accidental AWS call fails fast.
readonly SC_LOCAL_NULL_ENDPOINT=http://127.0.0.1:9
SC_SCRIPT=${0##*/}
SC_ENV=""
SC_TMP=""
SC_SEEN_OPTS=" "
SC_ENDPOINT=""
SC_ACCOUNT=""

step() { printf 'STEP %s %s\n' "$SC_SCRIPT" "$*"; }
pass() { printf 'PASS %s %s\n' "$SC_SCRIPT" "$*"; }
done_ok() { printf 'DONE %s status=ok %s\n' "$SC_SCRIPT" "$*"; }
# refuse CODE REASON MESSAGE...
refuse() {
  local code=$1 reason=$2
  shift 2
  printf 'REFUSED %s reason=%s %s\n' "$SC_SCRIPT" "$reason" "$*" >&2
  exit "$code"
}
# fail CODE REASON MESSAGE...
fail() {
  local code=$1 reason=$2
  shift 2
  printf 'FAILED %s reason=%s %s\n' "$SC_SCRIPT" "$reason" "$*" >&2
  exit "$code"
}
# A documented code (64-67, 69, 70, 75) reaching the ERR trap comes from refuse/fail inside a
# command substitution, which already printed its marker; keep that code. Anything else is an
# unexpected failure (70).
sc_on_err() {
  local status=$1 line=$2
  case $status in
    64 | 65 | 66 | 67 | 69 | 70 | 75) exit "$status" ;;
  esac
  printf 'FAILED %s reason=unexpected-command-failure line=%s status=%s\n' "$SC_SCRIPT" "$line" "$status" >&2
  exit "$EX_FAILED"
}
trap 'sc_on_err $? $LINENO' ERR

sc_cleanup_tmp() {
  if [[ -n $SC_TMP && -d $SC_TMP && $SC_TMP == */scholarchain.* ]]; then
    rm -rf -- "$SC_TMP"
  fi
}
trap sc_cleanup_tmp EXIT

# Scratch directory under $TMPDIR (never inside the repository).
sc_tmpdir() {
  local base=${TMPDIR:-/tmp}
  base=${base%/}
  SC_TMP=$(mktemp -d "$base/scholarchain.XXXXXXXX")
  case $SC_TMP in "$SC_ROOT"/*) fail "$EX_FAILED" scratch-in-repository "TMPDIR must be outside the repository" ;; esac
}

sc_lower() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]'; }

need() {
  local tool
  for tool in "$@"; do
    command -v "$tool" >/dev/null 2>&1 || fail "$EX_UNAVAILABLE" tool-missing "required command missing: $tool"
  done
}

# ---- argument parsing --------------------------------------------------------------------------
#
# sc_parse_args "SUPPORTED_ENVS" "VALUE_OPTIONS" "FLAG_OPTIONS" "$@"
#
# The environment comes only from exactly one `--env <env>` or `--env=<env>`; <env> must be one
# of local, emulator, course in exactly that spelling. Refused (exit 64): a missing, repeated
# (even with the same value), empty, differently cased or unknown value (including persistent);
# `--`; any short option such as -e; --environment and every other --env* spelling; an option
# not declared by the script, given twice, or missing its value; a positional argument; any
# argument containing a control character; and any other argument or option value that names
# an environment (local, emulator, course, persistent in any case), even the same one.
sc_parse_args() {
  local supported=$1 vopts=" $2 " fopts=" $3 "
  shift 3
  local -a args
  args=(${1+"$@"})
  local n=${#args[@]} i=0 a name val env_count=0 env_val="" lower
  # Pass 0: no argument (option, value or other) may contain a control character. Byte-range
  # strip, because bash 3.2 does not reliably match [[:cntrl:]] in case patterns.
  while ((i < n)); do
    a=${args[i]}
    [[ $(printf '%s' "$a" | tr -d '\000-\037\177') == "$a" ]] ||
      refuse "$EX_USAGE" control-character "argument $((i + 1)) contains a control character"
    i=$((i + 1))
  done
  i=0
  # Pass 1: shape checks and the environment argument.
  while ((i < n)); do
    a=${args[i]}
    case $a in
      --) refuse "$EX_USAGE" end-of-options "'--' is not accepted; an argument after it could hide an environment selector" ;;
      --env)
        ((i + 1 < n)) || refuse "$EX_USAGE" environment-missing-value "--env needs a value"
        env_count=$((env_count + 1))
        env_val=${args[i + 1]}
        i=$((i + 2))
        continue
        ;;
      --env=*)
        env_count=$((env_count + 1))
        env_val=${a#--env=}
        ;;
      --environment | --environment=* | --env?*)
        refuse "$EX_USAGE" environment-alias "only --env <env> or --env=<env> selects the environment"
        ;;
      -?*)
        case $a in --*) ;; *) refuse "$EX_USAGE" short-option "short options (for example -e) are not accepted" ;; esac
        ;;
    esac
    i=$((i + 1))
  done
  ((env_count > 0)) || refuse "$EX_USAGE" environment-missing "exactly one --env <local|emulator|course> is required"
  ((env_count == 1)) || refuse "$EX_USAGE" environment-repeated "--env was given $env_count times; give it exactly once"
  [[ -n $env_val ]] || refuse "$EX_USAGE" environment-empty "--env value is empty"
  lower=$(sc_lower "$env_val")
  case " $SC_APPROVED_ENVS " in
    *" $env_val "*) ;;
    *)
      if [[ $lower == persistent ]]; then
        refuse "$EX_USAGE" environment-not-approved "persistent is not an approved environment (human decision 2026-11-27); use course"
      elif [[ " $SC_APPROVED_ENVS " == *" $lower "* ]]; then
        refuse "$EX_USAGE" environment-case "environment names are lowercase exactly: $SC_APPROVED_ENVS"
      else
        refuse "$EX_USAGE" environment-unknown "approved environments: $SC_APPROVED_ENVS"
      fi
      ;;
  esac
  case " $supported " in
    *" $env_val "*) ;;
    *) refuse "$EX_USAGE" environment-unsupported "$SC_SCRIPT supports only: $supported" ;;
  esac
  SC_ENV=$env_val
  # Pass 2: declared options only.
  i=0
  while ((i < n)); do
    a=${args[i]}
    case $a in
      --env)
        i=$((i + 2))
        continue
        ;;
      --env=*)
        i=$((i + 1))
        continue
        ;;
      --?*) ;;
      *) refuse "$EX_USAGE" unexpected-argument "positional arguments are not accepted (argument $((i + 1)))" ;;
    esac
    name=${a#--}
    val=""
    local has_inline=0
    if [[ $name == *=* ]]; then
      val=${name#*=}
      name=${name%%=*}
      has_inline=1
    fi
    [[ $name =~ ^[a-z][a-z0-9-]*$ ]] || refuse "$EX_USAGE" unknown-option "malformed option name"
    if [[ $vopts == *" $name "* ]]; then
      if ((has_inline == 0)); then
        ((i + 1 < n)) || refuse "$EX_USAGE" option-missing-value "--$name needs a value"
        val=${args[i + 1]}
        i=$((i + 1))
      fi
    elif [[ $fopts == *" $name "* ]]; then
      ((has_inline == 0)) || refuse "$EX_USAGE" flag-with-value "--$name takes no value"
      val=1
    else
      refuse "$EX_USAGE" unknown-option "--$name is not an option of $SC_SCRIPT"
    fi
    [[ $SC_SEEN_OPTS != *" $name "* ]] || refuse "$EX_USAGE" option-repeated "--$name was given more than once"
    SC_SEEN_OPTS="$SC_SEEN_OPTS$name "
    lower=$(sc_lower "$val")
    case $lower in
      local | emulator | course | persistent)
        refuse "$EX_USAGE" environment-conflict "--$name names an environment; the environment is selected only by --env"
        ;;
    esac
    printf -v "SC_OPT_${name//-/_}" '%s' "$val"
    i=$((i + 1))
  done
}

# sc_has NAME: true when the option was given.
sc_has() { [[ $SC_SEEN_OPTS == *" $1 "* ]]; }
# sc_opt NAME [DEFAULT]: the option value, the default, or a refusal when neither exists.
sc_opt() {
  local var="SC_OPT_${1//-/_}"
  if sc_has "$1"; then
    printf '%s' "${!var}"
  elif (($# > 1)); then
    printf '%s' "$2"
  else
    refuse "$EX_USAGE" option-required "--$1 is required"
  fi
}
sc_forbid() {
  local name
  for name in "$@"; do
    ! sc_has "$name" || refuse "$EX_USAGE" option-not-applicable "--$name does not apply here"
  done
}

# ---- environment isolation ---------------------------------------------------------------------

# Loopback URL: http(s)://localhost or 127.d.d.d, optional :port and plain path.
sc_is_loopback_url() {
  local url=$1 port
  [[ $url =~ ^https?://(localhost|127\.([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3}))(:([0-9]{1,5}))?(/[A-Za-z0-9._~/-]*)?$ ]] || return 1
  if [[ ${BASH_REMATCH[1]} != localhost ]]; then
    ((10#${BASH_REMATCH[2]} <= 255 && 10#${BASH_REMATCH[3]} <= 255 && 10#${BASH_REMATCH[4]} <= 255)) || return 1
  fi
  port=${BASH_REMATCH[6]}
  if [[ -n $port ]]; then
    ((10#$port >= 1 && 10#$port <= 65535)) || return 1
  fi
  return 0
}

# Local and emulator: drop every AWS_* variable and profile selector, force dummy non-secret
# credentials, empty config files, the fixed Region and a loopback endpoint. This script-level
# isolation is the primary control (the guard is a backstop).
sc_isolate_aws() {
  local endpoint=$1 v
  sc_is_loopback_url "$endpoint" || refuse "$EX_ENV" endpoint-not-loopback "$SC_ENV endpoints must be http(s)://localhost or 127.x.x.x"
  # The AWS SDK for Java v2 reads aws.* system properties before environment variables, so a
  # -Daws. option in a JVM option variable could select real credentials or endpoints.
  for v in JAVA_TOOL_OPTIONS SBT_OPTS JAVA_OPTS _JAVA_OPTIONS JDK_JAVA_OPTIONS; do
    [[ ${!v-} != *-Daws.* ]] || refuse "$EX_ENV" java-aws-properties "$v sets -Daws.* system properties; unset it for $SC_ENV"
  done
  for v in $(compgen -e); do
    case $v in
      AWS_* | SCHOLARCHAIN_AWS_READONLY_PROFILE | BOTO_CONFIG | BOTO3_*) unset "$v" ;;
    esac
  done
  export AWS_CONFIG_FILE=/dev/null
  export AWS_SHARED_CREDENTIALS_FILE=/dev/null
  export AWS_ACCESS_KEY_ID=scholarchainlocaldummy
  export AWS_SECRET_ACCESS_KEY=scholarchain-local-dummy-not-a-secret
  export AWS_REGION=$SC_REGION AWS_DEFAULT_REGION=$SC_REGION
  export AWS_EC2_METADATA_DISABLED=true
  export AWS_ENDPOINT_URL=$endpoint
  export AWS_PAGER=""
  export AWS_MAX_ATTEMPTS=1
  SC_ENDPOINT=$endpoint
}

# Course: real AWS in us-east-1 only, never through an endpoint override.
sc_course_preflight() {
  local v
  for v in $(compgen -e); do
    case $v in
      AWS_ENDPOINT_URL*) refuse "$EX_ENV" endpoint-override "course refuses AWS endpoint overrides ($v)" ;;
    esac
  done
  if [[ -n ${AWS_REGION-} && $AWS_REGION != "$SC_REGION" ]] || [[ -n ${AWS_DEFAULT_REGION-} && $AWS_DEFAULT_REGION != "$SC_REGION" ]]; then
    refuse "$EX_ENV" region-mismatch "course runs only in $SC_REGION"
  fi
  export AWS_REGION=$SC_REGION AWS_DEFAULT_REGION=$SC_REGION AWS_PAGER=""
  if [[ -n ${SCHOLARCHAIN_EXPECTED_ACCOUNT_ID-} && ! $SCHOLARCHAIN_EXPECTED_ACCOUNT_ID =~ ^[0-9]{12}$ ]]; then
    refuse "$EX_ENV" expected-account-malformed "SCHOLARCHAIN_EXPECTED_ACCOUNT_ID must be 12 digits"
  fi
}

# sc_prepare_env [ENDPOINT_OPTION_VALUE]: apply the per-environment isolation.
sc_prepare_env() {
  local endpoint=${1-}
  case $SC_ENV in
    local) sc_isolate_aws "${endpoint:-$SC_LOCAL_NULL_ENDPOINT}" ;;
    emulator)
      [[ -n $endpoint ]] || refuse "$EX_USAGE" endpoint-required "emulator needs --endpoint-url http://localhost:<port> or http://127.0.0.1:<port>"
      sc_isolate_aws "$endpoint"
      ;;
    course)
      [[ -z $endpoint ]] || refuse "$EX_USAGE" endpoint-not-applicable "course never takes an endpoint override"
      sc_course_preflight
      ;;
    *) fail "$EX_FAILED" internal "environment not parsed" ;;
  esac
  step "environment env=$SC_ENV"
}

# ---- bounded execution -------------------------------------------------------------------------

# sc_bounded SECONDS COMMAND...: run with a hard timeout; exit 75 on timeout.
sc_bounded() {
  local secs=$1 status=0
  shift
  need timeout
  timeout -k 10 "$secs" "$@" || status=$?
  if ((status == 124 || status == 137)); then
    fail "$EX_TIMEOUT" timeout "a bounded operation exceeded ${secs}s: ${1##*/} ${2-}"
  fi
  return "$status"
}

# AWS CLI. Reads may retry (idempotent); writes get one attempt.
sc_aws_read() {
  if [[ $SC_ENV == course ]]; then
    AWS_MAX_ATTEMPTS=3 AWS_RETRY_MODE=standard AWS_IGNORE_CONFIGURED_ENDPOINT_URLS=true \
      sc_bounded 60 aws --no-cli-pager --region "$SC_REGION" --cli-connect-timeout 5 --cli-read-timeout 20 "$@"
  else
    AWS_MAX_ATTEMPTS=1 sc_bounded 30 aws --no-cli-pager --region "$SC_REGION" --endpoint-url "$SC_ENDPOINT" \
      --cli-connect-timeout 3 --cli-read-timeout 10 "$@"
  fi
}
sc_aws_write() {
  [[ $SC_ENV == course ]] || fail "$EX_FAILED" internal "AWS writes run only in course"
  AWS_MAX_ATTEMPTS=1 AWS_IGNORE_CONFIGURED_ENDPOINT_URLS=true \
    sc_bounded 120 aws --no-cli-pager --region "$SC_REGION" --cli-connect-timeout 5 --cli-read-timeout 60 "$@"
}

# Emulator identity check: only placeholder accounts are accepted.
sc_emulator_identity() {
  local account
  [[ $SC_ENV == emulator || $SC_ENV == local ]] || fail "$EX_FAILED" internal "identity check is for local/emulator"
  account=$(sc_aws_read sts get-caller-identity --query Account --output text) ||
    fail "$EX_UNAVAILABLE" emulator-unreachable "STS at $SC_ENDPOINT did not answer"
  if [[ " $SC_EMULATOR_ACCOUNTS " == *" $account "* ]]; then
    pass "emulator-identity account=$account"
  elif [[ $account =~ ^[0-9]{12}$ ]]; then
    refuse "$EX_ENV" real-aws-account "the $SC_ENV endpoint resolved to a 12-digit account that is not an emulator placeholder"
  else
    refuse "$EX_ENV" identity-unrecognized "STS returned an unrecognized account value"
  fi
}

# ---- JDK 17 for sbt (Hadoop fails on Java 23+; sbt otherwise picks up any newer default JDK) ---

sc_java_major() { # $1 java binary -> major version
  "$1" -version 2>&1 | sed -nE '1s/^[^"]*"(1\.)?([0-9]+).*$/\2/p'
}
# Sets and exports JAVA_HOME to a JDK 17: an existing JAVA_HOME must be 17; otherwise macOS
# /usr/libexec/java_home -v 17; otherwise the java on PATH must be 17. Refuses anything else.
sc_java17() {
  local home=""
  if [[ -n ${JAVA_HOME-} ]]; then
    home=$JAVA_HOME
  elif [[ -x /usr/libexec/java_home ]]; then
    home=$(/usr/libexec/java_home -v 17 2>/dev/null) || home=""
  elif command -v java >/dev/null 2>&1; then
    home=$(cd -- "$(dirname -- "$(command -v java)")/.." && pwd -P)
  fi
  [[ -n $home && -x $home/bin/java ]] ||
    refuse "$EX_PRECONDITION" jdk17-missing "a JDK 17 is required; install one or set JAVA_HOME to it"
  [[ $(sc_java_major "$home/bin/java") == 17 ]] ||
    refuse "$EX_PRECONDITION" jdk-version "JAVA_HOME must be a JDK 17 (the build targets release 17; Hadoop fails on Java 23+)"
  export JAVA_HOME=$home
  export PATH="$home/bin:$PATH"
  step "jdk version=17 java_home=$home"
}

# ---- repository state --------------------------------------------------------------------------

sc_git() {
  GIT_OPTIONAL_LOCKS=0 GIT_PAGER=cat git -C "$SC_ROOT" -c core.fsmonitor=false -c core.hooksPath=/dev/null \
    -c diff.external= --no-pager "$@"
}
# Prints HEAD; refuses a dirty tree (tracked changes or untracked, non-ignored files). New,
# untracked evidence files that these scripts themselves create (deployment and release records,
# raw experiment results) are the only exception, so one stage's record does not block the next.
sc_dirty_paths() {
  local status
  status=$(sc_git status --porcelain=v1 --untracked-files=all) || fail "$EX_UNAVAILABLE" git-status "git status failed"
  printf '%s\n' "$status" | grep -Ev '^\?\? (reports/deployments/|reports/releases/|experiments/results/)[A-Za-z0-9._/-]+$' | grep -v '^$' || true
}
sc_clean_revision() {
  local status revision
  status=$(sc_dirty_paths)
  [[ -z $status ]] || refuse "$EX_PRECONDITION" dirty-tree "the working tree must be clean (commit or remove changes first)"
  revision=$(sc_git rev-parse --verify HEAD^{commit})
  [[ $revision =~ ^[a-f0-9]{40}$ ]] || fail "$EX_FAILED" revision "HEAD is not a full SHA-1 commit"
  printf '%s\n' "$revision"
}
sc_revision_or_dirty() {
  local revision
  revision=$(sc_git rev-parse --verify HEAD^{commit})
  if [[ -n $(sc_dirty_paths) ]]; then
    printf '%s-dirty\n' "$revision"
  else
    printf '%s\n' "$revision"
  fi
}

sc_utc() { date -u +%Y-%m-%dT%H:%M:%SZ; }
sc_stamp() { date -u +%Y%m%dT%H%M%SZ; }
sc_nonce() { od -An -N6 -tx1 /dev/urandom | tr -d ' \n'; }
sha256() { shasum -a 256 -- "$1" | cut -d' ' -f1; }
sc_abs() { printf '%s/%s\n' "$(cd -- "$(dirname -- "$1")" && pwd -P)" "${1##*/}"; }
sc_outside_repo() {
  case $1 in "$SC_ROOT" | "$SC_ROOT"/*) return 1 ;; esac
}

# A regular, non-symlink file and an independently recorded SHA-256 that must match it.
approved_plan() {
  local file=$1 checksum=$2
  [[ $checksum =~ ^[a-f0-9]{64}$ ]] || refuse "$EX_APPROVAL" approval-malformed "the approved checksum must be 64 lowercase hex characters"
  [[ -f $file && ! -L $file ]] || refuse "$EX_APPROVAL" plan-missing "a saved plan file is required"
  [[ $(sha256 "$file") == "$checksum" ]] || refuse "$EX_APPROVAL" approval-mismatch "the plan does not match the independently recorded SHA-256"
  pass "plan-approved sha256=$checksum"
}

# Record directories must be real directories inside the repository (no symlinked components).
sc_check_record_root() {
  local d=$1 rel part path=$SC_ROOT
  rel=${d#"$SC_ROOT"/}
  [[ $rel != "$d" ]] || fail "$EX_FAILED" record-root "record directory outside the repository"
  local IFS=/
  for part in $rel; do
    path=$path/$part
    [[ ! -L $path ]] || refuse "$EX_PRECONDITION" record-symlink "record path component is a symlink"
  done
}

# ---- Terraform (read-only use only: init, plan, show, output) ----------------------------------

readonly SC_TF_DIR="$SC_ROOT/infra/terraform"
# The approved script environment `course` maps to the existing Terraform environment `course`
# (environments/course.tfvars, var.environment = "course", state key scholarchain/course/...).
# `persistent` stays a Terraform-only value that no script selects (Part 2a reconciliation).
sc_tf_environment() {
  case $SC_ENV in
    course) printf 'course\n' ;;
    *) refuse "$EX_USAGE" environment-unsupported "Terraform is used only for course" ;;
  esac
}
sc_tf_env_guard() {
  local v
  for v in $(compgen -e); do
    case $v in
      TF_CLI_CONFIG_FILE) ;;
      TF_CLI_* | TF_VAR_* | TF_WORKSPACE | TF_DATA_DIR | TF_INPUT)
        refuse "$EX_ENV" terraform-environment "unset $v; Terraform inputs come only from reviewed files"
        ;;
    esac
  done
  export TF_IN_AUTOMATION=1
}
tf() {
  sc_tf_env_guard
  # Publish recovery may select a validated artifact worktree after sourcing this library.
  sc_bounded 900 terraform -chdir="$SC_ROOT/infra/terraform" "$@"
}
tf_output() { tf output -json "$1"; }
tf_plan_json() { tf show -json "$1"; }

# Course account: the AWS identity must equal the Terraform account (and the optional expected ID).
match_account() {
  local expected actual
  expected=$(tf_output account_id | jq -er 'select(test("^[0-9]{12}$"))') ||
    fail "$EX_UNAVAILABLE" terraform-output "the initialized course state has no account_id output"
  actual=$(sc_aws_read sts get-caller-identity --query Account --output text) ||
    fail "$EX_UNAVAILABLE" sts "STS get-caller-identity failed"
  [[ $actual == "$expected" ]] || refuse "$EX_ENV" account-mismatch "the AWS identity is not the Terraform course account"
  if [[ -n ${SCHOLARCHAIN_EXPECTED_ACCOUNT_ID-} && $actual != "$SCHOLARCHAIN_EXPECTED_ACCOUNT_ID" ]]; then
    refuse "$EX_ENV" account-mismatch "the AWS identity is not SCHOLARCHAIN_EXPECTED_ACCOUNT_ID"
  fi
  [[ $(tf_output environment | jq -er '.') == course ]] || refuse "$EX_ENV" state-environment "the initialized state is not the course environment"
  pass "account-verified region=$SC_REGION"
  SC_ACCOUNT=$actual
}

# The plan's own variables must be course, this account and (optionally) a revision.
sc_plan_matches() {
  local plan=$1 revision=${2-}
  tf_plan_json "$plan" | jq -e --arg account "$SC_ACCOUNT" --arg revision "$revision" '
    .variables.environment.value == "course" and .variables.account_id.value == $account and
    ($revision == "" or .variables.artifact_revision.value == $revision)
  ' >/dev/null || refuse "$EX_APPROVAL" plan-scope "the approved plan is not for this course account and revision"
}

# ---- spend ceiling (course) --------------------------------------------------------------------
#
# The $25 gross ceiling before credits is checked against the human's existing AWS Budget named
# by SCHOLARCHAIN_BUDGET_NAME. The budget must measure cumulative gross account spend for the
# whole course: TimeUnit ANNUALLY or CUSTOM with TimePeriod.Start on or before the course start
# (SC_COURSE_START, the same instant as the Terraform budget_start default) and an end after
# today, so it never resets mid-course (a MONTHLY budget would reset on 1 December); no
# CostFilters; IncludeCredit and IncludeRefund false. Its limit must be at most 25 USD, the actual
# spend must be reported (never assumed to be 0), and actual spend plus the declared per-run
# bound must stay within the limit. Budget data lags actual usage by hours; this is a gate, not a
# cap.
readonly SC_SPEND_CEILING_USD=25
readonly SC_COURSE_START=2026-11-01
sc_spend_gate() {
  local max_run=$1 budget limit unit actual include_credit start end
  [[ $max_run =~ ^[0-9]+(\.[0-9]{1,2})?$ ]] || refuse "$EX_USAGE" cost-bound-malformed "--max-run-cost-usd must be a number such as 2.50"
  awk -v m="$max_run" -v c="$SC_SPEND_CEILING_USD" 'BEGIN { exit !(m > 0 && m <= c) }' ||
    refuse "$EX_PRECONDITION" cost-bound "--max-run-cost-usd must be above 0 and at most $SC_SPEND_CEILING_USD"
  [[ -n ${SCHOLARCHAIN_BUDGET_NAME-} && $SCHOLARCHAIN_BUDGET_NAME =~ ^[A-Za-z0-9._:-]{1,100}$ ]] ||
    refuse "$EX_PRECONDITION" budget-unset "set SCHOLARCHAIN_BUDGET_NAME to the existing \$25 course budget"
  budget=$(sc_aws_read budgets describe-budget --account-id "$SC_ACCOUNT" --budget-name "$SCHOLARCHAIN_BUDGET_NAME" --output json) ||
    refuse "$EX_PRECONDITION" budget-unreadable "the course budget could not be read; the ceiling cannot be verified"
  limit=$(jq -er '.Budget.BudgetLimit.Amount' <<<"$budget")
  unit=$(jq -er '.Budget.BudgetLimit.Unit' <<<"$budget")
  actual=$(jq -er '.Budget.CalculatedSpend.ActualSpend.Amount | select(type == "string" and test("^[0-9]+(\\.[0-9]+)?$"))' <<<"$budget") ||
    refuse "$EX_PRECONDITION" budget-spend-missing "the budget reports no actual spend; the ceiling cannot be verified"
  # tostring, not `// default`: jq's // also replaces false.
  include_credit=$(jq -r '.Budget.CostTypes.IncludeCredit | tostring' <<<"$budget")
  [[ $unit == USD ]] || refuse "$EX_PRECONDITION" budget-unit "the budget is not in USD"
  [[ $include_credit == false ]] || refuse "$EX_PRECONDITION" budget-nets-credits "the budget must exclude credits to measure gross spend"
  [[ $(jq -r '.Budget.CostTypes.IncludeRefund | tostring' <<<"$budget") == false ]] ||
    refuse "$EX_PRECONDITION" budget-nets-refunds "the budget must exclude refunds to measure gross spend"
  jq -e '(.Budget.CostFilters // {}) | length == 0' <<<"$budget" >/dev/null ||
    refuse "$EX_PRECONDITION" budget-filtered "the budget must cover the whole account (no CostFilters)"
  jq -e '.Budget.TimeUnit == "ANNUALLY" or .Budget.TimeUnit == "CUSTOM"' <<<"$budget" >/dev/null ||
    refuse "$EX_PRECONDITION" budget-time-unit "the budget must be ANNUALLY or CUSTOM so it does not reset during the course"
  start=$(jq -r '.Budget.TimePeriod.Start // ""' <<<"$budget" | cut -c1-10)
  end=$(jq -r '.Budget.TimePeriod.End // ""' <<<"$budget" | cut -c1-10)
  [[ $start =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ && ! $start > $SC_COURSE_START ]] ||
    refuse "$EX_PRECONDITION" budget-period "the budget period must start on or before $SC_COURSE_START"
  [[ $end =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ && $end > $(date -u +%Y-%m-%d) ]] ||
    refuse "$EX_PRECONDITION" budget-period "the budget period must end after today"
  awk -v l="$limit" -v c="$SC_SPEND_CEILING_USD" 'BEGIN { exit !(l + 0 <= c + 0) }' ||
    refuse "$EX_PRECONDITION" budget-limit "the budget limit exceeds the \$$SC_SPEND_CEILING_USD ceiling"
  awk -v a="$actual" -v m="$max_run" -v l="$limit" 'BEGIN { exit !(a + m <= l + 0) }' ||
    refuse "$EX_PRECONDITION" spend-ceiling "actual spend plus this run's bound would exceed the budget limit"
  pass "spend-gate actual_usd=$actual run_bound_usd=$max_run limit_usd=$limit"
  SC_ACTUAL_SPEND=$actual
}

# ---- ECS verification (course, read-only) ------------------------------------------------------

# verify_services REVISION CLUSTER REPOSITORIES_JSON EXPECTED_COUNTS_JSON
# Each role must be ACTIVE with exactly the expected desired count, running == desired, a single
# completed deployment and the immutable revision image. Prints one TSV line per role:
# role, task definition ARN, image.
verify_services() {
  local revision=$1 cluster=$2 repositories=$3 counts=$4 role expected actual task want details running desired attempt
  for role in query jobs read; do
    expected=$(jq -er --arg role "$role" '.[$role]' <<<"$repositories"):$revision
    want=$(jq -er --arg role "$role" '.[$role]' <<<"$counts")
    for ((attempt = 1; attempt <= 24; attempt++)); do
      details=$(sc_aws_read ecs describe-services --cluster "$cluster" --services "$role" --output json)
      task=$(jq -er '.services[0] | select(.status == "ACTIVE") | .taskDefinition' <<<"$details") ||
        fail "$EX_FAILED" service-missing "$role is not an ACTIVE service"
      desired=$(jq -er '.services[0].desiredCount' <<<"$details")
      running=$(jq -er '.services[0].runningCount' <<<"$details")
      [[ $desired == "$want" ]] || fail "$EX_FAILED" desired-count "$role desired=$desired expected=$want"
      if [[ $running == "$desired" ]] &&
        jq -e '.services[0].deployments | length == 1 and .[0].rolloutState == "COMPLETED"' <<<"$details" >/dev/null; then
        actual=$(sc_aws_read ecs describe-task-definition --task-definition "$task" \
          --query 'taskDefinition.containerDefinitions[0].image' --output text)
        [[ $actual == "$expected" ]] || fail "$EX_FAILED" image-mismatch "$role serves a different image"
        break
      fi
      sleep 10
    done
    ((attempt <= 24)) || fail "$EX_TIMEOUT" service-unstable "$role did not stabilize within 240s"
    pass "service role=$role desired=$desired running=$running revision=$revision"
    printf '%s\t%s\t%s\n' "$role" "$task" "$actual" >>"$SC_TMP/services.tsv"
  done
}

# ECR digest for an immutable tag (one image, no failures).
ecr_digest() {
  local repository=$1 tag=$2
  sc_aws_read ecr describe-images --repository-name "$repository" --image-ids "imageTag=$tag" --output json |
    jq -er '.imageDetails | select(length == 1) | .[0].imageDigest | select(test("^sha256:[a-f0-9]{64}$"))'
}
