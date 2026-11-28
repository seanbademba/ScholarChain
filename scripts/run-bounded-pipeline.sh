#!/usr/bin/env bash
# The approved bounded Hadoop -> entity resolution -> Spark path, and nothing else.
#
#   local   runs the three stages with sbt on the committed bounded DBLP sample (or another file
#           of at most 10 MB), writing outputs to a new directory outside the repository. No AWS.
#   course  starts one execution of the Terraform-managed Step Functions state machine on the idle
#           Terraform-managed EMR cluster (managed auto-termination stays in Terraform), polls it
#           to a terminal state within the state machine's own 80-minute bound, and records the
#           published run manifests. The cluster itself is never created, scaled or terminated here.
#
# Record: one new file under reports/deployments/<env>/ with the dataset snapshot, run IDs,
# configuration and output locations, created with '>' under set -C.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/run-bounded-pipeline.sh --env local --nonce ID --created-at YYYY-MM-DDTHH:MM:SSZ
                                       --out NEW_DIR [--dblp FILE] [--windows YYYY-YYYY]
       scripts/run-bounded-pipeline.sh --env course --nonce ID --created-at YYYY-MM-DDTHH:MM:SSZ
                                       --approved-run --max-run-cost-usd N

  --nonce        1-36 characters [a-z0-9-]; one fresh run per nonce
  --out          (local) new directory outside the repository for all stage outputs
  --dblp         (local) DBLP XML, at most 10 MB (default datasets/samples/dblp/dblp-sample.xml)
  --approved-run (course) explicit operator confirmation that the human approved this run

Environment (names only): course needs AWS_PROFILE or other short-lived course credentials and
SCHOLARCHAIN_BUDGET_NAME; local needs sbt and a JDK and reads no AWS settings.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "local course" "nonce created-at out dblp windows max-run-cost-usd" "approved-run" "$@"
nonce=$(sc_opt nonce)
created_at=$(sc_opt created-at)
[[ $nonce =~ ^[a-z0-9-]{1,36}$ ]] || refuse "$EX_USAGE" nonce "--nonce must be 1-36 characters of [a-z0-9-]"
[[ $created_at =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]] || refuse "$EX_USAGE" created-at "--created-at must be YYYY-MM-DDTHH:MM:SSZ"
readonly max_input_bytes=10000000 max_input_records=10000
sc_tmpdir

record_dir="$SC_ROOT/reports/deployments/$SC_ENV"
write_pipeline_record() { # $1 JSON body, $2 result (succeeded, failed, timed-out, start-failed)
  local record
  sc_check_record_root "$record_dir"
  mkdir -p -- "$record_dir"
  record="$record_dir/pipeline-$nonce-$(sc_stamp)-$(sc_nonce).json"
  [[ ! -e $record ]] || fail "$EX_FAILED" record-exists "record path already exists"
  jq -n --argjson body "$1" --arg result "$2" --arg env "$SC_ENV" --arg rev "$revision" --arg n "$nonce" --arg c "$created_at" --arg at "$(sc_utc)" \
    '{schemaVersion: 1, kind: "bounded-pipeline", result: $result, environment: $env, codeVersion: $rev, nonce: $n, createdAt: $c, recordedAt: $at} + $body' >"$record"
  step "record-created path=${record#"$SC_ROOT"/} result=$2 sha256=$(sha256 "$record")"
}

