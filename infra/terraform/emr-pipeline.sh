#!/usr/bin/env bash
set -euo pipefail
umask 027
trap 'printf "FAILED bounded-emr line=%s\n" "$LINENO" >&2' ERR
[[ $# == 4 && $1 =~ ^scholarchain-(course|persistent)-[0-9]{12}-data$ &&
  $2 =~ ^[a-f0-9]{40}$ && $3 =~ ^[a-z0-9-]{1,36}$ &&
  $4 =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]]
bucket=$1 revision=$2 nonce=$3 created_at=$4
release="s3://$bucket/artifacts/$revision/emr"
output="curated/phase12/$nonce/hadoop"
# Java 17 is selected explicitly, never from PATH: on the EMR 7.14.0 primary the plain `java` on
# PATH is Java 8, and the ER and Spark jars are class file version 61 (live failure on
# p14-enriched-02, UnsupportedClassVersionError). The candidates are fixed and ordered:
# /usr/lib/jvm/jre-17 (EMR Release Guide, "Configure applications to use a specific Java Virtual
# Machine", Hadoop JAVA_HOME 17 example) and the Amazon Corretto 17 x86_64 home (EMR Serverless
# User Guide, "Using Java 17"). The first one whose java reports java.specification.version = 17
# is used; otherwise the step fails before any job starts.
JAVA17=""
for candidate in /usr/lib/jvm/jre-17 /usr/lib/jvm/java-17-amazon-corretto.x86_64; do
  [[ -x $candidate/bin/java ]] || continue
  # Captured first, then matched: grep -q on a live pipe could SIGPIPE java under pipefail.
  props=$(timeout 30s "$candidate/bin/java" -XshowSettings:properties -version 2>&1) || continue
  if grep -Eq '^[[:space:]]*java\.specification\.version = 17$' <<<"$props"; then
    JAVA17=$candidate
    break
  fi
done
if [[ -z $JAVA17 ]]; then
  printf 'FAILED Java 17 runtime not found at /usr/lib/jvm/jre-17 or /usr/lib/jvm/java-17-amazon-corretto.x86_64\n' >&2
  exit 1
