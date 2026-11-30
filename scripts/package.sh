#!/usr/bin/env bash
# Local packaging: the Hadoop, entity-resolution, Spark and services assemblies (byte-
# reproducible jars; the image is NOT claimed to be reproducible, because its RUN layer varies)
# and the services image, tagged with the full commit SHA and built for the ECS target platform
# (linux/amd64, infra/terraform/runtime.tf). Uses the build's own packaging tasks (build-engineer
# owns them) and then verifies their output independently:
#   - every artifact in target/package-manifest.json exists with the recorded SHA-256 and size,
#     and target/package-manifest.sha256 verifies;
#   - the image in the manifest carries the commit tag, the requested platform, and is the exact
#     image (configuration digest) the local Docker daemon holds under that reference;
#   - the source did not change during the build.
#   - when lambdas/model-proxy/build.sh exists, the model-proxy zip is built and its SHA-256 is
#     added to the manifest (modelProxy) and to the checksum list.
# Nothing is pushed: publication to ECR is scripts/deploy.sh --stage publish; the proxy zip is
# uploaded by the human-applied Terraform plan.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/package.sh --env local [--platform linux/amd64|linux/arm64] [--allow-dirty]

  --platform     image platform (default linux/amd64, the only deployable one)
  --allow-dirty  build an uncommitted tree with the tag "local" (never deployable)

Prerequisites: a JDK, sbt, and Docker with buildx. Outputs stay under target/.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "local" "platform" "allow-dirty" "$@"
platform=$(sc_opt platform linux/amd64)
[[ $platform == linux/amd64 || $platform == linux/arm64 ]] || refuse "$EX_USAGE" platform "--platform must be linux/amd64 or linux/arm64"
if [[ $platform != linux/amd64 ]] && ! sc_has allow-dirty; then
  # Only linux/amd64 matches the ECS X86_64 target; any other platform gets the non-deployable
  # tag "local", never a commit SHA, so it cannot be published by scripts/deploy.sh.
  refuse "$EX_USAGE" platform-not-deployable "--platform $platform is local-only; add --allow-dirty to build it with the tag local"
fi
sc_prepare_env
need sbt docker jq shasum git timeout
sc_java17
sc_bounded 30 docker buildx version >/dev/null || fail "$EX_UNAVAILABLE" buildx "docker buildx is required"

if sc_has allow-dirty; then
  revision=$(sc_revision_or_dirty)
  tag=local
  step "warning tag=local revision=$revision; this image is never deployable"
else
  revision=$(sc_clean_revision)
  tag=$revision
fi
[[ $platform == linux/amd64 ]] || step "warning platform=$platform does not match the linux/amd64 ECS target; not deployable"

manifest="$SC_ROOT/target/package-manifest.json"
checksums="$SC_ROOT/target/package-manifest.sha256"
step "build revision=$revision tag=$tag platform=$platform"
(
  cd -- "$SC_ROOT"
  export SCHOLARCHAIN_IMAGE_TAG=$tag SCHOLARCHAIN_IMAGE_PLATFORM=$platform
  sc_bounded 3600 sbt -batch -no-colors packageAll
) || fail "$EX_FAILED" build "sbt packageAll failed"

step "verify-artifacts"
[[ -f $manifest && -f $checksums ]] || fail "$EX_FAILED" manifest-missing "the build did not write target/package-manifest.json and .sha256"
jq -e '.schemaVersion == 1 and (.artifacts | length == 4) and
  ([.artifacts[].project] == ["hadoop", "entityResolution", "sparkAnalytics", "services"])' "$manifest" >/dev/null ||
  fail "$EX_FAILED" manifest-shape "unexpected package manifest shape"
