#!/bin/bash
set -euo pipefail
scratch="$(cd "$(dirname "$0")" && pwd -P)"
export PATH=/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin
docker_local() {
  /usr/bin/env -i PATH="$PATH" /usr/local/bin/docker --config "$scratch/docker-config" --host "unix://$HOME/.docker/run/docker.sock" "$@"
}
base=public.ecr.aws/amazonlinux/amazonlinux:2023-minimal
docker_local buildx version
docker_local pull --platform linux/arm64 "$base"
docker_local image inspect --format '{{index .RepoDigests 0}}' "$base" > "$scratch/evidence/base-image.txt"
cat "$scratch/evidence/base-image.txt"
