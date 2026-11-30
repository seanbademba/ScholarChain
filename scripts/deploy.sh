#!/usr/bin/env bash
# Staged, post-apply deployment path for the course environment (decision 7). This script never
# runs a Terraform apply: the human applies each separately approved plan, and this script only
# publishes immutable images and verifies each stage before and after that human step.
#
# Stages, in order:
#   publish            push the packaged linux/amd64 image under the commit-SHA tag (ECR tags are
#                      IMMUTABLE) and record the registry digests
#   staging-verify     after the human applied the zero-task staging plan: every service exists
#                      with desired = running = 0 and references the immutable revision image
#   secrets-check      both runtime Secrets Manager records hold a current value (metadata only;
#                      values are never read or printed)
#   activation-check   the separately approved activation plan only raises desired counts, the
#                      revision was staged and published, secrets exist and spend has headroom;
#                      requires --authorize-activation
#   activation-verify  after the human applied the activation plan: desired = running, a single
#                      completed rollout, the revision image, and the digest from publish
#
# Records: new files only, under reports/deployments/course/, created with a single '>' under
# set -C (noclobber).
#
# Note: the --authorize-activation phrase is derivable from the revision and the activation plan
# SHA-256. It is a deliberate-typing step against accidental activation, not a separate
# authorization; the authorization is the human approving and personally applying that plan.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/deploy.sh --env course --stage STAGE --plan FILE --plan-sha256 HEX [stage options]

  --stage publish            --package-manifest FILE --max-run-cost-usd N
  --stage staging-verify
  --stage secrets-check
  --stage activation-check   --authorize-activation activate-<revision>-<first 16 hex of plan sha256>
                             --max-run-cost-usd N
  --stage activation-verify

  --artifact-root DIR --artifact-revision SHA --package-manifest-sha256 SHA256
                             publish only, from a separate clean reviewed tooling worktree.
                             DIR must be the clean pinned artifact worktree of the same repo;
                             its initialized course backend and deployment records are used.

  --plan / --plan-sha256     the human-approved saved plan for this stage (the zero-task staging
                             plan for publish, staging-verify and secrets-check; the activation
                             plan for activation-check and activation-verify) and its
                             independently recorded SHA-256

Environment (names only): AWS_PROFILE or other short-lived course credentials,
SCHOLARCHAIN_BUDGET_NAME (publish, activation-check), optional SCHOLARCHAIN_EXPECTED_ACCOUNT_ID.
Requires an initialized course backend (scripts/plan.sh) and a clean checkout.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "course" "stage plan plan-sha256 package-manifest max-run-cost-usd authorize-activation artifact-root artifact-revision package-manifest-sha256" "" "$@"
stage=$(sc_opt stage)
case $stage in
  publish) sc_opt package-manifest >/dev/null && sc_opt max-run-cost-usd >/dev/null && sc_forbid authorize-activation ;;
  activation-check) sc_opt authorize-activation >/dev/null && sc_opt max-run-cost-usd >/dev/null && sc_forbid package-manifest ;;
  staging-verify | secrets-check | activation-verify) sc_forbid package-manifest max-run-cost-usd authorize-activation ;;
  *) refuse "$EX_USAGE" unknown-stage "stage must be publish, staging-verify, secrets-check, activation-check or activation-verify" ;;
