#!/usr/bin/env bash
# HUMAN-ONLY cleanup gate for the course environment (every agent is blocked from running it).
# This script never deletes anything and never executes a plan. It inventories what a reviewed
# Terraform plan would remove and what must be retained, prints a residual-resource and cost
# report, and requires a distinct human confirmation before it states that a reviewed plan is
# ready for the human to execute with the Terraform CLI outside this script.
#
# Note: the --confirm phrase is derivable from the plan SHA-256 and the account ID. It is a
# deliberate-typing step against accidents, not a separate authorization; the authorization is the
# human reviewing the plan and executing it personally.
#
# Modes:
#   inventory       read-only: Terraform-managed addresses, tagged residual resources still
#                   billing (compute, ingress, endpoints, public IPv4, volumes, snapshots), retained
#                   evidence, and an hourly cost estimate; --cost-explorer adds month-to-date gross
#                   spend excluding credits (Cost Explorer bills USD 0.01 per request)
#   quiesce         verifies a reviewed quiesce plan: runtime, ingress, EMR and the Neptune writer
#                   are removed, every desired count is 0, nothing is created or replaced, and no
#                   durable store is removed (the Neptune cluster, buckets, tables, vectors, EFS,
#                   registries, queues, keys and secrets stay)
#   retire-retained verifies a reviewed deletion-only plan for retained state after quiesce was
#                   verified; every durable deletion must be listed in --acknowledge-data-loss,
#                   and an evidence archive must exist first
#
# Retained by policy in every mode: the remote state backend (outside this stack), the evidence
# under reports/ and docs/, CloudWatch logs until their retention expires, and any KMS key that
# retained data or queued messages still need.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/cleanup.sh --env course --mode inventory [--cost-explorer]
       scripts/cleanup.sh --env course --mode quiesce --plan FILE --plan-sha256 HEX --confirm PHRASE
                          [--acknowledge-data-loss LOG_GROUP_ADDRESS[,...]]
       scripts/cleanup.sh --env course --mode retire-retained --plan FILE --plan-sha256 HEX --confirm PHRASE
                          --acknowledge-data-loss ADDRESS[,ADDRESS...]

  --confirm  the distinct human confirmation: <mode>-<first 16 hex of the plan SHA-256>-<last 4
             digits of the account ID>; it is separate from the plan checksum approval
  --acknowledge-data-loss  every durable resource address the plan deletes, comma-separated,
             exactly (retire-retained only)

Environment (names only): AWS_PROFILE or other short-lived course credentials,
optional SCHOLARCHAIN_EXPECTED_ACCOUNT_ID. Requires an initialized course backend.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "course" "mode plan plan-sha256 confirm acknowledge-data-loss" "cost-explorer" "$@"
mode=$(sc_opt mode)
case $mode in
  inventory) sc_forbid plan plan-sha256 confirm acknowledge-data-loss ;;
  quiesce) sc_forbid cost-explorer ;;
  retire-retained) sc_forbid cost-explorer ;;
  *) refuse "$EX_USAGE" unknown-mode "mode must be inventory, quiesce or retire-retained" ;;
esac
sc_prepare_env
need terraform jq shasum aws git timeout
sc_tmpdir
source_revision=$(sc_clean_revision)
match_account
tf state list >"$SC_TMP/state.txt"

# Types that hold durable data, keys or images. Removing them is data loss.
durable_re='^aws_(s3_bucket|s3vectors_vector_bucket|s3vectors_index|dynamodb_table|efs_file_system|neptune_cluster|ecr_repository|sqs_queue|kms_key|secretsmanager_secret|cloudwatch_log_group)$'
plan_sha=""
# Addresses that bill by the hour while they exist.
hourly_re='^(aws_ecs_service\.role|aws_emr_cluster\.pipeline|aws_neptune_cluster_instance\.graph|aws_lb\.ingress|aws_vpc_endpoint\.interface|aws_api_gateway_rest_api\.api|aws_apigatewayv2_vpc_link\.rest)\['

