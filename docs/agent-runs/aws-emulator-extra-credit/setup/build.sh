#!/bin/bash
set -euo pipefail
scratch="$(cd "$(dirname "$0")" && pwd -P)"
export PATH=/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin
docker_local() {
  /usr/bin/env -i PATH="$PATH" /usr/local/bin/docker --config "$scratch/docker-config" --host "unix://$HOME/.docker/run/docker.sock" "$@"
}
cd "$scratch/build"
shasum -a 256 -c "$scratch/evidence/rpm.sha256"
image=scholarchain/aws-emulator:1.0.665-arm64
docker_local build --network none --platform linux/arm64 --progress plain --tag "$image" . 2>&1 | tee "$scratch/evidence/build.log"
docker_local image inspect --format '{{json .Id}} {{json .Os}} {{json .Architecture}}' "$image" | tee "$scratch/evidence/image.txt"
docker_local run --pull never --rm --network none --platform linux/arm64 "$image" --version | tee "$scratch/evidence/version.txt"
grep -F '1.0.665' "$scratch/evidence/version.txt"
