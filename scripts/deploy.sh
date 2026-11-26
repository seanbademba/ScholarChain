#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/phase12-common.sh"
need terraform git jq shasum aws
[[ $# == 3 ]] || fail "usage: deploy.sh --publish|--verify APPROVED_TFPLAN APPROVED_SHA256"
mode=$1
[[ $mode == --publish || $mode == --verify ]] || fail "unknown deployment mode"
revision=$(clean_source)
plan=$(absolute_path "$2")
approved_plan "$plan" "$3"
tf show -json "$plan" | jq -e --arg revision "$revision" \
  '.variables.artifact_revision.value == $revision' >/dev/null || fail "plan revision differs from source"
match_account
repositories=$(tf_output ecr_repositories)
account=$(tf_output account_id | jq -er '.')
environment=$(tf_output environment | jq -er '.')
[[ $environment == course || $environment == persistent ]] || fail "unknown state environment"
tf show -json "$plan" | jq -e --arg account "$account" --arg environment "$environment" \
  '.variables.account_id.value == $account and .variables.environment.value == $environment' >/dev/null ||
  fail "plan does not match the initialized state"
registry="$account.dkr.ecr.us-east-1.amazonaws.com"
for role in query jobs read; do
  repository=$(jq -er --arg role "$role" '.[$role]' <<<"$repositories")
  [[ $repository == "$registry/scholarchain/$environment/$role" ]] || fail "unexpected registry for $role"
done
if [[ $mode == --verify ]]; then
  step "verify revision=$revision"
  verify_revision "$revision" "$(tf_output ecs_cluster | jq -er '.')" "$repositories"
  exit
fi
need docker sbt
step "build-amd64 revision=$revision"
(cd "$repo_root" && SCHOLARCHAIN_IMAGE_TAG="$revision" DOCKER_DEFAULT_PLATFORM=linux/amd64 sbt dockerLocal)
image="scholarchain-services:$revision"
[[ $(docker image inspect "$image" --format '{{.Os}}/{{.Architecture}}') == linux/amd64 ]] ||
  fail "the local image is not linux/amd64"
config_digest=$(docker image inspect "$image" --format '{{.Id}}')
[[ $config_digest =~ ^sha256:[a-f0-9]{64}$ ]] || fail "local build has no valid image configuration digest"
[[ $(clean_source) == "$revision" ]] || fail "source changed during build"
credentials=$(mktemp -d)
trap 'rm -f -- "$credentials/config.json"; rmdir -- "$credentials"' EXIT
step "registry-authentication"
aws_cli ecr get-login-password |
  docker --config "$credentials" login --username AWS --password-stdin "$registry"
registry_image() {
  aws_cli ecr batch-get-image --repository-name "$1" --image-ids "imageTag=$revision" \
    --accepted-media-types application/vnd.docker.distribution.manifest.v2+json application/vnd.oci.image.manifest.v1+json
}

matching_image() {
  jq -er --arg config "$config_digest" '
    select((.images | length) == 1 and ((.failures // []) | length) == 0) |
    .images[0] | select((.imageManifest | fromjson).config.digest == $config) |
    .imageId.imageDigest | select(test("^sha256:[a-f0-9]{64}$"))
  '
}
for role in query jobs read; do
  repository=$(jq -er --arg role "$role" '.[$role]' <<<"$repositories")
  name="scholarchain/$environment/$role"
  status=$(registry_image "$name")
  if jq -e '(.images | length) == 0 and ((.failures // []) | length) == 1 and .failures[0].failureCode == "ImageNotFound"' <<<"$status" >/dev/null; then
    step "publish role=$role revision=$revision"
    docker tag "$image" "$repository:$revision"
    if ! docker --config "$credentials" push "$repository:$revision"; then
      step "publish interrupted; checking committed immutable tag role=$role"
    fi
    status=$(registry_image "$name")
  fi
  digest=$(matching_image <<<"$status") ||
    fail "$role tag missing or immutable image differs from the current build; review the earlier release evidence before retrying"
  step "image-verified role=$role revision=$revision digest=$digest"
done
step "images-published revision=$revision; review infrastructure and verify after deployment"