esac
artifact_pin=""
if sc_has artifact-root || sc_has artifact-revision || sc_has package-manifest-sha256; then
  [[ $stage == publish ]] || refuse "$EX_USAGE" artifact-stage "artifact pins are only for publish"
  for git_setting in GIT_DIR GIT_WORK_TREE GIT_COMMON_DIR GIT_INDEX_FILE GIT_OBJECT_DIRECTORY \
    GIT_ALTERNATE_OBJECT_DIRECTORIES GIT_CONFIG_COUNT GIT_CONFIG_PARAMETERS GIT_REPLACE_REF_BASE; do
    [[ -z ${!git_setting+x} ]] ||
      refuse "$EX_APPROVAL" artifact-git-environment "unset $git_setting before pinning an artifact worktree"
  done
  export GIT_NO_REPLACE_OBJECTS=1
  artifact_dir=$(sc_opt artifact-root)
  artifact_pin=$(sc_opt artifact-revision)
  manifest_pin=$(sc_opt package-manifest-sha256)
  [[ $artifact_pin =~ ^[a-f0-9]{40}$ && $manifest_pin =~ ^[a-f0-9]{64}$ ]] ||
    refuse "$EX_APPROVAL" artifact-pin "a full artifact commit and package manifest SHA-256 are required"
fi
sc_prepare_env
need terraform git jq shasum aws timeout

tooling_revision=$(sc_clean_revision)
revision=$tooling_revision
if [[ -n $artifact_pin ]]; then
  git_common=$(sc_git rev-parse --path-format=absolute --git-common-dir)
  artifact_root=$(cd -- "$artifact_dir" 2>/dev/null && pwd -P) ||
    refuse "$EX_PRECONDITION" artifact-root "the pinned artifact directory is unavailable"
  [[ $artifact_root != "$SC_ROOT" ]] ||
    refuse "$EX_PRECONDITION" artifact-root "the pinned artifact root must be a separate worktree"
  sc_git merge-base --is-ancestor "$artifact_pin" "$tooling_revision" 2>/dev/null ||
    refuse "$EX_APPROVAL" artifact-history "the reviewed tooling must descend from the pinned artifact commit"
  SC_ROOT=$artifact_root
  [[ $(sc_git rev-parse --show-toplevel 2>/dev/null) == "$SC_ROOT" &&
     $(sc_git rev-parse --path-format=absolute --git-common-dir 2>/dev/null) == "$git_common" ]] ||
    refuse "$EX_PRECONDITION" artifact-root "the artifact root is not a worktree of the tooling repository"
  revision=$(sc_clean_revision)
  [[ $revision == "$artifact_pin" ]] ||
    refuse "$EX_APPROVAL" artifact-revision "the artifact worktree HEAD differs from its pin"
  pass "artifact-pinned revision=$revision tooling_revision=$tooling_revision"
fi
sc_tmpdir
plan=$(sc_abs "$(sc_opt plan)")
plan_sha=$(sc_opt plan-sha256)
approved_plan "$plan" "$plan_sha"
match_account
sc_plan_matches "$plan" "$revision"
tf_plan_json "$plan" >"$SC_TMP/plan.json"

repositories=$(tf_output ecr_repositories)
cluster=$(tf_output ecs_cluster | jq -er '.')
registry="$SC_ACCOUNT.dkr.ecr.$SC_REGION.amazonaws.com"
for role in query jobs read; do
  [[ $(jq -er --arg role "$role" '.[$role]' <<<"$repositories") == "$registry/scholarchain/course/$role" ]] ||
    refuse "$EX_ENV" registry-mismatch "unexpected ECR repository for $role"
done

record_dir="$SC_ROOT/reports/deployments/course"
publish_glob="$record_dir/publish-$revision-"

# Zero-task staging plan: runtime enabled, every desired count 0.
staging_plan_shape() {
  jq -e '.variables.enable_runtime.value == true and ([.variables.service_desired_counts.value[]] | all(. == 0))' \
    "$SC_TMP/plan.json" >/dev/null || refuse "$EX_APPROVAL" plan-not-staging "this stage needs the zero-task staging plan (runtime enabled, every desired count 0)"
}

