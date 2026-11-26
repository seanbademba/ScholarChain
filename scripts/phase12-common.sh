#!/usr/bin/env bash
set -euo pipefail
umask 077

repo_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
terraform_dir="$repo_root/infra/terraform"

step() { printf 'STEP %s\n' "$*"; }
fail() { printf 'FAILED %s\n' "$*" >&2; exit 1; }
trap 'printf "FAILED %s line=%s\n" "${0##*/}" "$LINENO" >&2' ERR

need() {
  for tool in "$@"; do
    command -v "$tool" >/dev/null || fail "required command missing: $tool"
  done
}

absolute_path() { printf "%s/%s\n" "$(cd -- "$(dirname -- "$1")" && pwd -P)" "${1##*/}"; }

sha256() { shasum -a 256 -- "$1" | cut -d' ' -f1; }
tf() { terraform -chdir="$terraform_dir" "$@"; }
tf_output() { tf output -json "$1"; }

aws_cli() {
  AWS_PAGER="" AWS_MAX_ATTEMPTS=2 AWS_IGNORE_CONFIGURED_ENDPOINT_URLS=true \
    aws --no-cli-pager --region us-east-1 --cli-connect-timeout 5 --cli-read-timeout 15 "$@"
}

clean_source() {
  [[ -z $(git -C "$repo_root" status --porcelain --untracked-files=normal) ]] ||
    fail "source tree must be clean"
  git -C "$repo_root" rev-parse HEAD
}

match_account() {
  local expected actual
  expected=$(tf_output account_id | jq -er 'select(test("^[0-9]{12}$"))')
  actual=$(aws_cli sts get-caller-identity --query Account --output text)
  [[ $actual == "$expected" ]] || fail "AWS identity does not match the Terraform account"
}

approved_plan() {
  local file=$1 checksum=$2
  [[ -f $file && ! -L $file && $checksum =~ ^[a-f0-9]{64}$ ]] ||
    fail "a saved plan and independently recorded SHA-256 approval are required"
  [[ $(sha256 "$file") == "$checksum" ]] || fail "approved plan checksum mismatch"
}

verify_revision() {
  local revision=$1 cluster=$2 repositories=$3 role expected actual task last count details running
  for role in query jobs read; do
    expected=$(jq -er --arg role "$role" '.[$role]' <<<"$repositories"):$revision
    for ((last=1; last<=18; last++)); do
      details=$(aws_cli ecs describe-services --cluster "$cluster" --services "$role" --output json)
      task=$(jq -er '.services[0] | select(.status == "ACTIVE") | .taskDefinition' <<<"$details")
      count=$(jq -er '.services[0].desiredCount' <<<"$details")
      running=$(jq -er '.services[0].runningCount' <<<"$details")
      [[ $count == 1 ]] || fail "$role desired task count is outside the bounded live target"
      if [[ $running == "$count" ]] &&
          jq -e '.services[0].deployments | length == 1 and .[0].rolloutState == "COMPLETED"' <<<"$details" >/dev/null; then
        actual=$(aws_cli ecs describe-task-definition --task-definition "$task" \
          --query 'taskDefinition.containerDefinitions[0].image' --output text)
        [[ $actual == "$expected" ]] || fail "$role is serving a different immutable image"
        break
      fi
      sleep 5
    done
    (( last <= 18 )) || fail "$role did not stabilize within the bounded polling window"
    step "revision-verified role=$role sha=$revision task=$task"
  done
}
