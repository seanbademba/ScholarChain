#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/phase12-common.sh"
need git terraform jq shasum aws
[[ $# == 4 && $1 =~ ^[a-f0-9]{40}$ && ( $2 == --inspect || $2 == --verify ) ]] ||
  fail "usage: rollback.sh PREVIOUS_GIT_SHA --inspect|--verify REVIEWED_TFPLAN APPROVED_SHA256"
revision=$1
clean_source >/dev/null
git -C "$repo_root" cat-file -e "$revision^{commit}"
plan=$(absolute_path "$3")
approved_plan "$plan" "$4"
match_account
account=$(tf_output account_id | jq -er '.')
environment=$(tf_output environment | jq -er '.')
# Rollback is a declared revision change ahead of human execution; retain Terraform ownership.
tf show -json "$plan" | jq -e --arg revision "$revision" --arg account "$account" --arg environment "$environment" '
  .variables.artifact_revision.value == $revision and .variables.account_id.value == $account and
  .variables.environment.value == $environment and
  all(.resource_changes[]? | select(.change.actions != ["no-op"]);
      .type == "aws_ecs_task_definition" or .type == "aws_ecs_service")
' >/dev/null || fail "rollback plan includes an unrelated change or wrong revision"
step "rollback-review revision=$revision"
tf show "$plan"
if [[ $2 == --verify ]]; then
  verify_revision "$revision" "$(tf_output ecs_cluster | jq -er '.')" "$(tf_output ecr_repositories)"
else
  step "human-action-required; confirm the previous immutable images exist and execute the reviewed revision plan outside this script"
fi
