#!/usr/bin/env bash
set -euo pipefail
umask 027
[[ $# == 4 && $1 =~ ^s3://[a-z0-9-]+/artifacts/[a-f0-9]{40}/emr$ &&
  $2 =~ ^[a-f0-9]{128}$ && $3 =~ ^fs-[0-9a-f]+$ && $4 =~ ^fsap-[0-9a-f]+$ ]]
release=$1 checksum=$2 filesystem=$3 access_point=$4
stage=$(mktemp -d)
trap 'if [[ -n $stage ]]; then rm -f -- "$stage"/spark.tgz "$stage"/emr-pipeline.sh; rmdir -- "$stage"; fi' EXIT
printf 'STEP bootstrap-spark\n'
aws s3 cp --only-show-errors "$release/spark-3.5.8-bin-hadoop3-scala2.13.tgz" "$stage/spark.tgz"
printf '%s  %s\n' "$checksum" "$stage/spark.tgz" | sha512sum -c -
sudo install -d -m 0755 /opt/scholarchain-spark
sudo tar --no-same-owner --strip-components=1 -xzf "$stage/spark.tgz" -C /opt/scholarchain-spark
test -f /opt/scholarchain-spark/jars/spark-core_2.13-3.5.8.jar
aws s3 cp --only-show-errors "$release/emr-pipeline.sh" "$stage/emr-pipeline.sh"
sudo install -m 0755 "$stage/emr-pipeline.sh" /usr/local/bin/scholarchain-emr-pipeline
printf 'STEP bootstrap-shared-filesystem\n'
command -v mount.efs >/dev/null || sudo timeout 180s dnf install -y amazon-efs-utils
# jq reads the upstream run manifests in the step's Spark-only resume mode (emr-pipeline.sh). Not
# fatal: without jq only resume mode is affected, and it refuses (reason=tool-missing) before Spark.
command -v jq >/dev/null || sudo timeout 180s dnf install -y jq || printf 'WARN bootstrap jq not installed\n' >&2
sudo install -d -m 0755 /mnt/scholarchain
if ! mountpoint -q /mnt/scholarchain; then
  sudo timeout 90s mount -t efs -o "tls,iam,accesspoint=$access_point,noresvport" "$filesystem":/ /mnt/scholarchain
fi
printf 'STEP bootstrap-ready\n'