# Latest publish record for this revision (records are create-only, so any one is authoritative;
# all of them must agree).
published_digests() {
  local f digests=""
  for f in "$publish_glob"*.json; do
    [[ -f $f ]] || continue
    jq -e --arg r "$revision" '.revision == $r and (.digests | keys == ["jobs","query","read"])' "$f" >/dev/null ||
      fail "$EX_FAILED" record-malformed "a publish record for this revision is malformed"
    if [[ -n $digests && $digests != "$(jq -cS '.digests' "$f")" ]]; then
      fail "$EX_FAILED" record-conflict "publish records for this revision disagree"
    fi
    digests=$(jq -cS '.digests' "$f")
  done
  [[ -n $digests ]] || refuse "$EX_PRECONDITION" publish-record-missing "no publish record for revision $revision; run --stage publish first"
  printf '%s\n' "$digests"
}

registry_digests() {
  local role digest out="{}"
  for role in query jobs read; do
    digest=$(ecr_digest "scholarchain/course/$role" "$revision") ||
      fail "$EX_FAILED" image-missing "$role has no single immutable image for tag $revision"
    out=$(jq -c --arg role "$role" --arg d "$digest" '. + {($role): $d}' <<<"$out")
  done
  jq -cS . <<<"$out"
}

secrets_initialized() {
  local arns name arn details
  arns=$(tf_output runtime_secret_arns)
  for name in principals cursor-key; do
    arn=$(jq -er --arg n "$name" '.[$n] | select(test("^arn:aws:secretsmanager:us-east-1:[0-9]{12}:secret:"))' <<<"$arns") ||
      fail "$EX_FAILED" secret-output "runtime_secret_arns lacks $name"
    # describe-secret returns metadata only (never the value).
    details=$(sc_aws_read secretsmanager describe-secret --secret-id "$arn" --output json) ||
      fail "$EX_UNAVAILABLE" secret-metadata "describe-secret failed for $name"
    jq -e '(.DeletedDate // null) == null and ((.VersionIdsToStages // {}) | to_entries | any(.value | index("AWSCURRENT")))' \
      <<<"$details" >/dev/null || refuse "$EX_PRECONDITION" secret-uninitialized "$name has no current value; initialize it out of band first"
    pass "secret-initialized name=$name"
  done
}

write_record() { # $1 kind, $2 JSON body
  local kind=$1 body=$2 record
  sc_check_record_root "$record_dir"
  mkdir -p -- "$record_dir"
  record="$record_dir/$kind-$revision-$(sc_stamp)-$(sc_nonce).json"
  [[ ! -e $record ]] || fail "$EX_FAILED" record-exists "record path already exists"
  jq -n --argjson body "$body" --arg kind "$kind" --arg revision "$revision" --arg plan "$plan_sha" \
    --arg account "$SC_ACCOUNT" --arg region "$SC_REGION" --arg at "$(sc_utc)" \
    '{schemaVersion: 1, kind: $kind, environment: "course", revision: $revision, planSha256: $plan,
      account: $account, region: $region, recordedAt: $at} + $body' >"$record"
  step "record-created path=${record#"$SC_ROOT"/} sha256=$(sha256 "$record")"
}

# Resolve a tag before deciding to push. Only the registry's explicit absence error qualifies.
publish_tag_digest() {
  local repo=$1 response digest
  if response=$(sc_aws_read ecr describe-images --repository-name "$repo" --image-ids "imageTag=$revision" \
      --output json 2>|"$SC_TMP/describe-error"); then
    digest=$(jq -er '.imageDetails | select(length == 1) | .[0].imageDigest | select(test("^sha256:[a-f0-9]{64}$"))' <<<"$response") ||
      fail "$EX_FAILED" registry-image "invalid image description for $repo"
    printf '%s\n' "$digest"
  elif ! grep -Fq '(ImageNotFoundException)' "$SC_TMP/describe-error"; then
    fail "$EX_FAILED" registry-image "cannot safely determine whether the immutable tag exists in $repo"
  fi
}

