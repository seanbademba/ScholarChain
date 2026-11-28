#!/usr/bin/env bash
# Rollback and quiescence verification for the course runtime. Never applies a plan: the human
# approves the rollback target (incident-responder recommends, decision 5), reviews the saved
# plan, and applies it personally; this script verifies the target before and after.
#
# Modes:
#   inspect          the approved rollback plan moves only ECS task definitions/services to the
#                    earlier immutable revision, whose images exist in ECR and match its earlier
#                    publish record
#   verify           after the human applied it: every service serves the target revision
#   quiesce-inspect  the approved scale-to-zero plan only sets every desired count to 0
#   quiesce-verify   after the human applied it: every service has desired = running = 0
#
# Records: one new file per run under reports/deployments/course/, '>' under set -C.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/rollback.sh --env course --mode inspect|verify --target-revision SHA --plan FILE --plan-sha256 HEX
       scripts/rollback.sh --env course --mode quiesce-inspect|quiesce-verify --plan FILE --plan-sha256 HEX

Environment (names only): AWS_PROFILE or other short-lived course credentials,
optional SCHOLARCHAIN_EXPECTED_ACCOUNT_ID. Requires an initialized course backend.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "course" "mode target-revision plan plan-sha256" "" "$@"
mode=$(sc_opt mode)
case $mode in
  inspect | verify)
    target=$(sc_opt target-revision)
    [[ $target =~ ^[a-f0-9]{40}$ ]] || refuse "$EX_USAGE" target-revision "--target-revision must be a full 40-hex commit SHA"
    ;;
  quiesce-inspect | quiesce-verify) sc_forbid target-revision ;;
  *) refuse "$EX_USAGE" unknown-mode "mode must be inspect, verify, quiesce-inspect or quiesce-verify" ;;
esac
sc_prepare_env
need git terraform jq shasum aws timeout
sc_tmpdir

source_revision=$(sc_clean_revision)
plan=$(sc_abs "$(sc_opt plan)")
plan_sha=$(sc_opt plan-sha256)
approved_plan "$plan" "$plan_sha"
match_account
tf_plan_json "$plan" >"$SC_TMP/plan.json"
cluster=$(tf_output ecs_cluster | jq -er '.')
repositories=$(tf_output ecr_repositories)
record_dir="$SC_ROOT/reports/deployments/course"

case $mode in
  inspect | verify)
    sc_git cat-file -e "$target^{commit}" 2>/dev/null || refuse "$EX_PRECONDITION" target-unknown "the target revision is not a commit in this repository"
    sc_git merge-base --is-ancestor "$target" "$source_revision" ||
      refuse "$EX_PRECONDITION" target-not-ancestor "the rollback target must be an earlier commit of the checked-out history"
    sc_plan_matches "$plan" "$target"
    # Services: in-place updates only, and no desired_count increase (raising capacity needs the
    # deploy.sh activation path). Task definitions are immutable in ECS, so a revision change is a
    # replacement (new revision registered, old one deregistered); only that or an update is
    # allowed for them. Nothing else may change.
    jq -e '[.resource_changes[]? | select(.change.actions != ["no-op"])] |
      all((.type == "aws_ecs_service" and .change.actions == ["update"] and
            ((.change.after.desired_count // -1) <= (.change.before.desired_count // -1)) and
            ((.change.after.desired_count // -1) >= 0)) or
          (.type == "aws_ecs_task_definition" and
            (.change.actions == ["update"] or .change.actions == ["create", "delete"] or .change.actions == ["delete", "create"])))' \
      "$SC_TMP/plan.json" >/dev/null ||
      refuse "$EX_APPROVAL" plan-scope "the rollback plan may only update ECS services (no desired-count increase) and update or replace task definitions"
    # The target's images must still exist and must match its own earlier publish record.
    digests="{}"
    for role in query jobs read; do
      digest=$(ecr_digest "scholarchain/course/$role" "$target") ||
        refuse "$EX_PRECONDITION" target-image-missing "$role has no immutable image for the target revision"
      digests=$(jq -c --arg role "$role" --arg d "$digest" '. + {($role): $d}' <<<"$digests")
    done
    digests=$(jq -cS . <<<"$digests")
    recorded=""
    for f in "$record_dir/publish-$target-"*.json; do
      [[ -f $f ]] || continue
      recorded=$(jq -cS '.digests' "$f")
      [[ $recorded == "$digests" ]] || fail "$EX_FAILED" target-digest-drift "registry digests differ from the target's publish record"
    done
    [[ -n $recorded ]] || refuse "$EX_PRECONDITION" target-record-missing "no publish record for the target revision; it cannot be independently verified"
    pass "target-verified revision=$target"
    if [[ $mode == verify ]]; then
      counts=$(tf_output service_desired_counts | jq -c .)
      verify_services "$target" "$cluster" "$repositories" "$counts"
    else
      jq -r '.resource_changes[] | select(.change.actions != ["no-op"]) | [.address, (.change.actions | join(","))] | @tsv' "$SC_TMP/plan.json"
      step "human-action-required: apply the reviewed rollback plan yourself, then run --mode verify"
    fi
    body=$(jq -cn --arg t "$target" --argjson d "$digests" '{targetRevision: $t, digests: $d}')
    ;;
  quiesce-inspect | quiesce-verify)
    jq -e '([.variables.service_desired_counts.value[]] | all(. == 0)) and
      ([.resource_changes[]? | select(.change.actions != ["no-op"])] |
        all(.type == "aws_ecs_service" and .change.actions == ["update"] and
          ((.change.before | del(.desired_count)) == (.change.after | del(.desired_count)))))' "$SC_TMP/plan.json" >/dev/null ||
      refuse "$EX_APPROVAL" plan-not-quiesce "the quiesce plan may only set every ECS desired count to 0"
    revision=$(jq -er '.variables.artifact_revision.value' "$SC_TMP/plan.json")
    sc_plan_matches "$plan" "$revision"
    if [[ $mode == quiesce-verify ]]; then
      verify_services "$revision" "$cluster" "$repositories" '{"query":0,"jobs":0,"read":0}'
    else
      step "human-action-required: apply the reviewed scale-to-zero plan yourself, then run --mode quiesce-verify"
    fi
    body=$(jq -cn --arg r "$revision" '{servingRevision: $r, desiredCounts: {query: 0, jobs: 0, read: 0}}')
    ;;
esac

sc_check_record_root "$record_dir"
mkdir -p -- "$record_dir"
record="$record_dir/rollback-$mode-$(sc_stamp)-$(sc_nonce).json"
[[ ! -e $record ]] || fail "$EX_FAILED" record-exists "record path already exists"
jq -n --argjson body "$body" --arg mode "$mode" --arg src "$source_revision" --arg plan "$plan_sha" \
  --arg account "$SC_ACCOUNT" --arg at "$(sc_utc)" \
  '{schemaVersion: 1, kind: "rollback", mode: $mode, environment: "course", sourceRevision: $src,
    planSha256: $plan, account: $account, region: "us-east-1", recordedAt: $at} + $body' >"$record"
step "record-created path=${record#"$SC_ROOT"/} sha256=$(sha256 "$record")"
done_ok "mode=$mode"