inventory() {
  step "inventory terraform-managed=$(wc -l <"$SC_TMP/state.txt" | tr -d ' ')"
  printf 'hourly-billing (quiesce targets):\n'
  grep -E "$hourly_re" "$SC_TMP/state.txt" | sed 's/^/  /' || printf '  none\n'
  printf 'durable (retained until a separately reviewed retirement):\n'
  grep -E '^aws_(s3_bucket|s3vectors_vector_bucket|s3vectors_index|dynamodb_table|efs_file_system|neptune_cluster|ecr_repository|sqs_queue|kms_key|secretsmanager_secret|cloudwatch_log_group)\.' \
    "$SC_TMP/state.txt" | sed 's/^/  /' || printf '  none\n'
  printf 'retained evidence (never removed by cleanup):\n'
  printf '  remote Terraform state backend (outside this stack)\n'
  printf '  %s\n' "reports/releases archives: $(find "$SC_ROOT/reports/releases/course" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | wc -l | tr -d ' ')"
  printf '  %s\n' "reports/deployments records: $(find "$SC_ROOT/reports/deployments/course" -maxdepth 1 -type f 2>/dev/null | wc -l | tr -d ' ')"
  printf '  CloudWatch log groups /scholarchain/course/* (7-day retention)\n'

  step "residual-resources tag Project=ScholarChain Environment=course"
  sc_aws_read resourcegroupstaggingapi get-resources --tag-filters Key=Project,Values=ScholarChain Key=Environment,Values=course \
    --output json >"$SC_TMP/tagged.json"
  jq -r '.ResourceTagMappingList[].ResourceARN | split(":") | .[2] + " " + (.[5:] | join(":"))' "$SC_TMP/tagged.json" |
    awk '{ c[$1]++ } END { for (k in c) printf "  %s %d\n", k, c[k] }' | LC_ALL=C sort
  running_tasks=0
  if grep -q '^aws_ecs_cluster\.services$' "$SC_TMP/state.txt"; then
    cluster=$(tf_output ecs_cluster | jq -er '.')
    running_tasks=$(sc_aws_read ecs list-tasks --cluster "$cluster" --desired-status RUNNING --output json | jq '.taskArns | length')
  fi
  emr_active=$(sc_aws_read emr list-clusters --active --output json | jq '[.Clusters[] | select(.Name | startswith("scholarchain-course"))] | length')
  writers=$(grep -cE '^aws_neptune_cluster_instance\.graph\[' "$SC_TMP/state.txt" || true)
  endpoints=$(sc_aws_read ec2 describe-vpc-endpoints --filters Name=tag:Project,Values=ScholarChain Name=tag:Environment,Values=course \
    Name=vpc-endpoint-type,Values=Interface --output json | jq '[.VpcEndpoints[] | select(.State != "deleted") | (.SubnetIds | length)] | add // 0')
  albs=$(grep -cE '^aws_lb\.ingress\[' "$SC_TMP/state.txt" || true)
  volumes=$(sc_aws_read ec2 describe-volumes --filters Name=status,Values=available Name=tag:Project,Values=ScholarChain --output json | jq '.Volumes | length')
  addresses=$(sc_aws_read ec2 describe-addresses --filters Name=tag:Project,Values=ScholarChain --output json | jq '.Addresses | length')
  snapshots=$(sc_aws_read neptune describe-db-cluster-snapshots --snapshot-type manual --output json |
    jq '[.DBClusterSnapshots[] | select(.DBClusterIdentifier | startswith("scholarchain-course"))] | length')
  printf 'residual: running_ecs_tasks=%s active_emr_clusters=%s neptune_writers=%s interface_endpoint_azs=%s albs=%s unattached_volumes=%s elastic_ips=%s neptune_manual_snapshots=%s\n' \
    "$running_tasks" "$emr_active" "$writers" "$endpoints" "$albs" "$volumes" "$addresses" "$snapshots"
  # Planning rates from docs/agent-runs/phase-12/deployment-readiness.md (published example
  # rates, USD, before credits). Metered charges (storage, requests, logs, inference) are extra.
  awk -v t="$running_tasks" -v e="$emr_active" -v w="$writers" -v ep="$endpoints" -v a="$albs" -v ip="$addresses" 'BEGIN {
    hourly = t * 0.0247 + e * 2 * 0.24 + w * 0.10 + ep * 0.01 + a * (0.0225 + 2 * 0.005) + ip * 0.005
    printf "cost-estimate hourly_usd=%.3f daily_usd=%.2f (EMR counted at 2 nodes; metered charges excluded)\n", hourly, hourly * 24
  }'
  if sc_has cost-explorer; then
    start=$(date -u +%Y-%m-01)
    end=$(date -u -v+1d +%Y-%m-%d 2>/dev/null || date -u -d tomorrow +%Y-%m-%d)
    sc_aws_read ce get-cost-and-usage --time-period "Start=$start,End=$end" --granularity MONTHLY --metrics UnblendedCost \
      --filter '{"Not":{"Dimensions":{"Key":"RECORD_TYPE","Values":["Credit","Refund"]}}}' --output json |
      jq -r '"gross-month-to-date usd=" + (.ResultsByTime[0].Total.UnblendedCost.Amount // "unknown") + " (credits and refunds excluded; ceiling 25)"'
  fi
}