verify_published_image() {
  local role=$1 digest=$2 response raw config
  response=$(sc_aws_read ecr batch-get-image --repository-name "scholarchain/course/$role" --image-ids "imageDigest=$digest" \
    --accepted-media-types application/vnd.docker.distribution.manifest.v2+json application/vnd.oci.image.manifest.v1+json \
    --output json) || fail "$EX_FAILED" registry-manifest "cannot read the immutable manifest for $role"
  raw=$(jq -er --arg digest "$digest" '
    select((.failures // []) == [] and (.images | length == 1)) |
    .images[0] | select(.imageId.imageDigest == $digest) | .imageManifest | select(type == "string")
  ' <<<"$response") || fail "$EX_FAILED" registry-manifest "invalid image response for $role"
  # Hash the response string directly so trailing newlines cannot be lost by shell substitution.
  [[ sha256:$(jq -jr '.images[0].imageManifest' <<<"$response" | shasum -a 256 | cut -d' ' -f1) == "$digest" ]] ||
    fail "$EX_FAILED" registry-manifest "manifest bytes differ from the registry digest for $role"
  config=$(jq -er '
    select(.schemaVersion == 2 and (.mediaType == "application/vnd.oci.image.manifest.v1+json" or
      .mediaType == "application/vnd.docker.distribution.manifest.v2+json") and
      (has("manifests") | not) and (.layers | type == "array")) |
    .config.digest | select(test("^sha256:[a-f0-9]{64}$"))
  ' <<<"$raw") || fail "$EX_FAILED" registry-manifest "unsupported or incomplete image manifest for $role"
  [[ $config == "$local_config" && ( -z $local_manifest || $digest == "$local_manifest" ) ]] ||
    fail "$EX_FAILED" immutable-image-differs "$role tag $revision holds a different image; review earlier release evidence"
}

case $stage in
  publish)
    staging_plan_shape
    need docker
    manifest=$(sc_opt package-manifest)
    [[ -f $manifest && ! -L $manifest ]] || refuse "$EX_USAGE" manifest-missing "the package manifest from scripts/package.sh is required"
    manifest_sha=$(sha256 "$manifest")
    if [[ -n $artifact_pin ]]; then
      [[ $(sc_abs "$manifest") == "$SC_ROOT/target/package-manifest.json" && $manifest_sha == "$manifest_pin" ]] ||
        refuse "$EX_APPROVAL" artifact-manifest "the original package manifest path and SHA-256 must match the artifact pin"
    fi
    jq -e --arg r "$revision" '.image.tag == $r and .image.platform == "linux/amd64" and .image.os == "linux" and
      .image.architecture == "amd64" and (.image.imageId | test("^sha256:[a-f0-9]{64}$"))' "$manifest" >/dev/null ||
      refuse "$EX_PRECONDITION" manifest-mismatch "the package manifest is not a linux/amd64 image for revision $revision"
    image=$(jq -er '.image.reference' "$manifest")
    image_id=$(jq -er '.image.imageId' "$manifest")
    inspect=$(sc_bounded 60 docker image inspect "$image" --format '{{json .}}') ||
      refuse "$EX_PRECONDITION" local-image-mismatch "the packaged local image could not be inspected"
    jq -e --arg id "$image_id" '.Id == $id and .Os == "linux" and .Architecture == "amd64"' <<<"$inspect" >/dev/null ||
      refuse "$EX_PRECONDITION" local-image-mismatch "the local image differs from the package manifest"
    local_config=$image_id
    local_manifest=""
    if jq -e '.Descriptor != null' <<<"$inspect" >/dev/null; then
      local_manifest=$(jq -er '
        .Descriptor | select(.mediaType == "application/vnd.oci.image.manifest.v1+json" or
          .mediaType == "application/vnd.docker.distribution.manifest.v2+json") |
        .digest | select(test("^sha256:[a-f0-9]{64}$"))
      ' <<<"$inspect") || refuse "$EX_PRECONDITION" local-descriptor "expected one local image manifest, not an OCI index"
      if [[ $local_manifest == "$image_id" ]]; then
        local_config=$(jq -er '.Descriptor.annotations["config.digest"] | select(test("^sha256:[a-f0-9]{64}$"))' <<<"$inspect") ||
          refuse "$EX_PRECONDITION" local-descriptor "the local manifest ID requires its configuration digest"
      elif ! jq -e --arg id "$image_id" '(.Descriptor.annotations["config.digest"] // $id) == $id' <<<"$inspect" >/dev/null; then
        refuse "$EX_PRECONDITION" local-descriptor "the local configuration ID and descriptor disagree"
      fi
    fi
    sc_spend_gate "$(sc_opt max-run-cost-usd)"
    digests="{}"
    # Check every existing tag before authenticating or pushing any absent role's image.
    for role in query jobs read; do
      digest=$(publish_tag_digest "scholarchain/course/$role")
      if [[ $role == query && -n $artifact_pin && -z $digest ]]; then
        fail "$EX_FAILED" immutable-query-missing "recovery requires the existing immutable query tag"
      fi
      [[ -n $digest ]] || continue
      verify_published_image "$role" "$digest"
      step "already-published role=$role"
      pass "image-verified role=$role digest=$digest"
      digests=$(jq -c --arg role "$role" --arg d "$digest" '. + {($role): $d}' <<<"$digests")
    done
    credentials=""
    for role in query jobs read; do
      if jq -e --arg role "$role" 'has($role)' <<<"$digests" >/dev/null; then continue; fi
      if [[ -z $credentials ]]; then
        credentials="$SC_TMP/docker"
        mkdir -m 700 -- "$credentials"
        step "registry-authentication"
        sc_aws_read ecr get-login-password |
          sc_bounded 60 docker --config "$credentials" login --username AWS --password-stdin "$registry" >/dev/null
      fi
      repository=$(jq -er --arg role "$role" '.[$role]' <<<"$repositories")
      step "publish role=$role revision=$revision"
      sc_bounded 60 docker tag "$image_id" "$repository:$revision"
      sc_bounded 900 docker --config "$credentials" push "$repository:$revision" >/dev/null ||
        step "push-interrupted role=$role; re-reading the immutable tag"
      digest=$(publish_tag_digest "scholarchain/course/$role")
      [[ -n $digest ]] || fail "$EX_FAILED" publish "the $role tag is missing after push"
      verify_published_image "$role" "$digest"
      pass "image-verified role=$role digest=$digest"
      digests=$(jq -c --arg role "$role" --arg d "$digest" '. + {($role): $d}' <<<"$digests")
    done
    [[ $(sha256 "$manifest") == "$manifest_sha" ]] ||
      fail "$EX_FAILED" artifact-manifest "the package manifest changed during publishing"
    body=$(jq -cn --argjson d "$(jq -cS . <<<"$digests")" --arg id "$local_config" \
      --arg msha "$manifest_sha" '{digests: $d, imageConfigDigest: $id, platform: "linux/amd64", packageManifestSha256: $msha}')
    if [[ -n $artifact_pin ]]; then
      body=$(jq -c --arg tooling "$tooling_revision" '. + {toolingRevision: $tooling}' <<<"$body")
    fi
    write_record publish "$body"
    step "next human action: apply the approved zero-task staging plan, then run --stage staging-verify"
    ;;
  staging-verify)
    staging_plan_shape
    [[ $(tf_output service_revision | jq -er '.') == "$revision" ]] ||
      refuse "$EX_PRECONDITION" state-revision "the applied state does not reference revision $revision"
    published=$(published_digests)
    [[ $(registry_digests) == "$published" ]] || fail "$EX_FAILED" digest-drift "registry digests differ from the publish record"
    verify_services "$revision" "$cluster" "$repositories" '{"query":0,"jobs":0,"read":0}'
    write_record staging "$(jq -cn --argjson d "$published" --rawfile s "$SC_TMP/services.tsv" \
      '{digests: $d, desiredCounts: {query: 0, jobs: 0, read: 0}, services: ($s | split("\n") | map(select(. != "") | split("\t") | {role: .[0], taskDefinition: .[1], image: .[2]}))}')"
    step "next human action: initialize both runtime secrets out of band, then run --stage secrets-check"
    ;;
  secrets-check)
    staging_plan_shape
    secrets_initialized
    write_record secrets '{"secrets": {"principals": "initialized", "cursor-key": "initialized"}}'
    ;;
  activation-check)
    jq -e '.variables.enable_runtime.value == true and
      ([.variables.service_desired_counts.value[]] | all(. == 0 or . == 1) and any(. == 1)) and
      ([.resource_changes[]? | select(.change.actions != ["no-op"])] | length > 0 and
        all(.type == "aws_ecs_service" and .change.actions == ["update"] and
          ((.change.before | del(.desired_count)) == (.change.after | del(.desired_count)))))' "$SC_TMP/plan.json" >/dev/null ||
      refuse "$EX_APPROVAL" plan-not-activation "the activation plan may only update ECS service desired counts to 0 or 1"
    expected="activate-$revision-${plan_sha:0:16}"
    [[ $(sc_opt authorize-activation) == "$expected" ]] ||
      refuse "$EX_APPROVAL" activation-not-authorized "--authorize-activation must be the human-issued activate-<revision>-<first 16 hex of the activation plan SHA-256>"
    ls "$record_dir/staging-$revision-"*.json >/dev/null 2>&1 ||
      refuse "$EX_PRECONDITION" staging-record-missing "no staging record for revision $revision"
    published=$(published_digests)
    [[ $(registry_digests) == "$published" ]] || fail "$EX_FAILED" digest-drift "registry digests differ from the publish record"
    verify_services "$revision" "$cluster" "$repositories" '{"query":0,"jobs":0,"read":0}'
    secrets_initialized
    sc_spend_gate "$(sc_opt max-run-cost-usd)"
    write_record activation-readiness "$(jq -cn --argjson d "$published" --argjson c "$(jq -c '.variables.service_desired_counts.value' "$SC_TMP/plan.json")" \
      --arg spend "$SC_ACTUAL_SPEND" --arg bound "$(sc_opt max-run-cost-usd)" \
      '{digests: $d, plannedDesiredCounts: $c, actualSpendUsd: $spend, runBoundUsd: $bound, authorization: "verified"}')"
    step "next human action: apply the approved activation plan yourself, then run --stage activation-verify"
    ;;
  activation-verify)
    counts=$(jq -c '.variables.service_desired_counts.value' "$SC_TMP/plan.json")
    jq -e 'all(.[]; . == 0 or . == 1) and any(.[]; . == 1)' <<<"$counts" >/dev/null ||
      refuse "$EX_APPROVAL" plan-not-activation "the activation plan must run at least one task and at most one per role"
    [[ $(tf_output service_desired_counts | jq -cS .) == "$(jq -cS . <<<"$counts")" ]] ||
      refuse "$EX_PRECONDITION" state-counts "the applied state does not match the activation plan"
    published=$(published_digests)
    [[ $(registry_digests) == "$published" ]] || fail "$EX_FAILED" digest-drift "registry digests differ from the publish record"
    verify_services "$revision" "$cluster" "$repositories" "$counts"
    write_record activation "$(jq -cn --argjson d "$published" --argjson c "$counts" --rawfile s "$SC_TMP/services.tsv" \
      '{digests: $d, desiredCounts: $c, services: ($s | split("\n") | map(select(. != "") | split("\t") | {role: .[0], taskDefinition: .[1], image: .[2]}))}')"
    step "next: scripts/smoke-test.sh --env course --base-url <ingress_base_url>"
    ;;
esac
done_ok "stage=$stage revision=$revision"