if [[ $SC_ENV == local ]]; then
  sc_forbid approved-run max-run-cost-usd
  sc_prepare_env
  need sbt jq shasum git timeout
  sc_java17
  revision=$(sc_revision_or_dirty)
  dblp=$(sc_abs "$(sc_opt dblp "$SC_ROOT/datasets/samples/dblp/dblp-sample.xml")")
  [[ -f $dblp && ! -L $dblp ]] || refuse "$EX_USAGE" dblp-missing "the DBLP input must be a regular file"
  bytes=$(wc -c <"$dblp" | tr -d ' ')
  ((bytes > 0 && bytes <= max_input_bytes)) || refuse "$EX_PRECONDITION" input-bound "the bounded corpus must be 1-$max_input_bytes bytes"
  out=$(sc_opt out)
  [[ $out == /* && $out != *..* ]] || refuse "$EX_USAGE" out-path "--out must be an absolute path without '..'"
  [[ ! -e $out && ! -L $out ]] || refuse "$EX_USAGE" out-exists "--out must be a new directory"
  out_parent=$(cd -- "$(dirname -- "$out")" && pwd -P) || refuse "$EX_USAGE" out-parent "the parent of --out must exist"
  out="$out_parent/${out##*/}"
  sc_outside_repo "$out" || refuse "$EX_USAGE" inside-repository "pipeline outputs stay outside the repository"
  mkdir -- "$out"
  # sbt splits runMain arguments on whitespace; the in-repository sample is passed relative to the
  # repository (sbt's working directory), and other paths must not contain whitespace.
  dblp_arg=${dblp#"$SC_ROOT"/}
  [[ $dblp_arg =~ ^[A-Za-z0-9._/-]+$ && $out =~ ^/[A-Za-z0-9._/-]+$ ]] ||
    refuse "$EX_USAGE" path-characters "--dblp and --out paths may contain only [A-Za-z0-9._/-] (no whitespace)"
  windows=$(sc_opt windows "")
  [[ -z $windows || $windows =~ ^[0-9]{4}-[0-9]{4}$ ]] || refuse "$EX_USAGE" windows "--windows must be YYYY-YYYY"
  snapshot="local-bounded-$(sha256 "$dblp" | cut -c1-16)"
  export SCHOLARCHAIN_PIPELINE__MAX_INPUT_RECORDS=$max_input_records
  run_sbt() { (cd -- "$SC_ROOT" && sc_bounded 2400 sbt -batch -no-colors "$2") | tee "$SC_TMP/$1.log"; }
  run_id() { sed -nE 's/^.*run run:(v1):([a-f0-9]{64}) complete;.*$/\1-\2/p' | tail -n 1; }

  step "hadoop-bounded snapshot=$snapshot"
  run_sbt hadoop "hadoop/Test/runMain io.scholarchain.hadoop.PipelineTool --dblp $dblp_arg --snapshot $snapshot --nonce $nonce --created-at $created_at --output-root $out/hadoop --reducers 2 --max-record-bytes 262144"
  hadoop_run=$(run_id <"$SC_TMP/hadoop.log")
  [[ $hadoop_run =~ ^v1-[a-f0-9]{64}$ ]] || fail "$EX_FAILED" hadoop-run "the Hadoop stage did not report a run ID"
  step "entity-resolution-bounded"
  run_sbt entity "entityResolution/runMain io.scholarchain.er.Main --input-root $out/hadoop --input-run $hadoop_run --output-root $out/entity --nonce $nonce --created-at $created_at"
  entity_run=$(run_id <"$SC_TMP/entity.log")
  [[ $entity_run =~ ^v1-[a-f0-9]{64}$ ]] || fail "$EX_FAILED" entity-run "the entity-resolution stage did not report a run ID"
  step "spark-local"
  spark_args="--master local[2] --partitions 4 --hadoop-root $out/hadoop --hadoop-run $hadoop_run --er-root $out/entity --er-run $entity_run --out $out/graph --nonce $nonce --created-at $created_at --code-version $revision"
  [[ -z $windows ]] || spark_args="$spark_args --windows $windows"
  run_sbt spark "sparkAnalytics/Test/runMain io.scholarchain.spark.Main $spark_args"
  spark_run=$(sed -nE 's/^.*"runId"[[:space:]]*:[[:space:]]*"run:(v1):([a-f0-9]{64})".*$/\1-\2/p' "$SC_TMP/spark.log" | tail -n 1)
  [[ $spark_run =~ ^v1-[a-f0-9]{64}$ ]] || fail "$EX_FAILED" spark-run "the Spark stage did not report a run ID"
  body=$(jq -cn --arg dblp "${dblp#"$SC_ROOT"/}" --arg dsha "$(sha256 "$dblp")" --arg bytes "$bytes" --arg snap "$snapshot" \
    --arg h "$hadoop_run" --arg e "$entity_run" --arg s "$spark_run" --arg out "$out" --arg w "$windows" '
    {dataset: {path: $dblp, sha256: $dsha, bytes: ($bytes | tonumber), snapshot: $snap},
     runIds: {hadoop: $h, entityResolution: $e, spark: $s},
     configuration: {reducers: 2, maxRecordBytes: 262144, maxInputRecords: 10000, sparkMaster: "local[2]", partitions: 4, windows: $w},
     outputs: {hadoop: ($out + "/hadoop"), entityResolution: ($out + "/entity"), graph: ($out + "/graph")}}')
else
  sc_forbid out dblp windows
  sc_has approved-run || refuse "$EX_APPROVAL" run-not-approved "--approved-run is required for a course pipeline execution"
  sc_prepare_env
  need terraform jq aws git shasum timeout
  revision=$(sc_clean_revision)
  match_account
  [[ $(tf_output emr_revision | jq -er '.') == "$revision" ]] || refuse "$EX_PRECONDITION" emr-revision "the EMR release revision differs from the checked-out source"
  machine=$(tf_output pipeline_arn | jq -er 'select(. != null)') || refuse "$EX_PRECONDITION" emr-disabled "the bounded pipeline is not enabled in the applied state"
  cluster=$(tf_output emr_cluster_id | jq -er 'select(. != null)')
  bucket=$(tf_output data_bucket | jq -er '.')
  [[ $bucket =~ ^scholarchain-course-[0-9]{12}-data$ ]] || refuse "$EX_ENV" bucket "unexpected course data bucket"
  step "check-bounded-emr cluster=$cluster"
  status=$(sc_aws_read emr describe-cluster --cluster-id "$cluster" --query Cluster.Status.State --output text)
  [[ $status == WAITING ]] || refuse "$EX_PRECONDITION" emr-busy "EMR is not idle; state=$status"
  running=$(sc_aws_read stepfunctions list-executions --state-machine-arn "$machine" --status-filter RUNNING --max-items 1 --output json)
  jq -e '.executions | length == 0' <<<"$running" >/dev/null || refuse "$EX_PRECONDITION" already-running "a bounded pipeline execution is already running"
  input=$(sc_aws_read s3api head-object --bucket "$bucket" --key raw/bounded/dblp.xml --output json) ||
    refuse "$EX_PRECONDITION" input-missing "the bounded corpus raw/bounded/dblp.xml is not staged"
  bytes=$(jq -er '.ContentLength' <<<"$input")
  ((bytes > 0 && bytes <= max_input_bytes)) || refuse "$EX_PRECONDITION" input-bound "the bounded corpus must be 1-$max_input_bytes bytes"
  sc_spend_gate "$(sc_opt max-run-cost-usd)"
  payload=$(jq -cn --arg nonce "$nonce" --arg date "$created_at" '{nonce: $nonce, createdAt: $date}')
  # The execution name is the nonce, so a retried start cannot create a second execution.
  # From here on an execution may exist and be billed, so every exit path writes a record.
  attempt_body() { # $1 execution ARN or "", $2 last observed state
    jq -cn --arg x "$1" --arg s "$2" --arg c "$cluster" --arg m "$machine" --argjson input "$input" \
      '{execution: (if $x == "" then null else $x end), lastState: $s, emrCluster: $c, stateMachine: $m,
        dataset: {bytes: $input.ContentLength, etag: $input.ETag, versionId: ($input.VersionId // null), snapshot: "phase12-bounded"}}'
  }
  execution=$(sc_aws_write stepfunctions start-execution --state-machine-arn "$machine" \
    --name "$nonce" --input "$payload" --query executionArn --output text) || {
    write_pipeline_record "$(attempt_body "" start-unconfirmed)" start-failed
    fail "$EX_FAILED" start-execution "start-execution failed or timed out; an execution named $nonce may still exist, check Step Functions"
  }
  step "execution-started arn=$execution"
  deadline=$((SECONDS + 5100))
  state=unknown
  while :; do
    if ((SECONDS >= deadline)); then
      write_pipeline_record "$(attempt_body "$execution" "$state")" timed-out
      fail "$EX_TIMEOUT" polling-deadline "confirm EMR state through the authorized human workflow"
    fi
    state=$(sc_aws_read stepfunctions describe-execution --execution-arn "$execution" --query status --output text) || state=unreadable
    case $state in
      SUCCEEDED) break ;;
      RUNNING | unreadable) sleep 30 ;;
      *)
        write_pipeline_record "$(attempt_body "$execution" "$state")" failed
        fail "$EX_FAILED" execution "status=$state; review Step Functions and EMR evidence"
        ;;
    esac
  done
  step "execution-succeeded"
  run_of() {
    sc_aws_read s3api list-objects-v2 --bucket "$bucket" --prefix "$1" --max-items 1000 --output json |
      jq -r '[.Contents[]?.Key | capture("/run-manifests/.*/run=(?<r>v1-[0-9a-f]{64})/_SUCCESS$") | .r] | unique | if length == 1 then .[0] else "" end'
  }
  entity_run=$(run_of "graph/phase12/$nonce/entity/")
  spark_run=$(run_of "graph/phase12/$nonce/graph/")
  hadoop_run=$(run_of "curated/phase12/$nonce/hadoop/")
  [[ $entity_run =~ ^v1- && $spark_run =~ ^v1- ]] || fail "$EX_FAILED" run-manifests "the published run manifests were not found"
  body=$(jq -cn --argjson input "$input" --arg b "$bucket" --arg n "$nonce" --arg h "$hadoop_run" --arg e "$entity_run" \
    --arg s "$spark_run" --arg x "$execution" --arg c "$cluster" '
    {dataset: {uri: ("s3://" + $b + "/raw/bounded/dblp.xml"), bytes: $input.ContentLength, etag: $input.ETag,
               versionId: ($input.VersionId // null), snapshot: "phase12-bounded"},
     runIds: {hadoop: (if $h == "" then null else $h end), entityResolution: $e, spark: $s},
     execution: $x, emrCluster: $c,
     configuration: {reducers: 2, maxRecordBytes: 262144, maxInputRecords: 10000, stepTimeout: "70m", stateMachineTimeoutSeconds: 4800},
     outputs: {hadoop: ("s3://" + $b + "/curated/phase12/" + $n + "/hadoop/"),
               entityResolution: ("s3://" + $b + "/graph/phase12/" + $n + "/entity/"),
               graph: ("s3://" + $b + "/graph/phase12/" + $n + "/graph/")}}')
fi

write_pipeline_record "$body" succeeded
done_ok "env=$SC_ENV nonce=$nonce"
