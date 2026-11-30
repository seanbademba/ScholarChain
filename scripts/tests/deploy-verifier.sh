#!/usr/bin/env bash
# Run the actual publisher against offline command stubs. All records are written to scratch.
set -Ceuo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)
work=$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-publish-tests.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
work=$(cd -- "$work" && pwd -P)
mkdir -p "$work/bin" "$work/tooling/scripts" "$work/tooling/target" "$work/artifact tree/target"
cp "$root/scripts/deploy.sh" "$root/scripts/lib.sh" "$work/tooling/scripts/"
rev=314d06450d6901efe6e79e4a7a51b5b9da0d1236
tooling_rev=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
config=sha256:1a71e38e32ebc0c9ebb849d20bdbef2cc734812b65796f6e49f2838cff70575d
other_config=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
oci=application/vnd.oci.image.manifest.v1+json
legacy=application/vnd.docker.distribution.manifest.v2+json
index=application/vnd.oci.image.index.v1+json
account=111122223333
repository="$account.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course"
digest() { printf 'sha256:'; printf '%s' "$1" | shasum -a 256 | cut -d' ' -f1; }
image_manifest() {
  jq -cn --arg media "$1" --arg config "$2" --arg layer "$3" \
    '{schemaVersion:2,mediaType:$media,config:{digest:$config},layers:[{digest:$layer}]}'
}
cat >"$work/bin/command" <<'STUB'
#!/usr/bin/env bash
set -eu
name=${0##*/}
printf '%s %s\n' "$name" "$*" >>"$STUB_CALLS"
case $name in
  git)
    artifact=0
    [[ $2 != "$STUB_WORK/artifact tree" ]] || artifact=1
    case " $* " in
      *' status '*)
        if [[ $STUB_SCENARIO == dirty-tooling && $artifact == 0 ]] ||
          [[ $STUB_SCENARIO == dirty-artifact && $artifact == 1 ]]; then printf ' M tracked\n'; fi ;;
      *' merge-base --is-ancestor '*) [[ $STUB_SCENARIO != unrelated-history ]] ;;
      *' --show-toplevel '*) printf '%s\n' "$2" ;;
      *' --git-common-dir '*)
        if [[ $artifact == 1 && $STUB_SCENARIO == wrong-repository ]]; then printf '%s\n' "$2/.git"; else printf '%s\n' "$STUB_WORK/shared.git"; fi ;;
      *' HEAD^{commit} '*)
        head=$STUB_TOOLING
        if [[ $artifact == 1 || $STUB_PIN == 0 ]]; then head=$STUB_REV; fi
        if [[ $artifact == 1 && $STUB_SCENARIO == wrong-head ]]; then head=$STUB_TOOLING; fi
        printf '%s\n' "$head" ;;
      *) exit 97 ;;
    esac ;;
  terraform)
    [[ $1 == "-chdir=$STUB_TF_ROOT/infra/terraform" ]] || exit 97
    if [[ $2 == show && $3 == -json ]]; then cat "$4"; exit; fi
    [[ $2 == output && $3 == -json ]] || exit 97
    case $4 in
      account_id) jq -cn --arg value "$STUB_ACCOUNT" '$value' ;;
      environment) printf '"course"\n' ;;
      ecs_cluster) printf '"test-cluster"\n' ;;
      ecr_repositories) jq -cn --arg repo "$STUB_REPO" '{query:($repo+"/query"),jobs:($repo+"/jobs"),read:($repo+"/read")}' ;;
      *) exit 97 ;;
    esac ;;
  docker)
    if [[ $1 == --config ]]; then shift 2; fi
    case $1 in
      image)
        [[ $STUB_SCENARIO != unavailable-local ]] || exit 1
        cat "$STUB_WORK/inspect" ;;
      login) cat >/dev/null ;;
      tag)
        [[ $2 == "$(jq -er '.Id' "$STUB_WORK/inspect")" ]] || exit 97
        printf 'tag:%s\n' "${3##*/}" >>"$STUB_WRITES" ;;
      push) printf 'push:%s\n' "${2##*/}" >>"$STUB_WRITES" ;;
      *) exit 97 ;;
    esac ;;
  aws)
    case " $* " in
      *' get-caller-identity '*) printf '%s\n' "$STUB_ACCOUNT" ;;
      *' describe-budget '*)
        actual=0
        [[ $STUB_SCENARIO != spend ]] || actual=25
        jq -cn --arg actual "$actual" '{Budget:{BudgetLimit:{Amount:"25",Unit:"USD"},CalculatedSpend:{ActualSpend:{Amount:$actual}},CostTypes:{IncludeCredit:false,IncludeRefund:false},TimeUnit:"CUSTOM",TimePeriod:{Start:"2026-11-01",End:"2099-12-31"}}}' ;;
      *' get-login-password '*) printf 'stub-local-only\n' ;;
      *' describe-images '*)
        role=$(printf '%s\n' "$@" | sed -n 's@^scholarchain/course/@@p')
        if [[ $STUB_SCENARIO == unreadable-registry ]]; then printf 'AccessDeniedException\n' >&2; exit 254; fi
        if { [[ $STUB_SCENARIO == partial && $role != query ]] ||
             [[ $STUB_SCENARIO == missing-query && $role == query ]]; } && ! grep -q "^push:$role:" "$STUB_WRITES"; then
          printf 'Error (ImageNotFoundException) when calling the DescribeImages operation\n' >&2
          exit 254
        fi
        jq -cn --arg d "$STUB_REMOTE_DIGEST" '{imageDetails:[{imageDigest:$d}]}' ;;
      *' batch-get-image '*)
        jq -cn --arg d "$STUB_REMOTE_DIGEST" --rawfile manifest "$STUB_WORK/remote" \
          '{failures:[],images:[{imageId:{imageDigest:$d},imageManifest:$manifest}]}' ;;
      *) exit 97 ;;
    esac ;;
  *) exit 97 ;;
