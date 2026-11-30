#!/usr/bin/env bash
set -euo pipefail
umask 027
trap 'printf "FAILED bounded-emr line=%s\n" "$LINENO" >&2' ERR
[[ ($# == 4 || $# == 14) && $1 =~ ^scholarchain-(course|persistent)-[0-9]{12}-data$ &&
  $2 =~ ^[a-f0-9]{40}$ && $3 =~ ^[a-z0-9-]{1,36}$ &&
  $4 =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]]
bucket=$1 revision=$2 nonce=$3 created_at=$4
# Spark-only resume (human-authorized, explicit opt-in): exactly these ten words after the four
# positional arguments, in this order. Resume never runs `hadoop jar` or entity resolution and
# never recomputes: it validates the named upstream Hadoop run (S3, synced into this run's work
# directory) and ER run (EFS) and refuses, with a distinct reason and exit 65, on any mismatch.
#   --resume-hadoop-run v1-<64 hex> --resume-er-run v1-<64 hex> --resume-snapshot <label>
#   --resume-hadoop-manifest-sha256 <64 hex> --resume-upstream-nonce <nonce>
resume=0
resume_refuse() { # $1 reason, $2 message; exit 65 (no ERR trap: exit is not a failed command)
  printf 'FAILED bounded-emr resume-refused reason=%s %s\n' "$1" "$2" >&2
  exit 65
}
if [[ $# == 14 ]]; then
  [[ $5 == --resume-hadoop-run && $7 == --resume-er-run && $9 == --resume-snapshot &&
    ${11} == --resume-hadoop-manifest-sha256 && ${13} == --resume-upstream-nonce ]] ||
    resume_refuse arguments "resume options must be given exactly once, in the documented order"
  resume=1 resume_hadoop_run=$6 resume_er_run=$8 resume_snapshot=${10} resume_manifest_sha=${12} upstream_nonce=${14}
  [[ $resume_hadoop_run =~ ^v1-[a-f0-9]{64}$ && $resume_er_run =~ ^v1-[a-f0-9]{64}$ &&
    $resume_snapshot =~ ^course-bounded-[a-f0-9]{16}$ && $resume_manifest_sha =~ ^[a-f0-9]{64}$ &&
    $upstream_nonce =~ ^[a-z0-9-]{1,36}$ ]] || resume_refuse arguments "a resume value is malformed"
  [[ $upstream_nonce != "$nonce" ]] || resume_refuse nonce-not-fresh "resume publishes under a fresh nonce, not the upstream nonce"
  command -v jq >/dev/null || resume_refuse tool-missing "jq is required to read the upstream run manifests"
fi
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
# Resume stages only the Spark jar, so neither the Hadoop nor the ER jar exists in its work dir.
mods="hadoop entity spark"
((resume == 0)) || mods=spark
for mod in $mods; do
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

# ---- resume validation (resume mode only) -----------------------------------------------------
# resume_manifest ROOT TOKEN LABEL: sets rm_file to ROOT's single run manifest for TOKEN, after
# requiring its run-level _SUCCESS. Sets a global instead of printing, so a refusal exits the
# script itself, not a command substitution.
resume_manifest() {
  local dirs n
  dirs=$(find "$1/manifests/run-manifests" -mindepth 2 -maxdepth 2 -type d -name "run=$2" 2>/dev/null || true)
  n=$(grep -c . <<<"$dirs" || true)
  ((n == 1)) || resume_refuse "$3-manifest-missing" "expected one run manifest directory run=$2 under $1, found $n"
  [[ -f $dirs/_SUCCESS ]] || resume_refuse "$3-marker-missing" "no run-level _SUCCESS for run=$2 under $1 (run incomplete)"
  [[ -f $dirs/manifest.json && -s $dirs/manifest.json ]] || resume_refuse "$3-manifest-missing" "no manifest.json for run=$2 under $1"
  rm_file=$dirs/manifest.json
}
# resume_dataset ROOT DATASET TOKEN LABEL SNAPSHOT_PARTITIONED: every run=TOKEN partition of
# DATASET must hold _SUCCESS and at least one non-empty part-*.jsonl; with snapshot partitions
# (Hadoop), each must sit under snapshot=<resume snapshot>.
resume_dataset() {
  local dirs dir parent
  dirs=$(find "$1/curated/$2" -type d -name "run=$3" 2>/dev/null || true)
  [[ -n $dirs ]] || resume_refuse "$4-part-missing" "no run=$3 partition of $2 under $1"
  while IFS= read -r dir; do
    if [[ $5 == 1 ]]; then
      parent=${dir%/*}
      [[ ${parent##*/} == "snapshot=$resume_snapshot" ]] ||
        resume_refuse snapshot-mismatch "$2 partition $dir is not under snapshot=$resume_snapshot"
    fi
    [[ -f $dir/_SUCCESS ]] || resume_refuse "$4-marker-missing" "no _SUCCESS in $dir"
    [[ -n $(find "$dir" -maxdepth 1 -type f -name 'part-*.jsonl' -size +0c -print -quit) ]] ||
      resume_refuse "$4-part-missing" "no non-empty part-*.jsonl in $dir"
  done <<<"$dirs"
}
if ((resume == 1)); then
  printf 'STEP resume-validate hadoop=%s er=%s snapshot=%s upstream=%s\n' \
    "$resume_hadoop_run" "$resume_er_run" "$resume_snapshot" "$upstream_nonce"
  # The staged inputs must still derive the snapshot the upstream runs were built from.
  [[ $snapshot == "$resume_snapshot" ]] ||
    resume_refuse snapshot-mismatch "staged inputs derive $snapshot, not $resume_snapshot"
  upstream="curated/phase12/$upstream_nonce/hadoop"
  aws s3 sync --only-show-errors "s3://$bucket/$upstream/" "$work/hadoop/"
  # Hadoop: run ID, nonce, snapshot and the exact manifest bytes (SHA-256).
  resume_manifest "$work/hadoop" "$resume_hadoop_run" hadoop
  hadoop_manifest=$rm_file
  got=$(jq -er '.runId' "$hadoop_manifest" 2>/dev/null || true)
  [[ $got == "run:v1:${resume_hadoop_run#v1-}" ]] || resume_refuse hadoop-run-mismatch "Hadoop manifest runId is '$got', not $resume_hadoop_run"
  jq -e --arg n "$upstream_nonce" '.nonce == $n' "$hadoop_manifest" >/dev/null 2>&1 ||
    resume_refuse upstream-nonce-mismatch "Hadoop manifest nonce is not $upstream_nonce"
  jq -e --arg s "$resume_snapshot" '(.inputs | length) > 0 and ([.inputs[].snapshot] | unique) == [$s]' "$hadoop_manifest" >/dev/null 2>&1 ||
    resume_refuse snapshot-mismatch "Hadoop manifest inputs are not all snapshot $resume_snapshot"
  got=$(sha256sum "$hadoop_manifest" | cut -c1-64)
  [[ $got == "$resume_manifest_sha" ]] || resume_refuse hadoop-manifest-sha256-mismatch "Hadoop manifest sha256 is $got, not $resume_manifest_sha"
  for ds in normalized-works author-mentions publication-teams coauthor-pairs; do
    resume_dataset "$work/hadoop" "$ds" "$resume_hadoop_run" hadoop 1
  done
  # ER (EFS only): run ID, nonce, lineage to exactly this Hadoop manifest, and snapshot.
  resume_manifest "$shared/entity" "$resume_er_run" er
  er_manifest=$rm_file
  got=$(jq -er '.runId' "$er_manifest" 2>/dev/null || true)
  [[ $got == "run:v1:${resume_er_run#v1-}" ]] || resume_refuse er-run-mismatch "ER manifest runId is '$got', not $resume_er_run"
  jq -e --arg n "$upstream_nonce" '.nonce == $n' "$er_manifest" >/dev/null 2>&1 ||
    resume_refuse upstream-nonce-mismatch "ER manifest nonce is not $upstream_nonce"
  jq -e --arg h "$resume_manifest_sha" '[.inputs[] | select(.dataset == "hadoop-run-manifest")] | length == 1 and .[0].checksumSha256 == $h' \
    "$er_manifest" >/dev/null 2>&1 || resume_refuse lineage-mismatch "ER manifest does not reference Hadoop manifest sha256 $resume_manifest_sha"
  jq -e --arg s "$resume_snapshot" '([.inputs[] | select(.dataset != "er-policy") | .snapshot] | unique) == [$s]' "$er_manifest" >/dev/null 2>&1 ||
    resume_refuse snapshot-mismatch "ER manifest inputs are not all snapshot $resume_snapshot"
  for ds in match-decisions canonical-researchers authorships; do
    resume_dataset "$shared/entity" "$ds" "$resume_er_run" er 0
  done
  hadoop_run=$resume_hadoop_run entity_run=$resume_er_run
  printf 'STEP resume-validated hadoop=%s er=%s (no Hadoop or ER job runs)\n' "$hadoop_run" "$entity_run"
else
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
fi # The Hadoop and ER block above is kept unindented so its existing static checks still match.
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
  --checkpoint-dir "${staging_fs%/}/tmp/scholarchain-$nonce/checkpoints" \
  --hadoop-root "$work/hadoop" --hadoop-run "$hadoop_run" \
  --er-root "$shared/entity" --er-run "$entity_run" --out "$shared/graph" \
  --nonce "$nonce" --created-at "$created_at" --code-version "$revision" | tee spark.log
spark_run=$(sed -nE 's/^[[:space:]]*"runId"[[:space:]]*:[[:space:]]*"run:(v1):([a-f0-9]{64})".*$/\1-\2/p' spark.log)
[[ $spark_run =~ ^v1-[a-f0-9]{64}$ ]]
# Resume provenance: the upstream runs this Spark run was resumed from, published before the run
# manifests. Spark's own run manifest also lists both upstream manifests by SHA-256.
if ((resume == 1)); then
  jq -n --arg n "$nonce" --arg u "$upstream_nonce" --arg h "$hadoop_run" --arg e "$entity_run" --arg s "$spark_run" \
    --arg snap "$resume_snapshot" --arg hm "$resume_manifest_sha" --arg r "$revision" --arg c "$created_at" \
    '{schemaVersion: 1, kind: "spark-resume", nonce: $n, createdAt: $c, codeVersion: $r, snapshot: $snap,
      upstream: {nonce: $u, hadoopRun: $h, hadoopManifestSha256: $hm, entityResolutionRun: $e,
                 hadoopRoot: ("curated/phase12/" + $u + "/hadoop/")},
      sparkRun: $s}' >"$work/resume-provenance.json"
  aws s3 cp --only-show-errors "$work/resume-provenance.json" "s3://$bucket/graph/phase12/$nonce/resume/provenance.json"
fi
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
printf 'STEP pipeline-complete hadoop=%s entity=%s spark=%s resume=%s\n' "$hadoop_run" "$entity_run" "$spark_run" "$resume"
