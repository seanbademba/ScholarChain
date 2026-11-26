#!/usr/bin/env bash
set -euo pipefail
umask 027
trap 'printf "FAILED bounded-emr line=%s\n" "$LINENO" >&2' ERR
[[ $# == 4 && $1 =~ ^scholarchain-(course|persistent)-[0-9]{12}-data$ &&
  $2 =~ ^[a-f0-9]{40}$ && $3 =~ ^[a-z0-9-]{1,36}$ &&
  $4 =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]]
bucket=$1 revision=$2 nonce=$3 created_at=$4
snapshot="phase12-bounded"
release="s3://$bucket/artifacts/$revision/emr"
output="curated/phase12/$nonce/hadoop"
shared=/mnt/scholarchain
mountpoint -q "$shared"
work="$shared/work/$nonce"
mkdir -p "$shared/work" "$shared/entity" "$shared/graph"
# One fresh bounded execution per nonce. Old runs remain available for evidence.
mkdir "$work"
cd "$work"
for mod in hadoop entity spark; do
  aws s3 cp --only-show-errors "$release/$mod.jar" "$mod.jar"
done
bytes=$(aws s3api head-object --bucket "$bucket" --key "raw/bounded/dblp.xml" --query ContentLength --output text)
if [[ ! $bytes =~ ^[0-9]{1,8}$ ]] || (( bytes == 0 || bytes > 10000000 )); then
  printf 'FAILED bounded corpus must be between 1 and 10000000 bytes\n' >&2
  exit 1
fi
export SCHOLARCHAIN_PIPELINE__MAX_INPUT_RECORDS=10000
printf 'STEP hadoop-distributed\n'
hadoop jar hadoop.jar io.scholarchain.hadoop.PipelineTool \
  --dblp "s3a://$bucket/raw/bounded/dblp.xml" --snapshot "$snapshot" \
  --nonce "$nonce" --created-at "$created_at" --output-root "s3a://$bucket/$output" \
  --reducers 2 --max-record-bytes 262144 | tee hadoop.log
hadoop_run=$(sed -nE 's/^run run:(v1):([a-f0-9]{64}) complete;.*$/\1-\2/p' hadoop.log)
[[ $hadoop_run =~ ^v1-[a-f0-9]{64}$ ]]
aws s3 sync --only-show-errors "s3://$bucket/$output/" "$work/hadoop/"
printf 'STEP entity-resolution-bounded\n'
java -Xmx1g -cp entity.jar io.scholarchain.er.Main --input-root "$work/hadoop" \
  --input-run "$hadoop_run" --output-root "$shared/entity" --nonce "$nonce" \
  --created-at "$created_at" | tee entity.log
entity_run=$(sed -nE 's/^run run:(v1):([a-f0-9]{64}) complete;.*$/\1-\2/p' entity.log)
[[ $entity_run =~ ^v1-[a-f0-9]{64}$ ]]
printf 'STEP spark-yarn-a1\n'
staging_fs=$(HADOOP_CONF_DIR=/etc/hadoop/conf hdfs getconf -confKey fs.defaultFS)
if [[ ! $staging_fs =~ ^hdfs://[a-zA-Z0-9][a-zA-Z0-9.-]*(:[0-9]{1,5})?/?$ ]]; then
  printf 'FAILED Spark YARN staging requires an explicit HDFS authority\n' >&2
  exit 1
fi
HADOOP_CONF_DIR=/etc/hadoop/conf /opt/scholarchain-spark/bin/spark-submit \
  --class io.scholarchain.spark.Main --master yarn --deploy-mode client \
  --conf spark.hadoop.fs.defaultFS=file:/// \
  --conf spark.yarn.stagingDir="${staging_fs%/}/tmp/scholarchain-$nonce" \
  --conf spark.dynamicAllocation.enabled=false --num-executors 1 \
  --driver-memory 2g --executor-memory 2g --executor-cores 1 \
  "$work/spark.jar" --master yarn --partitions 4 \
  --hadoop-root "$work/hadoop" --hadoop-run "$hadoop_run" \
  --er-root "$shared/entity" --er-run "$entity_run" --out "$shared/graph" \
  --nonce "$nonce" --created-at "$created_at" --code-version "$revision" | tee spark.log
spark_run=$(sed -nE 's/^[[:space:]]*"runId"[[:space:]]*:[[:space:]]*"run:(v1):([a-f0-9]{64})".*$/\1-\2/p' spark.log)
[[ $spark_run =~ ^v1-[a-f0-9]{64}$ ]]
# Publish only this run's partition paths. The service reads the equivalent EFS paths.
for stage in entity graph; do
  token=$entity_run
  [[ $stage != graph ]] || token=$spark_run
  target="s3://$bucket/graph/phase12/$nonce/$stage"
  aws s3 sync --only-show-errors --exclude '*' --include "*/run=$token/*" \
    --exclude '*_SUCCESS' "$shared/$stage/" "$target/"
  manifest=$(find "$shared/$stage" -path "*/run-manifests/*/run=$token/_SUCCESS" -print)
  [[ -f $manifest ]]
  manifest_key="${manifest#"$shared/$stage/"}"
  # Transfer child publish markers first and the single run manifest marker last.
  aws s3 sync --only-show-errors --exclude '*' --include "*/run=$token/*_SUCCESS" \
    --exclude "$manifest_key" "$shared/$stage/" "$target/"
  aws s3 cp --only-show-errors "$manifest" "$target/$manifest_key"
done
printf 'STEP pipeline-complete hadoop=%s entity=%s spark=%s\n' "$hadoop_run" "$entity_run" "$spark_run"