verify_plan_common() {
  plan=$(sc_abs "$(sc_opt plan)")
  plan_sha=$(sc_opt plan-sha256)
  approved_plan "$plan" "$plan_sha"
  sc_plan_matches "$plan"
  expected="$mode-${plan_sha:0:16}-${SC_ACCOUNT: -4}"
  [[ $(sc_opt confirm) == "$expected" ]] ||
    refuse "$EX_APPROVAL" confirmation-mismatch "--confirm must be the human confirmation <mode>-<first 16 hex of the plan SHA-256>-<last 4 account digits>"
  pass "human-confirmation mode=$mode"
  tf_plan_json "$plan" >"$SC_TMP/plan.json"
  # An archive of the current revision that is newer than every course deployment record.
  newest_record=$(ls -t "$SC_ROOT/reports/deployments/course/"*.json 2>/dev/null | head -n 1 || true)
  archived=0
  for release in "$SC_ROOT/reports/releases/course/"*/release.json; do
    [[ -f $release ]] || continue
    [[ $(jq -r '.sourceRevision // ""' "$release") == "$source_revision" ]] || continue
    [[ -z $newest_record || $release -nt $newest_record ]] || continue
    archived=1
  done
  ((archived == 1)) ||
    refuse "$EX_PRECONDITION" evidence-not-archived "run scripts/archive-evidence.sh --env course at this revision after the latest deployment record, then retry"
}