esac
STUB
chmod 700 "$work/bin/command"
for name in git terraform docker aws; do ln -s command "$work/bin/$name"; done

passed=0
failed=0
run_case() {
  local scenario=$1 pin=$2 expected=$3 marker=$4 form=${5:-modern} rc=0
  local artifact_root="$work/artifact tree" manifest_root="$work/tooling" pin_sha pin_revision manifest_sha
  local local_raw remote_raw local_digest remote_digest image_id descriptor plan_rev=$rev plan_account=$account plan_sha
  local -a args extras
  extras=()
  if [[ $pin == 1 ]]; then manifest_root=$artifact_root; fi
  local_raw=$(image_manifest "$oci" "$config" "$config")
  remote_raw=$local_raw
  local_digest=$(digest "$local_raw")
  image_id=$local_digest
  descriptor=$(jq -cn --arg digest "$local_digest" --arg media "$oci" --arg config "$config" \
    '{digest:$digest,mediaType:$media,annotations:{"config.digest":$config}}')
  case $form in
    legacy) image_id=$config; descriptor=null; remote_raw=$(image_manifest "$legacy" "$config" "$config") ;;
    legacy-descriptor) image_id=$config ;;
  esac
  case $scenario in
    different-layer) remote_raw=$(image_manifest "$oci" "$config" "$other_config") ;;
    different-config) remote_raw=$(image_manifest "$legacy" "$other_config" "$config") ;;
    index) remote_raw=$(jq -cn --arg media "$index" '{schemaVersion:2,mediaType:$media,manifests:[]}') ;;
    no-config) descriptor=$(jq -c 'del(.annotations)' <<<"$descriptor") ;;
    wrong-account) plan_account=222233334444 ;;
    wrong-plan-revision) plan_rev=$tooling_rev ;;
    redirected-git) extras=(GIT_DIR=/dev/null) ;;
  esac
  remote_digest=$(digest "$remote_raw")
  [[ $scenario != bad-remote-hash ]] || remote_digest=$local_digest
  [[ $scenario != bad-remote-hash ]] || remote_raw=$(image_manifest "$oci" "$config" "$other_config")
  printf '%s' "$remote_raw" >|"$work/remote"
  jq -cn --arg id "$image_id" --argjson descriptor "$descriptor" \
    '{Id:$id,Os:"linux",Architecture:"amd64",Descriptor:$descriptor}' >|"$work/inspect"
  jq -cn --arg r "$rev" --arg id "$image_id" \
    '{image:{reference:("scholarchain-services:"+$r),tag:$r,platform:"linux/amd64",os:"linux",architecture:"amd64",imageId:$id}}' \
    >|"$manifest_root/target/package-manifest.json"
  manifest_sha=$(shasum -a 256 "$manifest_root/target/package-manifest.json" | cut -d' ' -f1)
  pin_sha=$manifest_sha
  pin_revision=$rev
  [[ $scenario != wrong-pin-sha ]] || pin_sha=${other_config#sha256:}
  [[ $scenario != malformed-pin ]] || pin_revision=314d064
  jq -cn --arg r "$plan_rev" --arg account "$plan_account" \
    '{variables:{environment:{value:"course"},account_id:{value:$account},artifact_revision:{value:$r},enable_runtime:{value:true},service_desired_counts:{value:{query:0,jobs:0,read:0}}}}' >|"$work/plan"
  plan_sha=$(shasum -a 256 "$work/plan" | cut -d' ' -f1)
  [[ $scenario != wrong-plan-sha ]] || plan_sha=${other_config#sha256:}
  args=(--env course --stage publish --plan "$work/plan" --plan-sha256 "$plan_sha"
    --package-manifest "$manifest_root/target/package-manifest.json" --max-run-cost-usd 0.50)
  [[ $scenario != wrong-stage ]] || args=(--env course --stage staging-verify)
  if [[ $pin == 1 ]]; then
    args+=(--artifact-root "$artifact_root" --artifact-revision "$pin_revision")
    if [[ $scenario != missing-pin ]]; then args+=(--package-manifest-sha256 "$pin_sha"); fi
  fi
  : >|"$work/calls"
  : >|"$work/writes"
  env -i PATH="$work/bin:$PATH" HOME="$work" TMPDIR="$work" SCHOLARCHAIN_BUDGET_NAME=offline \
    STUB_WORK="$work" STUB_CALLS="$work/calls" STUB_WRITES="$work/writes" STUB_SCENARIO="$scenario" \
    STUB_PIN="$pin" STUB_REV="$rev" STUB_TOOLING="$tooling_rev" STUB_ACCOUNT="$account" STUB_REPO="$repository" \
    STUB_REMOTE_DIGEST="$remote_digest" STUB_TF_ROOT="$manifest_root" ${extras[@]+"${extras[@]}"} \
    bash "$work/tooling/scripts/deploy.sh" "${args[@]}" >|"$work/out" 2>|"$work/err" || rc=$?
  if [[ $rc == "$expected" ]] && grep -Fq "$marker" "$work/out" "$work/err" &&
    { [[ $scenario == partial ]] || [[ ! -s $work/writes ]]; }; then
    if [[ $rc == 0 ]]; then
      local record
      record=$(sed -n 's/^STEP .* record-created path=\([^ ]*\).*/\1/p' "$work/out")
      if ! jq -e --arg rev "$rev" --arg config "$config" --arg pkg "$manifest_sha" --arg tooling "$tooling_rev" \
        --arg remote "$remote_digest" --arg pin "$pin" '
          .revision == $rev and .imageConfigDigest == $config and .packageManifestSha256 == $pkg and
          .digests == {query:$remote,jobs:$remote,read:$remote} and
          (if $pin == "1" then .toolingRevision == $tooling else (has("toolingRevision")|not) end)' \
        "$manifest_root/$record" >/dev/null ||
        [[ $scenario == partial && $(grep -c '^push:' "$work/writes") != 2 ]] ||
        grep -q '^push:query:' "$work/writes"; then
        rc=98
      fi
    fi
    if [[ $rc == "$expected" ]]; then printf 'ok %s\n' "$scenario"; passed=$((passed + 1)); return; fi
  fi
  printf 'not ok %s (exit %s, expected %s)\n' "$scenario" "$rc" "$expected" >&2
  cat "$work/out" "$work/err" "$work/calls" >&2
  failed=$((failed + 1))
}

run_case modern 1 0 'DONE deploy.sh'
run_case legacy 0 0 'DONE deploy.sh' legacy
run_case legacy-descriptor 0 0 'DONE deploy.sh' legacy-descriptor
run_case partial 1 0 'already-published role=query'
run_case missing-query 1 70 reason=immutable-query-missing
run_case different-layer 1 70 reason=immutable-image-differs
run_case different-config 0 70 reason=immutable-image-differs legacy
run_case index 1 70 'unsupported or incomplete image manifest'
run_case bad-remote-hash 1 70 'manifest bytes differ'
run_case no-config 1 67 reason=local-descriptor
run_case unavailable-local 1 67 reason=local-image-mismatch
run_case unreadable-registry 1 70 reason=registry-image
run_case dirty-tooling 1 67 reason=dirty-tree
run_case dirty-artifact 1 67 reason=dirty-tree
run_case wrong-head 1 66 reason=artifact-revision
run_case wrong-repository 1 67 reason=artifact-root
run_case unrelated-history 1 66 reason=artifact-history
run_case wrong-pin-sha 1 66 reason=artifact-manifest
run_case malformed-pin 1 66 reason=artifact-pin
run_case missing-pin 1 64 reason=option-required
run_case wrong-stage 1 64 reason=artifact-stage
run_case redirected-git 1 66 reason=artifact-git-environment
run_case wrong-account 1 66 reason=plan-scope
run_case wrong-plan-revision 1 66 reason=plan-scope
run_case wrong-plan-sha 1 66 reason=approval-mismatch
run_case spend 1 67 reason=spend-ceiling
printf 'publish verifier: %s passed, %s failed\n' "$passed" "$failed"
((failed == 0))
