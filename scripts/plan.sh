#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/phase12-common.sh"
need terraform jq shasum
[[ $# == 4 ]] || fail "usage: plan.sh BACKEND_CONFIG course|persistent INPUTS_TFVARS OUTPUT_TFPLAN"
backend=$1 environment=$2 variables=$3 plan=$4
[[ $environment == course || $environment == persistent ]] || fail "unknown environment"
[[ -f $backend && -f $variables ]] || fail "backend and input files must exist"
[[ $plan == *.tfplan && ! -e $plan && ! -L $plan ]] || fail "choose a new .tfplan path"
backend="$(cd -- "$(dirname -- "$backend")" && pwd -P)/${backend##*/}"
variables="$(cd -- "$(dirname -- "$variables")" && pwd -P)/${variables##*/}"
plan="$(cd -- "$(dirname -- "$plan")" && pwd -P)/${plan##*/}"
step "backend-init environment=$environment"
tf init -input=false -lockfile=readonly -backend-config="$backend"
step "plan environment=$environment"
status=0
tf plan -input=false -lock-timeout=30s -detailed-exitcode \
  -var-file="$terraform_dir/environments/$environment.tfvars" -var-file="$variables" \
  -var="environment=$environment" -out="$plan" || status=$?
[[ $status == 0 || $status == 2 ]] || fail "Terraform plan failed status=$status"
step "plan-summary"
tf show -json "$plan" | jq -e '[
  .resource_changes[]? | select(.change.actions != ["no-op"]) |
  {address, type, actions: .change.actions}
] | {
  add: (map(select(.actions | index("create"))) | length),
  change: (map(select(.actions | index("update"))) | length),
  destroy: (map(select(.actions | index("delete"))) | length),
  replacements: map(select(.actions | index("delete") and index("create"))),
  potential_cost: map(select(.type | test("^aws_(emr_cluster|neptune_cluster_instance|vpc_endpoint|lb|api_gateway_rest_api|kms_key|secretsmanager_secret|ecs_service|cloudtrail|efs_file_system)$"))),
  iam: map(select(.type | startswith("aws_iam_")))
}'
step "plan-review-required sha256=$(sha256 "$plan")"
