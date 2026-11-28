#!/usr/bin/env bash
# Authenticated Terraform plan for the approved course environment. Never applies: the human
# reviews the saved plan, records its SHA-256 and runs the apply personally (decision 7).
#
# Writes, outside the repository only: the saved plan, <plan>.sha256 and <plan>.summary.json.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/plan.sh --env course --backend-config FILE --inputs FILE --out NEW.tfplan

  --backend-config  private S3 backend HCL outside the repository (key must be scholarchain/course/...)
  --inputs          private non-secret tfvars overlay outside the repository
  --out             new .tfplan path outside the repository (must not exist)

Environment (names only): AWS_PROFILE or other short-lived credentials for the planning role,
optional SCHOLARCHAIN_EXPECTED_ACCOUNT_ID. AWS_REGION, if set, must be us-east-1.
Only --env course is supported; local and emulator have no Terraform target.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "course" "backend-config inputs out" "" "$@"
sc_prepare_env
need terraform jq shasum aws git timeout
tf_env=$(sc_tf_environment)

backend=$(sc_opt backend-config)
inputs=$(sc_opt inputs)
plan=$(sc_opt out)
[[ -f $backend && ! -L $backend && -f $inputs && ! -L $inputs ]] ||
  refuse "$EX_USAGE" input-missing "the backend and inputs files must exist and must not be symlinks"
[[ $plan == *.tfplan && ! -e $plan && ! -L $plan ]] || refuse "$EX_USAGE" plan-path "choose a new .tfplan path"
backend=$(sc_abs "$backend")
inputs=$(sc_abs "$inputs")
plan=$(sc_abs "$plan")
for path in "$backend" "$inputs" "$plan"; do
  sc_outside_repo "$path" || refuse "$EX_USAGE" inside-repository "plan inputs and outputs stay outside version control"
done
# The course state key must be the course key, so a course plan can never read persistent state.
grep -Eq '^[[:space:]]*key[[:space:]]*=[[:space:]]*"scholarchain/course/[A-Za-z0-9._/-]+"[[:space:]]*$' "$backend" ||
  refuse "$EX_ENV" backend-key "the backend key must be scholarchain/course/<name>"

revision=$(sc_clean_revision)
step "backend-init environment=$tf_env revision=$revision"
tf init -input=false -lockfile=readonly -backend-config="$backend" >/dev/null ||
  fail "$EX_UNAVAILABLE" terraform-init "backend initialization failed"

step "plan environment=$tf_env"
status=0
tf plan -input=false -lock-timeout=60s -detailed-exitcode \
  -var-file="$SC_TF_DIR/environments/$tf_env.tfvars" -var-file="$inputs" \
  -var="environment=$tf_env" -out="$plan" || status=$?
[[ $status == 0 || $status == 2 ]] || fail "$EX_FAILED" terraform-plan "Terraform plan failed status=$status"
[[ $(sc_clean_revision) == "$revision" ]] || refuse "$EX_PRECONDITION" source-changed "the source changed during planning"

identity=$(sc_aws_read sts get-caller-identity --query Account --output text) ||
  fail "$EX_UNAVAILABLE" sts "STS get-caller-identity failed"
SC_ACCOUNT=$identity
if [[ -n ${SCHOLARCHAIN_EXPECTED_ACCOUNT_ID-} && $identity != "$SCHOLARCHAIN_EXPECTED_ACCOUNT_ID" ]]; then
  refuse "$EX_ENV" account-mismatch "the planning identity is not SCHOLARCHAIN_EXPECTED_ACCOUNT_ID"
fi
sc_plan_matches "$plan"

sc_tmpdir
tf_plan_json "$plan" >"$SC_TMP/plan.json"
checksum=$(sha256 "$plan")
step "plan-summary"
# Stateful types hold durable data or keys; any action on them needs explicit human attention.
jq -e --arg sha "$checksum" --arg revision "$revision" --arg account "$identity" --arg region "$SC_REGION" '
  def stateful: test("^aws_(s3_bucket|s3vectors_vector_bucket|s3vectors_index|dynamodb_table|efs_file_system|neptune_cluster|neptune_cluster_instance|ecr_repository|sqs_queue|kms_key|secretsmanager_secret|cloudwatch_log_group)$");
  [.resource_changes[]? | select(.change.actions != ["no-op"]) | {address, type, actions: .change.actions}] as $c |
  {
    schemaVersion: 1,
    planSha256: $sha,
    sourceRevision: $revision,
    planRevisionVariable: (.variables.artifact_revision.value // ""),
    environment: .variables.environment.value,
    account: $account,
    region: $region,
    terraformVersion: .terraform_version,
    add: ($c | map(select(.actions | index("create"))) | length),
    change: ($c | map(select(.actions == ["update"])) | length),
    remove: ($c | map(select(.actions | index("delete"))) | length),
    replacements: ($c | map(select((.actions | index("delete")) and (.actions | index("create")))) | map(.address)),
    stateful: ($c | map(select(.type | stateful)) | map({address, actions})),
    iam: ($c | map(select(.type | startswith("aws_iam_"))) | map({address, actions})),
    costDrivers: ($c | map(select(.type | test("^aws_(emr_cluster|neptune_cluster_instance|vpc_endpoint|lb|api_gateway_rest_api|kms_key|secretsmanager_secret|ecs_service|cloudtrail|efs_file_system)$"))) | map(.address)),
    serviceDesiredCounts: (.variables.service_desired_counts.value // null),
    flags: {
      enable_runtime: (.variables.enable_runtime.value // null),
      enable_emr: (.variables.enable_emr.value // null),
      enable_neptune: (.variables.enable_neptune.value // null),
      enable_neptune_writer: (.variables.enable_neptune_writer.value // null)
    }
  }' "$SC_TMP/plan.json" >"$plan.summary.json"
printf '%s  %s\n' "$checksum" "${plan##*/}" >"$plan.sha256"
jq -c '{add, change, remove, replacements: (.replacements | length), stateful: (.stateful | length), iam: (.iam | length)}' "$plan.summary.json"
step "plan-review-required sha256=$checksum summary=$plan.summary.json"
printf '%s\n' "Review the full plan privately, record the SHA-256 independently, and execute it yourself only after sign-off."
done_ok "sha256=$checksum revision=$revision"