while IFS=$'\t' read -r path sha bytes; do
  [[ $path =~ ^[A-Za-z0-9._/-]+\.jar$ && $path != /* && $path != *..* ]] || fail "$EX_FAILED" artifact-path "unexpected artifact path"
  [[ -f $SC_ROOT/$path ]] || fail "$EX_FAILED" artifact-missing "$path"
  [[ $(sha256 "$SC_ROOT/$path") == "$sha" && $(wc -c <"$SC_ROOT/$path" | tr -d ' ') == "$bytes" ]] ||
    fail "$EX_FAILED" artifact-checksum "$path differs from the manifest"
  pass "artifact path=$path sha256=$sha"
done < <(jq -r '.artifacts[] | [.path, .sha256, (.bytes | tostring)] | @tsv' "$manifest")
(cd -- "$SC_ROOT" && shasum -a 256 -c "$checksums" >/dev/null) || fail "$EX_FAILED" checksum-list "target/package-manifest.sha256 does not verify"

step "verify-image"
jq -e --arg tag "$tag" --arg p "$platform" '.image != null and .image.tag == $tag and .image.platform == $p and
  (.image.os + "/" + .image.architecture) == $p and (.image.imageId | test("^sha256:[a-f0-9]{64}$")) and
  .image.servicesJarSha256 == (.artifacts[] | select(.project == "services") | .sha256)' "$manifest" >/dev/null ||
  fail "$EX_FAILED" image-manifest "the image entry does not match the tag, platform and services jar"
reference=$(jq -er '.image.reference' "$manifest")
image_id=$(jq -er '.image.imageId' "$manifest")
[[ $(sc_bounded 60 docker image inspect "$reference" --format '{{.Id}} {{.Os}}/{{.Architecture}}') == "$image_id $platform" ]] ||
  fail "$EX_FAILED" image-mismatch "the local daemon's $reference differs from the manifest"
pass "image reference=$reference id=$image_id platform=$platform"

# External model proxy package (model-proxy contract v1). The builder lambdas/model-proxy/build.sh
# is maintained outside this script; it is only run here. Its zip is the Terraform input
# var.model_proxy_package (default target/model-proxy/scholarchain-model-proxy.zip) and is recorded in
# the manifest (modelProxy) and the checksum list, so a plan's source_code_hash can be compared with
# modelProxy.sha256Base64. Absent builder: skipped, and a proxy-enabled plan then fails its
# package precondition.
proxy_builder="$SC_ROOT/lambdas/model-proxy/build.sh"
proxy_rel=target/model-proxy/scholarchain-model-proxy.zip
proxy_zip="$SC_ROOT/$proxy_rel"
if [[ -f $proxy_builder && ! -L $proxy_builder ]]; then
  need openssl
  sc_tmpdir
  step "model-proxy-build builder=lambdas/model-proxy/build.sh out=$proxy_rel"
  mkdir -p -- "$SC_ROOT/target/model-proxy"
  rm -f -- "$proxy_zip"
  sc_bounded 900 bash "$proxy_builder" "$proxy_zip" || fail "$EX_FAILED" model-proxy-build "lambdas/model-proxy/build.sh failed"
  [[ -f $proxy_zip && ! -L $proxy_zip && -s $proxy_zip ]] || fail "$EX_FAILED" model-proxy-missing "the builder did not write $proxy_rel"
  proxy_bytes=$(wc -c <"$proxy_zip" | tr -d ' ')
  # Lambda's direct-upload limit for a .zip deployment package is 50 MB.
  ((proxy_bytes <= 52428800)) || fail "$EX_FAILED" model-proxy-size "$proxy_rel is $proxy_bytes bytes, over the 50 MB direct-upload limit"
  proxy_sha=$(sha256 "$proxy_zip")
  proxy_b64=$(openssl dgst -sha256 -binary "$proxy_zip" | openssl base64 -A)
  jq --arg p "$proxy_rel" --arg s "$proxy_sha" --arg b "$proxy_b64" --argjson n "$proxy_bytes" \
    '. + {modelProxy: {path: $p, sha256: $s, sha256Base64: $b, bytes: $n, builder: "lambdas/model-proxy/build.sh"}}' \
    "$manifest" >"$SC_TMP/package-manifest.json" || fail "$EX_FAILED" model-proxy-manifest "the manifest could not be extended"
  mv -f -- "$SC_TMP/package-manifest.json" "$manifest"
  printf '%s  %s\n' "$proxy_sha" "$proxy_rel" >>"$checksums"
  (cd -- "$SC_ROOT" && shasum -a 256 -c "$checksums" >/dev/null) || fail "$EX_FAILED" checksum-list "target/package-manifest.sha256 does not verify after adding the model proxy"
  pass "model-proxy path=$proxy_rel sha256=$proxy_sha sha256Base64=$proxy_b64 bytes=$proxy_bytes"
else
  step "model-proxy-skipped reason=builder-absent path=lambdas/model-proxy/build.sh"
fi

if ! sc_has allow-dirty; then
  [[ $(sc_clean_revision) == "$revision" ]] || refuse "$EX_PRECONDITION" source-changed "the source changed during packaging"
fi
step "package-manifest sha256=$(sha256 "$manifest") path=target/package-manifest.json"
done_ok "revision=$revision tag=$tag platform=$platform"
