#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/phase12-common.sh"
need terraform jq shasum aws
[[ $# == 3 && ( $1 == --quiesce-course || $1 == --remove-retained-course ) ]] ||
  fail "usage: cleanup.sh --quiesce-course|--remove-retained-course REVIEWED_TFPLAN APPROVED_SHA256"
mode=$1
plan=$(absolute_path "$2")
approved_plan "$plan" "$3"
match_account
account=$(tf_output account_id | jq -er '.')
[[ $(tf_output environment | jq -er '.') == course ]] || fail "cleanup is restricted to the course environment"

tf show -json "$plan" | jq -e --arg account "$account" '
  .variables.environment.value == "course" and .variables.account_id.value == $account
' >/dev/null || fail "cleanup plan does not belong to the current course state"

if [[ $mode == --quiesce-course ]]; then
  tf show -json "$plan" | jq -e '
    ([.variables.enable_runtime.value, .variables.enable_emr.value, .variables.enable_neptune_writer.value] | all(. == false)) and
    ([.variables.service_desired_counts.value[]] | all(. == 0)) and
    any(.resource_changes[]?; .change.actions == ["delete"]) and
    all(.resource_changes[]? | select(.change.actions | index("delete"));
      .change.actions == ["delete"] and
      (.type | IN("aws_s3_bucket", "aws_s3vectors_vector_bucket", "aws_s3vectors_index",
        "aws_dynamodb_table", "aws_efs_file_system", "aws_neptune_cluster",
        "aws_ecr_repository", "aws_sqs_queue", "aws_kms_key", "aws_secretsmanager_secret") | not)) and
    all(.resource_changes[]?; (.change.actions | index("create")) == null)
  ' >/dev/null || fail "quiesce must remove runtime, EMR and the Neptune writer without replacing resources or removing durable data; keep an existing Neptune cluster enabled"
  step "quiesce-inventory"
else
  inventory=$(tf state list)
  if grep -Eq '^aws_(ecs_service\.role|emr_cluster\.pipeline|neptune_cluster_instance\.graph|lb\.ingress|vpc_endpoint\.interface|api_gateway_rest_api\.api|apigatewayv2_vpc_link\.rest)\[' <<<"$inventory"; then
    fail "quiesce course compute, ingress and private interface endpoints and independently verify removal before preparing retained-state cleanup"
  fi
  tf show -json "$plan" | jq -e '
    any(.resource_changes[]?; .change.actions == ["delete"]) and
    all(.resource_changes[]? | select(.change.actions != ["no-op"]); .change.actions == ["delete"])
  ' >/dev/null || fail "retained-state cleanup requires a deletion-only plan"
  step "retained-state-inventory"
fi
tf show -json "$plan" | jq -r '
  .resource_changes[] | select(.change.actions != ["no-op"]) |
  [.address, (.change.actions | join(","))] | @tsv
'
step "human-approval-required mode=$mode sha256=$3"
printf '%s\n' "Retain evidence exports and remote state. The designated human executes the reviewed plan separately."