case $mode in
  inventory)
    inventory
    body='{}'
    ;;
  quiesce)
    verify_plan_common
    jq -e --arg durable "$durable_re" '
      ([.variables.enable_runtime.value, .variables.enable_emr.value, .variables.enable_neptune_writer.value] | all(. == false)) and
      ([.variables.service_desired_counts.value[]] | all(. == 0)) and
      any(.resource_changes[]?; .change.actions == ["delete"]) and
      all(.resource_changes[]? | select(.change.actions | index("delete")); .change.actions == ["delete"] and
        (.type == "aws_cloudwatch_log_group" or (.type | test($durable) | not))) and
      all(.resource_changes[]?; (.change.actions | index("create")) == null)
    ' "$SC_TMP/plan.json" >/dev/null ||
      refuse "$EX_APPROVAL" plan-not-quiesce "quiesce must remove runtime, EMR and the Neptune writer without creating or replacing resources or removing durable data; keep an existing Neptune cluster"
    # Log groups of removed compute (for example the Step Functions log group) may go with it,
    # but only when each one is acknowledged, because their logs are deleted with them.
    durable=$(jq -r '[.resource_changes[] | select(.change.actions == ["delete"] and .type == "aws_cloudwatch_log_group") | .address] | sort | join(",")' "$SC_TMP/plan.json")
    acknowledged=$(sc_opt acknowledge-data-loss "" | tr ',' '\n' | grep -v '^$' | LC_ALL=C sort | paste -sd, - || true)
    [[ $acknowledged == "$durable" ]] ||
      refuse "$EX_APPROVAL" data-loss-not-acknowledged "--acknowledge-data-loss must list exactly the log groups this plan deletes (export their logs first)"
    inventory
    body=$(jq -c --arg d "$durable" '{removals: [.resource_changes[] | select(.change.actions == ["delete"]) | .address],
      acknowledgedDataLoss: ($d | split(",") | map(select(. != "")))}' "$SC_TMP/plan.json")
    ;;
  retire-retained)
    if grep -Eq "$hourly_re" "$SC_TMP/state.txt"; then
      refuse "$EX_PRECONDITION" not-quiesced "quiesce compute, ingress and private interface endpoints and verify their removal first"
    fi
    verify_plan_common
    jq -e 'any(.resource_changes[]?; .change.actions == ["delete"]) and
      all(.resource_changes[]? | select(.change.actions != ["no-op"]); .change.actions == ["delete"])' "$SC_TMP/plan.json" >/dev/null ||
      refuse "$EX_APPROVAL" plan-not-deletion-only "retained-state cleanup requires a deletion-only plan"
    durable=$(jq -r --arg durable "$durable_re" '[.resource_changes[] | select(.change.actions == ["delete"] and (.type | test($durable))) | .address] | sort | join(",")' "$SC_TMP/plan.json")
    sc_opt acknowledge-data-loss >/dev/null
    acknowledged=$(sc_opt acknowledge-data-loss | tr ',' '\n' | grep -v '^$' | LC_ALL=C sort | paste -sd, - || true)
    [[ $acknowledged == "$durable" ]] ||
      refuse "$EX_APPROVAL" data-loss-not-acknowledged "--acknowledge-data-loss must list exactly the durable addresses this plan deletes"
    # Course Neptune skips the final snapshot (Terraform local.protected is false for course).
    if jq -e '[.resource_changes[] | select(.type == "aws_neptune_cluster" and .change.actions == ["delete"]) | .change.before.skip_final_snapshot] | any(. == true)' \
      "$SC_TMP/plan.json" >/dev/null; then
      step "warning neptune-cluster-removal-without-final-snapshot; export the graph first"
    fi
    inventory
    body=$(jq -cn --arg d "$durable" '{acknowledgedDataLoss: ($d | split(",") | map(select(. != "")))}')
    ;;
esac

if [[ $mode != inventory ]]; then
  jq -r '.resource_changes[] | select(.change.actions != ["no-op"]) | [.address, (.change.actions | join(","))] | @tsv' "$SC_TMP/plan.json"
  step "human-action-required mode=$mode sha256=$plan_sha"
  printf '%s\n' "Execute the reviewed plan yourself with the Terraform CLI, outside this script; then rerun --mode inventory to verify removal and residual cost."
fi

record_dir="$SC_ROOT/reports/deployments/course"
sc_check_record_root "$record_dir"
mkdir -p -- "$record_dir"
record="$record_dir/cleanup-$mode-$(sc_stamp)-$(sc_nonce).json"
[[ ! -e $record ]] || fail "$EX_FAILED" record-exists "record path already exists"
jq -n --argjson body "$body" --arg mode "$mode" --arg src "$source_revision" --arg plan "${plan_sha-}" \
  --arg account "$SC_ACCOUNT" --arg at "$(sc_utc)" \
  '{schemaVersion: 1, kind: "cleanup", mode: $mode, environment: "course", sourceRevision: $src,
    planSha256: (if $plan == "" then null else $plan end), account: $account, region: "us-east-1", recordedAt: $at} + $body' >"$record"
step "record-created path=${record#"$SC_ROOT"/} sha256=$(sha256 "$record")"
done_ok "mode=$mode"