fi
printf 'STEP java17 home=%s\n' "$JAVA17"
"$JAVA17/bin/java" -version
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
# Every staged input is required (DBLP plus the Crossref, OpenAlex and ORCID enrichment), at fixed
# keys under raw/bounded/, and each must be 1 byte to 10 MB and carry a full-object SHA-256
# checksum (staged with aws s3 cp --checksum-algorithm SHA256). A missing, oversized or
# unchecksummed input stops the run before any job starts. The snapshot label is derived from
# those checksums: course-bounded-<first 16 hex of sha256 over "<flag> <sha256 hex>" lines in
# this order>. scripts/run-bounded-pipeline.sh (course_key and the course snapshot label) uses the
# same keys, flags, order and derivation, and records the same label.
inputs=(
  "dblp raw/bounded/dblp.xml"
  "crossref raw/bounded/crossref-works.jsonl"
  "openalex-works raw/bounded/openalex-works.jsonl"
  "openalex-authors raw/bounded/openalex-authors.jsonl"
  "orcid-ids raw/bounded/orcid-ids.txt"
)
input_args=()
label_lines=""
for entry in "${inputs[@]}"; do
  flag=${entry%% *} key=${entry#* }
  head=$(aws s3api head-object --bucket "$bucket" --key "$key" --checksum-mode ENABLED \
    --query '[ContentLength, ChecksumSHA256, ChecksumType]' --output text)
  read -r bytes sum ctype <<<"$head"
  if [[ ! $bytes =~ ^[0-9]{1,8}$ ]] || (( bytes == 0 || bytes > 10000000 )); then
    printf 'FAILED bounded input %s must be between 1 and 10000000 bytes\n' "$key" >&2
    exit 1
  fi
  if [[ ! $sum =~ ^[A-Za-z0-9+/]{43}=$ || ! $ctype =~ ^(FULL_OBJECT|None)$ ]]; then
    printf 'FAILED bounded input %s has no full-object SHA-256 checksum\n' "$key" >&2
    exit 1
  fi
  hex=$(printf '%s' "$sum" | base64 --decode | od -An -v -tx1 | tr -d ' \n')
  [[ $hex =~ ^[a-f0-9]{64}$ ]]
  label_lines+="$flag $hex"$'\n'
  input_args+=("--$flag" "s3a://$bucket/$key")
done
snapshot="course-bounded-$(printf '%s' "$label_lines" | sha256sum | cut -c1-16)"
[[ $snapshot =~ ^course-bounded-[a-f0-9]{16}$ ]]
export SCHOLARCHAIN_PIPELINE__MAX_INPUT_RECORDS=10000
printf 'STEP hadoop-distributed inputs=%s snapshot=%s\n' "${#inputs[@]}" "$snapshot"
hadoop jar hadoop.jar \
  "${input_args[@]}" --snapshot "$snapshot" \
  --nonce "$nonce" --created-at "$created_at" --output-root "s3a://$bucket/$output" \
  --reducers 2 --max-record-bytes 262144 | tee hadoop.log
hadoop_run=$(sed -nE 's/^run run:(v1):([a-f0-9]{64}) complete;.*$/\1-\2/p' hadoop.log)
[[ $hadoop_run =~ ^v1-[a-f0-9]{64}$ ]]
aws s3 sync --only-show-errors "s3://$bucket/$output/" "$work/hadoop/"
printf 'STEP entity-resolution-bounded\n'
# ER runs as a local JVM on the primary node (m5.xlarge, 16 GiB), after the Hadoop client has
# exited and before spark-submit starts, so only the primary daemons run beside it. Measured
# 2026-11-29 on the enriched-2026-11-29 set (5,106 input records, 591,954 decisions) with this
# assembly: -Xmx3g and -Xmx4g ran out of heap, -Xmx5g passed under heavy GC, and -Xmx6g passed
# with 5.9 GB peak RSS. 6g keeps a margin over the 4-5g threshold and fits beside the documented
# primary daemon heaps for m5.xlarge (RM, proxy and JobHistory 2416 MiB each, NameNode 1843 MiB).
# An OutOfMemoryError ends the JVM at once instead of leaving the step to the 70-minute timeout.
"$JAVA17/bin/java" -Xmx6g -XX:+ExitOnOutOfMemoryError -cp entity.jar io.scholarchain.er.Main --input-root "$work/hadoop" \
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
# The custom Spark has no spark-env.sh, so the driver JVM comes from JAVA_HOME. The YARN AM and
# executors get the same home explicitly (EMR Release Guide, "Override the JVM setting with Apache
# Spark", EMR 7.0.0+ example: spark.executorEnv.JAVA_HOME and spark.yarn.appMasterEnv.JAVA_HOME).
# EMR's core-site io.compression.codecs names the LZO codecs, which are not on the custom Spark
# classpath. TextInputFormat then fails on the first read (live failure on p14-enriched-03:
# "Compression codec com.hadoop.compression.lzo.LzoCodec not found"). Spark reads only plain
# .jsonl inputs, so it gets codecs that ship in its bundled Hadoop 3.3.4. This is set for Spark
# only; Hadoop and the EMR configuration are unchanged.
JAVA_HOME="$JAVA17" HADOOP_CONF_DIR=/etc/hadoop/conf /opt/scholarchain-spark/bin/spark-submit \
  --class io.scholarchain.spark.Main --master yarn --deploy-mode client \
  --conf spark.yarn.appMasterEnv.JAVA_HOME="$JAVA17" --conf spark.executorEnv.JAVA_HOME="$JAVA17" \
  --conf spark.hadoop.fs.defaultFS=file:/// \
  --conf spark.hadoop.io.compression.codecs=org.apache.hadoop.io.compress.DefaultCodec,org.apache.hadoop.io.compress.GzipCodec,org.apache.hadoop.io.compress.BZip2Codec \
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
