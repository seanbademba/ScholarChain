#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/phase12-common.sh"
need terraform jq aws git
[[ $# == 3 && $1 == --approved-run && $2 =~ ^[a-z0-9-]{1,36}$ &&
  $3 =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]] ||
  fail "usage: run-bounded-pipeline.sh --approved-run NONCE YYYY-MM-DDTHH:MM:SSZ"
revision=$(clean_source)
nonce=$2 created_at=$3
match_account
[[ $(tf_output emr_revision | jq -er '.') == "$revision" ]] || fail "EMR revision differs from source"
machine=$(tf_output pipeline_arn | jq -er '.')
cluster=$(tf_output emr_cluster_id | jq -er '.')
step "check-bounded-emr cluster=$cluster"
status=$(aws_cli emr describe-cluster --cluster-id "$cluster" --query Cluster.Status.State --output text)
[[ $status == WAITING ]] || fail "EMR is not idle; state=$status"
running=$(aws_cli stepfunctions list-executions --state-machine-arn "$machine" --status-filter RUNNING --max-items 1)
jq -e '.executions | length == 0' <<<"$running" >/dev/null || fail "bounded pipeline already running"
payload=$(jq -cn --arg nonce "$nonce" --arg date "$created_at" '{nonce: $nonce, createdAt: $date}')
execution=$(aws_cli stepfunctions start-execution --state-machine-arn "$machine" \
  --name="$nonce" --input "$payload" --query executionArn --output text)
step "execution-started arn=$execution"
deadline=$((SECONDS + 5100))
while (( SECONDS < deadline )); do
  status=$(aws_cli stepfunctions describe-execution --execution-arn "$execution" --query status --output text)
  case $status in
    SUCCEEDED) step "execution-succeeded arn=$execution"; exit 0 ;;
    RUNNING) sleep 20 ;;
    *) fail "execution arn=$execution status=$status; review Step Functions and EMR evidence" ;;
  esac
done
fail "polling deadline reached for $execution; confirm EMR termination through the authorized human workflow"
