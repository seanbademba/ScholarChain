#!/usr/bin/env bash
# The approved bounded Hadoop -> entity resolution -> Spark path, and nothing else.
#
#   --sample-set ID names a versioned input set under datasets/samples/sets/ID/. Its five inputs
#           sit at fixed relative paths, and each must be a regular file of 1 byte to 10 MB that
#           matches its datasets/checksums.sha256 entry.
#           Local (optional): runs those five files instead of --dblp and the enrichment options;
#           without it local keeps its existing inputs. Either way the local snapshot label is
#           content-hashed (local-bounded-<hex>).
#           Course pipeline (required): refused without it, before any AWS call. EMR reads the
#           five fixed raw/bounded/ keys; before starting, each staged object must have the set
#           file's size and a full-object SHA-256 checksum equal to the set file's sha256. The
#           snapshot label is course-bounded-<first 16 hex of sha256 over "<flag> <sha256>"
#           lines in flag order>, which infra/terraform/emr-pipeline.sh derives from the same
#           staged checksums, so the record and the Hadoop run name the same label.
#
#   local   runs the three stages with sbt on the committed bounded DBLP sample (or another file
#           of at most 10 MB), writing outputs to a new directory outside the repository. No AWS.
#   course  starts one execution of the Terraform-managed Step Functions state machine on the idle
#           Terraform-managed EMR cluster (managed auto-termination stays in Terraform), polls it
#           to a terminal state within the state machine's own 80-minute bound, and records the
#           published run manifests. The cluster itself is never created, scaled or terminated here.
#   course --stage load
#           (Phase 14) starts the Terraform-managed one-off snapshot loader task exactly once with
#           ecs run-task (client token derived from the nonce), for the Spark and entity-resolution
#           runs of one SUCCEEDED pipeline record, waits for it to stop within a bound derived from
#           the loader's own deadline, reads its single LOAD-RESULT line from CloudWatch Logs and
#           verifies the outcome read-only (task exit code, the ArtifactRegistry Neptune completion
#           record, an S3 Vectors index sample). It creates no infrastructure, pushes no image and
#           never stops, scales or deletes anything.
#
# Record: one new file under reports/deployments/<env>/ with the dataset snapshot, run IDs,
# configuration and output locations, created with '>' under set -C. The load stage writes
# load-<nonce>-*.json (succeeded, failed, timed-out or start-failed) on every exit after run-task.
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/run-bounded-pipeline.sh --env local --nonce ID --created-at YYYY-MM-DDTHH:MM:SSZ
                                       --out NEW_DIR [--dblp FILE] [--windows YYYY-YYYY]
                                       [--crossref FILE] [--openalex-works FILE]
                                       [--openalex-authors FILE] [--orcid-ids FILE]
       scripts/run-bounded-pipeline.sh --env local --nonce ID --created-at YYYY-MM-DDTHH:MM:SSZ
                                       --out NEW_DIR --sample-set SET [--windows YYYY-YYYY]
       scripts/run-bounded-pipeline.sh --env course --nonce ID --created-at YYYY-MM-DDTHH:MM:SSZ
                                       --approved-run --max-run-cost-usd N --sample-set SET
                                       [--resume-hadoop-run v1-HEX --resume-er-run v1-HEX
                                        --resume-snapshot course-bounded-HEX
                                        --resume-hadoop-manifest-sha256 HEX --resume-upstream-nonce ID]
       scripts/run-bounded-pipeline.sh --env course --stage load --nonce ID --created-at YYYY-MM-DDTHH:MM:SSZ
                                       --pipeline-record reports/deployments/course/pipeline-....json
                                       --approved-run --max-run-cost-usd N [--load-steps graph,vectors]

  --nonce           1-36 characters [a-z0-9-]; one fresh run per nonce (load: also the run-task
                    client token scholarchain-load-<nonce>, reused only within 24 hours)
  --out             (local) new directory outside the repository for all stage outputs
  --dblp            (local) DBLP XML, at most 10 MB (default datasets/samples/dblp/dblp-sample.xml)
  --crossref, --openalex-works, --openalex-authors, --orcid-ids
                    (local) optional enrichment inputs, each at most 10 MB (for example the
                    datasets/samples/ files); course always reads all five staged inputs:
                    raw/bounded/dblp.xml, crossref-works.jsonl, openalex-works.jsonl,
                    openalex-authors.jsonl and orcid-ids.txt
  --sample-set      versioned set datasets/samples/sets/SET/ (SET: [a-z0-9-], at most 64
                    characters): dblp/dblp-sample.xml, crossref/works.jsonl, openalex/works.jsonl,
                    openalex/authors.jsonl, orcid/orcid-ids.txt, each checked against
                    datasets/checksums.sha256. Local (optional): replaces --dblp and the four
                    enrichment options. Course pipeline (required): each staged raw/bounded/
                    object must carry the set file's size and SHA-256 (stage with aws s3 cp
                    --checksum-algorithm SHA256); the snapshot label is derived from them
  --approved-run   (course) explicit operator confirmation that the human approved this run
  --stage           pipeline (default) or load (course only)
  --pipeline-record (load) a succeeded course pipeline record; its Spark and entity-resolution run
                    IDs must equal the loader task definition's configured runs
  --load-steps      (load) graph, vectors or graph,vectors (default graph,vectors)
  --resume-*        (course pipeline) Spark-only resume from an existing upstream run: all five
                    or none. Runs only Spark, on the named Hadoop run (S3) and ER run (EFS), after
                    the EMR step checks run IDs, markers, part files, the snapshot, the Hadoop
                    manifest SHA-256 and the ER -> Hadoop lineage; any mismatch refuses. Never runs
                    Hadoop or ER. Publishes under the fresh --nonce, which must differ from
                    --resume-upstream-nonce; every spend, account and approval gate still applies

Environment (names only): course needs AWS_PROFILE or other short-lived course credentials and
SCHOLARCHAIN_BUDGET_NAME; local needs sbt and a JDK and reads no AWS settings.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "local course" "nonce created-at out dblp windows max-run-cost-usd stage pipeline-record load-steps crossref openalex-works openalex-authors orcid-ids sample-set resume-hadoop-run resume-er-run resume-snapshot resume-hadoop-manifest-sha256 resume-upstream-nonce" "approved-run" "$@"
nonce=$(sc_opt nonce)
created_at=$(sc_opt created-at)
[[ $nonce =~ ^[a-z0-9-]{1,36}$ ]] || refuse "$EX_USAGE" nonce "--nonce must be 1-36 characters of [a-z0-9-]"
[[ $created_at =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$ ]] || refuse "$EX_USAGE" created-at "--created-at must be YYYY-MM-DDTHH:MM:SSZ"
stage=$(sc_opt stage pipeline)
case $stage in
  pipeline) sc_forbid pipeline-record load-steps ;;
  load)
    [[ $SC_ENV == course ]] || refuse "$EX_USAGE" stage-unsupported "--stage load runs only with --env course"
    sc_forbid out dblp windows crossref openalex-works openalex-authors orcid-ids sample-set
    ;;
  *) refuse "$EX_USAGE" stage "--stage must be pipeline or load" ;;
esac
# Spark-only resume (course pipeline only, explicit opt-in): all five options or none. The EMR step
# re-validates them against the upstream outputs (Hadoop in S3, ER on EFS) and never runs Hadoop
# or ER in this mode; here the Hadoop run, its manifest SHA-256 and the snapshot are checked
# read-only before start-execution.
readonly resume_opts="resume-hadoop-run resume-er-run resume-snapshot resume-hadoop-manifest-sha256 resume-upstream-nonce"
resume=0 resume_json=null
resume_given=0
for o in $resume_opts; do ! sc_has "$o" || resume_given=$((resume_given + 1)); done
if ((resume_given > 0)); then
  [[ $SC_ENV == course && $stage == pipeline ]] ||
    refuse "$EX_USAGE" option-not-applicable "the --resume-* options apply only to --env course --stage pipeline"
  ((resume_given == 5)) || refuse "$EX_USAGE" resume-incomplete "resume needs all of: --${resume_opts// / --}"
  resume=1
  r_hadoop=$(sc_opt resume-hadoop-run) r_er=$(sc_opt resume-er-run) r_snap=$(sc_opt resume-snapshot)
  r_sha=$(sc_opt resume-hadoop-manifest-sha256) r_up=$(sc_opt resume-upstream-nonce)
  [[ $r_hadoop =~ ^v1-[a-f0-9]{64}$ && $r_er =~ ^v1-[a-f0-9]{64}$ ]] ||
    refuse "$EX_USAGE" resume-run-id "--resume-hadoop-run and --resume-er-run must be v1-<64 hex>"
  [[ $r_snap =~ ^course-bounded-[a-f0-9]{16}$ ]] || refuse "$EX_USAGE" resume-snapshot "--resume-snapshot must be course-bounded-<16 hex>"
  [[ $r_sha =~ ^[a-f0-9]{64}$ ]] || refuse "$EX_USAGE" resume-manifest-sha256 "--resume-hadoop-manifest-sha256 must be 64 lowercase hex"
  [[ $r_up =~ ^[a-z0-9-]{1,36}$ ]] || refuse "$EX_USAGE" resume-upstream-nonce "--resume-upstream-nonce must be 1-36 characters of [a-z0-9-]"
  [[ $r_up != "$nonce" ]] || refuse "$EX_USAGE" resume-nonce-not-fresh "--nonce must be fresh, not the upstream nonce"
  resume_json=$(jq -cn --arg h "$r_hadoop" --arg e "$r_er" --arg s "$r_snap" --arg m "$r_sha" --arg u "$r_up" \
    '{hadoopRun: $h, erRun: $e, snapshot: $s, hadoopManifestSha256: $m, upstreamNonce: $u}')
fi
readonly max_input_bytes=10000000 max_input_records=10000
# Pipeline inputs, as io.scholarchain.hadoop.PipelineTool flags: DBLP plus the Crossref, OpenAlex
# and ORCID enrichment. Course reads all five from fixed keys next to dblp.xml (they must match
# infra/terraform/emr-pipeline.sh); local takes the enrichment inputs as optional files.
readonly enrichment_flags="crossref openalex-works openalex-authors orcid-ids"
course_key() {
  case $1 in
    dblp) printf 'raw/bounded/dblp.xml\n' ;;
    crossref) printf 'raw/bounded/crossref-works.jsonl\n' ;;
    openalex-works) printf 'raw/bounded/openalex-works.jsonl\n' ;;
    openalex-authors) printf 'raw/bounded/openalex-authors.jsonl\n' ;;
    orcid-ids) printf 'raw/bounded/orcid-ids.txt\n' ;;
    *) fail "$EX_FAILED" internal "unknown pipeline input $1" ;;
  esac
}
# A versioned sample set's five inputs, relative to datasets/samples/sets/<set>/.
set_rel() {
  case $1 in
    dblp) printf 'dblp/dblp-sample.xml\n' ;;
    crossref) printf 'crossref/works.jsonl\n' ;;
    openalex-works) printf 'openalex/works.jsonl\n' ;;
    openalex-authors) printf 'openalex/authors.jsonl\n' ;;
    orcid-ids) printf 'orcid/orcid-ids.txt\n' ;;
    *) fail "$EX_FAILED" internal "unknown pipeline input $1" ;;
  esac
}
# load_sample_set: resolve --sample-set strictly under datasets/samples/sets/ and fill set_inputs
# with [{name, path, sha256, bytes}] in PipelineTool flag order. Fails closed on a name that is not
# a plain [a-z0-9-] word, a set or input directory that is a symlink or resolves elsewhere, a
# missing or non-regular file, a file outside 1 byte to 10 MB, and a file without exactly one
# matching datasets/checksums.sha256 entry. Reads local files only.
sample_set="" set_inputs='[]'
load_sample_set() {
  local sets="$SC_ROOT/datasets/samples/sets" sums="$SC_ROOT/datasets/checksums.sha256" dir flag rel file fbytes sum want
  sample_set=$(sc_opt sample-set)
  [[ ${#sample_set} -le 64 && $sample_set =~ ^[a-z0-9]+(-[a-z0-9]+)*$ ]] ||
    refuse "$EX_USAGE" sample-set-name "--sample-set must be a set name of [a-z0-9-] words (no '/', '.' or '..'), at most 64 characters"
  dir="$sets/$sample_set"
  [[ -d $dir && ! -L $dir && $(cd -- "$dir" && pwd -P) == "$dir" ]] ||
    refuse "$EX_USAGE" sample-set-unknown "no versioned sample set '$sample_set' under datasets/samples/sets/"
  [[ -f $sums && ! -L $sums ]] || refuse "$EX_PRECONDITION" sample-set-unverified "datasets/checksums.sha256 is missing"
  for flag in dblp $enrichment_flags; do
    rel=$(set_rel "$flag")
    file="$dir/$rel"
    [[ -f $file && ! -L $file && $(cd -- "${file%/*}" && pwd -P) == "${file%/*}" ]] ||
      refuse "$EX_PRECONDITION" sample-set-file-missing "sample set $sample_set has no regular file $rel"
    fbytes=$(wc -c <"$file" | tr -d ' ')
    ((fbytes > 0 && fbytes <= max_input_bytes)) ||
      refuse "$EX_PRECONDITION" input-bound "$rel in sample set $sample_set must be 1-$max_input_bytes bytes"
    sum=$(sha256 "$file")
    want=$(awk -v p="samples/sets/$sample_set/$rel" '$2 == p { print $1 }' "$sums")
    [[ $want =~ ^[a-f0-9]{64}$ && $want == "$sum" ]] ||
      refuse "$EX_PRECONDITION" sample-set-unverified "$rel in sample set $sample_set does not match exactly one datasets/checksums.sha256 entry"
    set_inputs=$(jq -c --arg n "$flag" --arg p "datasets/samples/sets/$sample_set/$rel" --arg s "$sum" --arg b "$fbytes" \
      '. + [{name: $n, path: $p, sha256: $s, bytes: ($b | tonumber)}]' <<<"$set_inputs")
  done
  step "sample-set id=$sample_set inputs=$(jq -r 'length' <<<"$set_inputs")"
}
sc_tmpdir

record_dir="$SC_ROOT/reports/deployments/$SC_ENV"
write_record() { # $1 file prefix, $2 kind, $3 JSON body, $4 result
  local record
  sc_check_record_root "$record_dir"
  mkdir -p -- "$record_dir"
  record="$record_dir/$1-$nonce-$(sc_stamp)-$(sc_nonce).json"
  [[ ! -e $record ]] || fail "$EX_FAILED" record-exists "record path already exists"
  jq -n --argjson body "$3" --arg kind "$2" --arg result "$4" --arg env "$SC_ENV" --arg rev "$revision" --arg n "$nonce" --arg c "$created_at" --arg at "$(sc_utc)" \
    '{schemaVersion: 1, kind: $kind, result: $result, environment: $env, codeVersion: $rev, nonce: $n, createdAt: $c, recordedAt: $at} + $body' >"$record"
  step "record-created path=${record#"$SC_ROOT"/} result=$4 sha256=$(sha256 "$record")"
}
write_pipeline_record() { # $1 JSON body, $2 result (succeeded, failed, timed-out, start-failed, manifests-missing)
  write_record pipeline bounded-pipeline "$1" "$2"
}

# sc_try FUNCTION ARGS...: one bounded AWS call (sc_aws_read or sc_aws_write) that never ends the
# script. Its stdout is printed on success; on failure its FAILED lines (for example sc_bounded's
# reason=timeout) are downgraded to WARN so the script's last FAILED line stays authoritative, and
# the call's status is returned. `|| exit` inside the substitution keeps the ERR trap out of it.
sc_try() {
  local errs out status=0
  errs=$(mktemp "$SC_TMP/try.XXXXXXXX" || exit "$?") || errs=/dev/null
  out=$("$@" 2>>"$errs" || exit "$?") || status=$?
  if ((status == 0)); then
    cat -- "$errs" >&2 || true
    printf '%s\n' "$out"
  else
    sed 's/^FAILED /WARN /' "$errs" >&2 || true
  fi
  return "$status"
}

# ---- course snapshot load (--stage load) -------------------------------------------------------
if [[ $stage == load ]]; then
  sc_has approved-run || refuse "$EX_APPROVAL" run-not-approved "--approved-run is required for a course snapshot load"
  load_steps=$(sc_opt load-steps graph,vectors)
  case $load_steps in
    graph | vectors | graph,vectors) ;;
    *) refuse "$EX_USAGE" load-steps "--load-steps must be graph, vectors or graph,vectors" ;;
  esac
  max_run_cost=$(sc_opt max-run-cost-usd)
  # The pipeline record: an existing, succeeded course record created by this script.
  pipeline_rel=$(sc_opt pipeline-record)
  [[ $pipeline_rel =~ ^reports/deployments/course/pipeline-[a-z0-9-]{1,36}-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}\.json$ ]] ||
    refuse "$EX_USAGE" pipeline-record "--pipeline-record must be reports/deployments/course/pipeline-<nonce>-<stamp>-<id>.json"
  pipeline_file="$SC_ROOT/$pipeline_rel"
  sc_check_record_root "$record_dir"
  [[ -f $pipeline_file && ! -L $pipeline_file ]] || refuse "$EX_PRECONDITION" pipeline-record-missing "the pipeline record is not a regular file in this repository"
  jq -e '.schemaVersion == 1 and .kind == "bounded-pipeline" and .environment == "course" and .result == "succeeded" and
    (.runIds.spark | type == "string" and test("^v1-[a-f0-9]{64}$")) and
    (.runIds.entityResolution | type == "string" and test("^v1-[a-f0-9]{64}$"))' "$pipeline_file" >/dev/null 2>&1 ||
    refuse "$EX_PRECONDITION" pipeline-not-succeeded "the pipeline record is not a succeeded course bounded-pipeline record with Spark and entity-resolution run IDs"
  pipeline_sha=$(sha256 "$pipeline_file")
  # Run IDs: the record holds path tokens (v1-<hex>); the loader takes run IDs (run:v1:<hex>).
  graph_run="run:v1:$(jq -r '.runIds.spark | ltrimstr("v1-")' "$pipeline_file")"
  entity_run="run:v1:$(jq -r '.runIds.entityResolution | ltrimstr("v1-")' "$pipeline_file")"
  sc_prepare_env
  need terraform jq aws git shasum timeout
  revision=$(sc_clean_revision)
  match_account
  [[ $(tf_output service_revision | jq -er '.') == "$revision" ]] ||
    refuse "$EX_PRECONDITION" loader-revision "the applied service image revision differs from the checked-out source"
  loader=$(tf_output loader | jq -ec '
    select(type == "object") |
    select((.task_definition_arn | type == "string" and test("^arn:aws:ecs:us-east-1:[0-9]{12}:task-definition/scholarchain-course-loader:[0-9]+$")) and
      .cluster == "scholarchain-course" and .container == "loader" and .log_stream_prefix == "loader/loader" and
      .log_group == "/scholarchain/course/ecs/loader" and .artifact_registry_table == "scholarchain-course-ArtifactRegistry" and
      (.subnets | type == "array" and length >= 1 and all(type == "string" and test("^subnet-[a-f0-9]{8,17}$"))) and
      (.security_group | type == "string" and test("^sg-[a-f0-9]{8,17}$")) and
      (.image | type == "string") and (.neptune_target | type == "string" and test("^[a-z0-9.-]{1,253}:8182$")) and
      (.vector_bucket | type == "string" and test("^scholarchain-course-[0-9]{12}-vectors$")) and
      (.vector_indexes | type == "array" and length == 5 and all(type == "string" and test("^[a-z0-9-]{3,63}$"))))') ||
    refuse "$EX_PRECONDITION" loader-disabled "the applied state has no valid snapshot loader (needs the runtime, Neptune and runtime settings)"
  lget() { jq -er --arg k "$1" '.[$k]' <<<"$loader"; }
  task_def=$(lget task_definition_arn)
  cluster=$(lget cluster)
  container=$(lget container)
  log_group=$(lget log_group)
  stream_prefix=$(lget log_stream_prefix)
  image=$(lget image)
  neptune_target=$(lget neptune_target)
  registry_table=$(lget artifact_registry_table)
  vector_bucket=$(lget vector_bucket)
  security_group=$(lget security_group)
  subnets=$(jq -er '.subnets | join(",")' <<<"$loader")
  indexes=$(jq -er '.vector_indexes | join(" ")' <<<"$loader")
  # Review finding A1: the loader runs with its own task role and its own secret-free execution role.
  task_role=$(lget task_role)
  execution_role=$(lget execution_role) ||
    refuse "$EX_PRECONDITION" loader-roles "the applied state has no dedicated loader execution role; apply the reviewed plan first"
  [[ $task_role =~ ^arn:aws:iam::[0-9]{12}:role/scholarchain-course-ecs-loader$ &&
    $execution_role =~ ^arn:aws:iam::[0-9]{12}:role/scholarchain-course-ecs-loader-execution$ ]] ||
    refuse "$EX_PRECONDITION" loader-roles "the loader task and execution roles are not the dedicated loader roles"
  [[ $image == *.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/jobs:"$revision" ]] ||
    refuse "$EX_PRECONDITION" loader-image "the loader image is not the immutable jobs image at the checked-out revision"
  step "check-loader-task-definition definition=${task_def##*/}"
  tdef=$(sc_aws_read ecs describe-task-definition --task-definition "$task_def" --output json) ||
    fail "$EX_UNAVAILABLE" task-definition "the loader task definition could not be read"
  jq -e --arg c "$container" --arg img "$image" --arg rev "$revision" '.taskDefinition |
    .status == "ACTIVE" and (.containerDefinitions | length == 1) and
    (.containerDefinitions[0] | .name == $c and .image == $img and .command == ["load"] and ((.secrets // []) | length == 0) and
      ((.environment // []) | from_entries | .SCHOLARCHAIN_SERVICE_PROFILE == "configured" and .SCHOLARCHAIN_SERVICE_CODE_REVISION == $rev))' \
    <<<"$tdef" >/dev/null 2>&1 ||
    refuse "$EX_PRECONDITION" task-definition-mismatch "the registered loader task definition is not the reviewed one (image, command, secrets or revision)"
  jq -e --arg t "$task_role" --arg x "$execution_role" '.taskDefinition | .taskRoleArn == $t and .executionRoleArn == $x' \
    <<<"$tdef" >/dev/null 2>&1 ||
    refuse "$EX_PRECONDITION" loader-roles "the registered loader task definition does not use the dedicated loader task and execution roles"
  jq -e --arg g "$graph_run" --arg e "$entity_run" '.taskDefinition.containerDefinitions[0].environment | from_entries |
    .SCHOLARCHAIN_SERVICE_GRAPH_RUN_ID == $g and .SCHOLARCHAIN_SERVICE_ENTITY_RUN_ID == $e' <<<"$tdef" >/dev/null 2>&1 ||
    refuse "$EX_PRECONDITION" run-id-mismatch "the loader's configured runs (Terraform var.runtime) differ from the pipeline record; change var.runtime through a reviewed plan"
  family=$(jq -er '.taskDefinition.family' <<<"$tdef")
  deadline_ms=$(jq -r '.taskDefinition.containerDefinitions[0].environment | from_entries | .SCHOLARCHAIN_SERVICE_LOAD_DEADLINE_MS // "2700000"' <<<"$tdef")
  [[ $deadline_ms =~ ^[1-9][0-9]{4,6}$ ]] && ((deadline_ms >= 60000 && deadline_ms <= 7200000)) ||
    refuse "$EX_PRECONDITION" load-deadline "the loader deadline must be 60000-7200000 ms"
  running=$(sc_aws_read ecs list-tasks --cluster "$cluster" --family "$family" --desired-status RUNNING --output json) ||
    fail "$EX_UNAVAILABLE" list-tasks "running loader tasks could not be listed"
  jq -e '.taskArns | length == 0' <<<"$running" >/dev/null 2>&1 ||
    refuse "$EX_PRECONDITION" loader-running "a loader task is already running; wait for it to stop"
  sc_spend_gate "$max_run_cost"

  # Wait bound: the loader's own deadline plus 15 minutes for provisioning, image pull and stop.
  readonly poll_seconds=30
  max_polls=$(((deadline_ms / 1000 + 900) / poll_seconds))
  client_token="scholarchain-load-$nonce"
  overrides=$(jq -cn --arg c "$container" --arg n "$nonce" --arg s "$load_steps" \
    '{containerOverrides: [{name: $c, environment: [{name: "SCHOLARCHAIN_SERVICE_LOAD_NONCE", value: $n}, {name: "SCHOLARCHAIN_SERVICE_LOAD_STEPS", value: $s}]}]}')
  network="awsvpcConfiguration={subnets=[$subnets],securityGroups=[$security_group],assignPublicIp=DISABLED}"
  task_arn="" task_id="" log_stream="" last_status=not-started exit_code=null stop_code="" stopped_reason=""
  load_result=null result_lines=0 logs_read=0 verification='{}' failure_reason=""
  load_body() {
    jq -cn --arg pr "$pipeline_rel" --arg psha "$pipeline_sha" --arg g "$graph_run" --arg e "$entity_run" --arg steps "$load_steps" \
      --arg token "$client_token" --arg td "$task_def" --arg cl "$cluster" --arg arn "$task_arn" --arg ls "$last_status" \
      --arg ec "$exit_code" --arg sc "$stop_code" --arg sr "$stopped_reason" --arg lg "$log_group" --arg st "$log_stream" \
      --argjson lines "$result_lines" --argjson lr "$load_result" --argjson v "$verification" --arg fr "$failure_reason" \
      --argjson dl "$deadline_ms" --argjson mp "$max_polls" --argjson ps "$poll_seconds" --arg spend "${SC_ACTUAL_SPEND-}" --arg bound "$max_run_cost" '
      def opt: if . == "" then null else . end;
      {stage: "load", pipelineRecord: {path: $pr, sha256: $psha}, runIds: {graph: $g, entityResolution: $e},
       loadSteps: ($steps | split(",")), clientToken: $token,
       task: {arn: ($arn | opt), definition: $td, cluster: $cl, lastStatus: ($ls | opt),
              exitCode: (if $ec == "null" then null else ($ec | tonumber) end), stopCode: ($sc | opt), stoppedReason: ($sr | opt)},
       logs: {group: $lg, stream: ($st | opt), loadResultLines: $lines},
       loadResult: $lr, verification: $v, failureReason: ($fr | opt),
       configuration: {deadlineMs: $dl, maxPolls: $mp, pollSeconds: $ps},
       spend: {actualUsdBeforeRun: ($spend | opt), runBoundUsd: $bound}}'
  }
  load_started=0 load_recorded=0
  load_record() { # $1 result: succeeded, failed, timed-out, start-failed
    local body
    load_recorded=1
    body=$(load_body 2>/dev/null) || body=$(jq -cn --arg t "$task_arn" --arg r "$failure_reason" \
      '{stage: "load", task: {arn: (if $t == "" then null else $t end)}, failureReason: $r, bodyIncomplete: true}')
    write_record load snapshot-load "$body" "$1"
  }
  # From run-task on, a task may exist and be billed: every exit, including an unexpected one,
  # writes exactly one record.
  load_exit_guard() {
    if ((load_started == 1 && load_recorded == 0)); then
      failure_reason=${failure_reason:-unexpected-exit}
      load_record failed || true
    fi
  }
  trap 'load_exit_guard; sc_cleanup_tmp' EXIT
  load_started=1
  step "loader-run-task cluster=$cluster definition=${task_def##*/} client_token=$client_token"
  if ! started=$(sc_try sc_aws_write ecs run-task --cluster "$cluster" --task-definition "$task_def" --launch-type FARGATE \
    --platform-version 1.4.0 --count 1 --network-configuration "$network" --overrides "$overrides" \
    --client-token "$client_token" --started-by "$client_token" --output json); then
    last_status=start-unconfirmed failure_reason=run-task-error
    load_record start-failed
    fail "$EX_FAILED" run-task "run-task failed or timed out; a task may still exist (the same --nonce reuses client token $client_token for 24 hours); check ECS"
  fi
  task_arn=$(jq -er 'select(((.failures // []) | length) == 0 and ((.tasks // []) | length) == 1) | .tasks[0].taskArn |
    select(type == "string" and test("^arn:aws:ecs:us-east-1:[0-9]{12}:task/scholarchain-course/[a-f0-9]{32}$"))' <<<"$started" 2>/dev/null) || task_arn=""
  if [[ -z $task_arn ]]; then
    failure_reason=$(jq -r '[(.failures // [])[] | (.reason // "unknown" | tostring)] | join(",")' <<<"$started" 2>/dev/null | tr -cd 'A-Za-z0-9:,._-' | cut -c1-200) || failure_reason=""
    failure_reason="run-task-failures:${failure_reason:-unexpected-response}"
    load_record start-failed
    fail "$EX_FAILED" run-task "ECS did not start the loader task ($failure_reason)"
  fi
  task_id=${task_arn##*/}
  log_stream="$stream_prefix/$task_id"
  last_status=started
  step "loader-started task=$task_id max_wait_seconds=$((max_polls * poll_seconds))"
  task_json=""
  for ((poll = 1; poll <= max_polls; poll++)); do
    if task_json=$(sc_try sc_aws_read ecs describe-tasks --cluster "$cluster" --tasks "$task_arn" --output json); then
      last_status=$(jq -er '.tasks[0].lastStatus | select(type == "string" and test("^[A-Z_]{1,32}$"))' <<<"$task_json" 2>/dev/null) || last_status=unreadable
    else
      last_status=unreadable
    fi
    [[ $last_status != STOPPED ]] || break
    sleep "$poll_seconds"
  done
  if [[ $last_status != STOPPED ]]; then
    failure_reason=polling-deadline
    load_record timed-out
    fail "$EX_TIMEOUT" polling-deadline "the loader task did not stop within $((max_polls * poll_seconds))s (last status $last_status); it ends at its own deadline; check ECS and $log_group"
  fi
  exit_code=$(jq -r --arg c "$container" '[.tasks[0].containers[]? | select(.name == $c) | .exitCode] |
    if length == 1 and (.[0] | type == "number") then .[0] | tostring else "null" end' <<<"$task_json" 2>/dev/null) || exit_code=null
  [[ $exit_code =~ ^(null|-?[0-9]{1,3})$ ]] || exit_code=null
  stop_code=$(jq -r '.tasks[0].stopCode // "" | tostring' <<<"$task_json" 2>/dev/null | tr -cd 'A-Za-z0-9_-' | cut -c1-64) || stop_code=""
  stopped_reason=$(jq -r '.tasks[0].stoppedReason // "" | tostring' <<<"$task_json" 2>/dev/null | tr -d '\000-\037\177' | cut -c1-256) || stopped_reason=""
  step "loader-stopped task=$task_id exit_code=$exit_code stop_code=${stop_code:-none}"

  # The single LOAD-RESULT line; log delivery can lag the task stop by a few seconds.
  lines_json=""
  for ((attempt = 1; attempt <= 6; attempt++)); do
    if events=$(sc_try sc_aws_read logs filter-log-events --log-group-name "$log_group" --log-stream-names "$log_stream" \
      --filter-pattern '"LOAD-RESULT"' --max-items 50 --output json); then
      if lines_json=$(jq -c '[.events[]?.message | select(type == "string") | rtrimstr("\n") | select(startswith("LOAD-RESULT "))]' <<<"$events" 2>/dev/null); then
        logs_read=1
        result_lines=$(jq -r 'length' <<<"$lines_json")
        ((result_lines == 0)) || break
      fi
    fi
    lines_json=""
    sleep 10
  done
  if ((logs_read == 0)); then
    failure_reason=load-result-unreadable
  elif ((result_lines == 0)); then
    failure_reason=load-result-missing
  elif ((result_lines > 1)); then
    failure_reason=load-result-duplicated
  elif ! load_result=$(jq -ec '.[0] | ltrimstr("LOAD-RESULT ") | fromjson | select(type == "object")' <<<"$lines_json" 2>/dev/null); then
    load_result=null failure_reason=load-result-malformed
  fi
  if [[ -z $failure_reason ]]; then
    outcome=$(jq -r --arg n "$nonce" --arg g "$graph_run" --arg e "$entity_run" --arg rev "$revision" --arg steps "$load_steps" '
      if .schemaVersion == 1 and .nonce == $n and .graphRunId == $g and .entityRunId == $e and .codeRevision == $rev and
        .steps == ($steps | split(",")) and (.status == "succeeded" or .status == "failed") then .status else "inconsistent" end' \
      <<<"$load_result" 2>/dev/null) || outcome=inconsistent
    case $outcome:$exit_code in
      succeeded:0) ;;
      failed:1) failure_reason=load-failed ;;
      *) failure_reason=load-result-inconsistent ;;
    esac
  fi

  # Independent read-only verification of a reported success.
  verify_graph() { # prints verified, absent, mismatch or unreadable
    local manifest load_id key item stored
    jq -e '.graph.neptuneStatus == "LOAD_COMPLETED"' <<<"$load_result" >/dev/null 2>&1 || { printf 'mismatch\n'; return 0; }
    manifest=$(jq -er '.graph.manifestKey | select(type == "string" and test("^graph/v1/[A-Za-z0-9:._/-]{1,400}[.]json$"))' <<<"$load_result" 2>/dev/null) ||
      { printf 'mismatch\n'; return 0; }
    load_id=$(jq -er '.graph.loadId | select(type == "string" and test("^[A-Za-z0-9-]{1,100}$"))' <<<"$load_result" 2>/dev/null) ||
      { printf 'mismatch\n'; return 0; }
    key=$(jq -cn --arg pk "neptune-load-v1/$neptune_target" --arg sk "$manifest#complete" '{pk: {S: $pk}, sk: {S: $sk}}')
    item=$(sc_try sc_aws_read dynamodb get-item --table-name "$registry_table" --key "$key" --consistent-read --output json) ||
      { printf 'unreadable\n'; return 0; }
    if ! jq -e '.Item' <<<"$item" >/dev/null 2>&1; then
      printf 'absent\n'
      return 0
    fi
    stored=$(jq -r '.Item.payload.S // "" | (fromjson? // {}) | .loadId // "" | tostring' <<<"$item" 2>/dev/null) || stored=""
    if [[ $stored == "$load_id" ]]; then printf 'verified\n'; else printf 'mismatch\n'; fi
  }
  verify_vectors() { # prints verified, not-applicable, empty, mismatch or unreadable
    local expected index listing
    jq -e '.vectors.vectorsFailed == 0' <<<"$load_result" >/dev/null 2>&1 || { printf 'mismatch\n'; return 0; }
    expected=$(jq -er '.vectors | ((.vectorsWritten // 0) + (.vectorsSkipped // 0)) | select(type == "number") | floor | tostring' <<<"$load_result" 2>/dev/null) ||
      { printf 'mismatch\n'; return 0; }
    ((expected > 0)) || { printf 'not-applicable\n'; return 0; }
    for index in $indexes; do
      listing=$(sc_try sc_aws_read s3vectors list-vectors --vector-bucket-name "$vector_bucket" --index-name "$index" --max-items 1 --output json) ||
        { printf 'unreadable\n'; return 0; }
      if jq -e '(.vectors // []) | length >= 1' <<<"$listing" >/dev/null 2>&1; then
        printf 'verified\n'
        return 0
      fi
    done
    printf 'empty\n'
  }
  if [[ -z $failure_reason ]]; then
    graph_check=not-selected vectors_check=not-selected
    [[ $load_steps != *graph* ]] || graph_check=$(verify_graph) || graph_check=unreadable
    [[ $load_steps != *vectors* ]] || vectors_check=$(verify_vectors) || vectors_check=unreadable
    verification=$(jq -cn --arg x "$exit_code" --arg g "$graph_check" --arg v "$vectors_check" \
      '{taskExitCode: ($x | tonumber), graphCompletionRecord: $g, vectorIndexSample: $v}')
    case "$graph_check $vectors_check" in
      *unreadable*) failure_reason=verification-unreadable ;;
      *mismatch* | *absent* | *empty*) failure_reason=verification-failed ;;
    esac
    step "loader-verification graph=$graph_check vectors=$vectors_check"
  fi
  if [[ -n $failure_reason ]]; then
    load_record failed
    fail "$EX_FAILED" load "the snapshot load did not succeed (reason $failure_reason); see the record and $log_group/$log_stream"
  fi
  load_record succeeded
  done_ok "env=$SC_ENV stage=load nonce=$nonce task=$task_id"
  exit 0
fi

if [[ $SC_ENV == local ]]; then
  sc_forbid approved-run max-run-cost-usd
  sc_prepare_env
  need sbt jq shasum git timeout
  revision=$(sc_revision_or_dirty)
  if sc_has sample-set; then
    # A versioned set supplies all five inputs, so the per-file options would be ambiguous.
    for flag in dblp $enrichment_flags; do
      if sc_has "$flag"; then
        refuse "$EX_USAGE" sample-set-conflict "--sample-set replaces --dblp and the enrichment file options; give one or the other"
      fi
    done
    load_sample_set
    dblp_arg=$(jq -er '.[] | select(.name == "dblp") | .path' <<<"$set_inputs")
    dblp="$SC_ROOT/$dblp_arg"
    bytes=$(jq -er '.[] | select(.name == "dblp") | .bytes' <<<"$set_inputs")
    input_args=$(jq -er '[.[] | "--" + .name + " " + .path] | join(" ")' <<<"$set_inputs")
    inputs_json=$set_inputs
  fi
  [[ -n $sample_set ]] || dblp=$(sc_abs "$(sc_opt dblp "$SC_ROOT/datasets/samples/dblp/dblp-sample.xml")")
  [[ -f $dblp && ! -L $dblp ]] || refuse "$EX_USAGE" dblp-missing "the DBLP input must be a regular file"
  [[ -n $sample_set ]] || bytes=$(wc -c <"$dblp" | tr -d ' ')
  ((bytes > 0 && bytes <= max_input_bytes)) || refuse "$EX_PRECONDITION" input-bound "the bounded corpus must be 1-$max_input_bytes bytes"
  # Optional enrichment inputs, each with the same regular-file, 1 byte to 10 MB and path-character
  # checks as the DBLP input, so a local run can use the same five inputs as a course run.
  if [[ -z $sample_set ]]; then
    dblp_arg=${dblp#"$SC_ROOT"/}
    input_args="--dblp $dblp_arg"
    inputs_json=$(jq -cn --arg p "$dblp_arg" --arg s "$(sha256 "$dblp")" --arg b "$bytes" '[{name: "dblp", path: $p, sha256: $s, bytes: ($b | tonumber)}]')
  fi
  for flag in $enrichment_flags; do
    sc_has "$flag" || continue
    file=$(sc_abs "$(sc_opt "$flag")") || refuse "$EX_USAGE" input-missing "--$flag must name an existing regular file"
    [[ -f $file && ! -L $file ]] || refuse "$EX_USAGE" input-missing "--$flag must name an existing regular file"
    file_bytes=$(wc -c <"$file" | tr -d ' ')
    ((file_bytes > 0 && file_bytes <= max_input_bytes)) || refuse "$EX_PRECONDITION" input-bound "--$flag must be 1-$max_input_bytes bytes"
    file_arg=${file#"$SC_ROOT"/}
    [[ $file_arg =~ ^[A-Za-z0-9._/-]+$ ]] || refuse "$EX_USAGE" path-characters "--$flag may contain only [A-Za-z0-9._/-] (no whitespace)"
    input_args="$input_args --$flag $file_arg"
    inputs_json=$(jq -c --arg n "$flag" --arg p "$file_arg" --arg s "$(sha256 "$file")" --arg b "$file_bytes" \
      '. + [{name: $n, path: $p, sha256: $s, bytes: ($b | tonumber)}]' <<<"$inputs_json")
  done
  sc_java17
  out=$(sc_opt out)
  [[ $out == /* && $out != *..* ]] || refuse "$EX_USAGE" out-path "--out must be an absolute path without '..'"
  [[ ! -e $out && ! -L $out ]] || refuse "$EX_USAGE" out-exists "--out must be a new directory"
  out_parent=$(cd -- "$(dirname -- "$out")" && pwd -P) || refuse "$EX_USAGE" out-parent "the parent of --out must exist"
  out="$out_parent/${out##*/}"
  sc_outside_repo "$out" || refuse "$EX_USAGE" inside-repository "pipeline outputs stay outside the repository"
  mkdir -- "$out"
  # sbt splits runMain arguments on whitespace; the in-repository sample is passed relative to the
  # repository (sbt's working directory), and other paths must not contain whitespace.
  [[ $dblp_arg =~ ^[A-Za-z0-9._/-]+$ && $out =~ ^/[A-Za-z0-9._/-]+$ ]] ||
    refuse "$EX_USAGE" path-characters "--dblp and --out paths may contain only [A-Za-z0-9._/-] (no whitespace)"
  windows=$(sc_opt windows "")
  [[ -z $windows || $windows =~ ^[0-9]{4}-[0-9]{4}$ ]] || refuse "$EX_USAGE" windows "--windows must be YYYY-YYYY"
  # DBLP-only runs keep their existing snapshot label; enriched runs name every input's checksum.
  snapshot="local-bounded-$(sha256 "$dblp" | cut -c1-16)"
  if [[ $(jq -r 'length' <<<"$inputs_json") != 1 ]]; then
    snapshot="local-bounded-$(jq -r '.[] | .name + " " + .sha256' <<<"$inputs_json" | shasum -a 256 | cut -c1-16)"
  fi
  export SCHOLARCHAIN_PIPELINE__MAX_INPUT_RECORDS=$max_input_records
  # run_sbt LOG COMMAND [SBT_LAUNCHER_OPTION...]: the extra launcher options apply to that one sbt
  # JVM only.
  run_sbt() {
    local log=$1 cmd=$2
    shift 2
    (cd -- "$SC_ROOT" && sc_bounded 2400 sbt "$@" -batch -no-colors "$cmd") | tee "$SC_TMP/$log.log"
  }
  run_id() { sed -nE 's/^.*run run:(v1):([a-f0-9]{64}) complete;.*$/\1-\2/p' | tail -n 1; }

  step "hadoop-bounded snapshot=$snapshot"
  run_sbt hadoop "hadoop/Test/runMain io.scholarchain.hadoop.PipelineTool $input_args --snapshot $snapshot --nonce $nonce --created-at $created_at --output-root $out/hadoop --reducers 2 --max-record-bytes 262144"
  hadoop_run=$(run_id <"$SC_TMP/hadoop.log")
  [[ $hadoop_run =~ ^v1-[a-f0-9]{64}$ ]] || fail "$EX_FAILED" hadoop-run "the Hadoop stage did not report a run ID"
  # ER runs inside the sbt JVM (runMain is not forked), so that JVM gets the bounded ER heap of the
  # EMR step (infra/terraform/emr-pipeline.sh, -Xmx6g). On enriched-2026-11-29 the default sbt heap
  # and standalone 3g and 4g heaps ran out of memory.
  step "entity-resolution-bounded heap=6g"
  run_sbt entity "entityResolution/runMain io.scholarchain.er.Main --input-root $out/hadoop --input-run $hadoop_run --output-root $out/entity --nonce $nonce --created-at $created_at" -J-Xmx6g
  entity_run=$(run_id <"$SC_TMP/entity.log")
  [[ $entity_run =~ ^v1-[a-f0-9]{64}$ ]] || fail "$EX_FAILED" entity-run "the entity-resolution stage did not report a run ID"
  step "spark-local"
  spark_args="--master local[2] --partitions 4 --hadoop-root $out/hadoop --hadoop-run $hadoop_run --er-root $out/entity --er-run $entity_run --out $out/graph --nonce $nonce --created-at $created_at --code-version $revision"
  [[ -z $windows ]] || spark_args="$spark_args --windows $windows"
  run_sbt spark "sparkAnalytics/Test/runMain io.scholarchain.spark.Main $spark_args"
  spark_run=$(sed -nE 's/^.*"runId"[[:space:]]*:[[:space:]]*"run:(v1):([a-f0-9]{64})".*$/\1-\2/p' "$SC_TMP/spark.log" | tail -n 1)
  [[ $spark_run =~ ^v1-[a-f0-9]{64}$ ]] || fail "$EX_FAILED" spark-run "the Spark stage did not report a run ID"
  body=$(jq -cn --arg dblp "${dblp#"$SC_ROOT"/}" --arg dsha "$(sha256 "$dblp")" --arg bytes "$bytes" --arg snap "$snapshot" --argjson inputs "$inputs_json" \
    --arg h "$hadoop_run" --arg e "$entity_run" --arg s "$spark_run" --arg out "$out" --arg w "$windows" --arg set "$sample_set" '
    {dataset: {path: $dblp, sha256: $dsha, bytes: ($bytes | tonumber), snapshot: $snap,
               sampleSet: (if $set == "" then null else $set end), inputs: $inputs},
     runIds: {hadoop: $h, entityResolution: $e, spark: $s},
     configuration: {reducers: 2, maxRecordBytes: 262144, maxInputRecords: 10000, sparkMaster: "local[2]", partitions: 4, windows: $w},
     outputs: {hadoop: ($out + "/hadoop"), entityResolution: ($out + "/entity"), graph: ($out + "/graph")}}')
else
  sc_forbid out dblp windows crossref openalex-works openalex-authors orcid-ids
  sc_has approved-run || refuse "$EX_APPROVAL" run-not-approved "--approved-run is required for a course pipeline execution"
  # The set is required, so every course run's staged inputs, record and snapshot label name a
  # versioned, checksummed set. Local set checks come first: refused before any AWS call.
  sc_has sample-set || refuse "$EX_USAGE" sample-set-required "--sample-set is required for a course pipeline run (it ties the staged inputs and the snapshot label to a versioned set)"
  load_sample_set
  sc_prepare_env
  need terraform jq aws git shasum timeout base64 od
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
  # Every input (DBLP and the four enrichment inputs) must be staged and 1 byte to 10 MB; the EMR
  # step repeats the same check (infra/terraform/emr-pipeline.sh) before any job starts.
  # Each staged object must also be the set's file: the same size and a full-object SHA-256
  # checksum (HeadObject --checksum-mode ENABLED) equal to the set file's sha256. A staged object
  # without that checksum cannot be tied to the set and is refused.
  inputs_json='[]'
  for flag in dblp $enrichment_flags; do
    key=$(course_key "$flag")
    head=$(sc_aws_read s3api head-object --bucket "$bucket" --key "$key" --checksum-mode ENABLED --output json) ||
      refuse "$EX_PRECONDITION" input-missing "the bounded input $key is not staged"
    bytes=$(jq -er '.ContentLength | select(type == "number")' <<<"$head") ||
      refuse "$EX_PRECONDITION" input-bound "the bounded input $key reports no size"
    ((bytes > 0 && bytes <= max_input_bytes)) || refuse "$EX_PRECONDITION" input-bound "the bounded input $key must be 1-$max_input_bytes bytes"
    inputs_json=$(jq -c --argjson h "$head" --arg n "$flag" --arg u "s3://$bucket/$key" \
      '. + [{name: $n, uri: $u, bytes: $h.ContentLength, etag: $h.ETag, versionId: ($h.VersionId // null)}]' <<<"$inputs_json")
    set_entry=$(jq -ec --arg n "$flag" '.[] | select(.name == $n)' <<<"$set_inputs")
    set_path=$(jq -er '.path' <<<"$set_entry")
    set_bytes=$(jq -er '.bytes' <<<"$set_entry")
    ((bytes == set_bytes)) ||
      refuse "$EX_PRECONDITION" staged-input-mismatch "the staged $key is not $set_path (size differs)"
    staged=$(jq -r '.ChecksumSHA256 // "" | tostring' <<<"$head")
    staged_type=$(jq -r '.ChecksumType // "FULL_OBJECT" | tostring' <<<"$head")
    [[ $staged =~ ^[A-Za-z0-9+/]{43}=$ && $staged_type == FULL_OBJECT ]] ||
      refuse "$EX_PRECONDITION" staged-input-unverifiable "the staged $key has no full-object SHA-256 checksum; stage $set_path with aws s3 cp --checksum-algorithm SHA256"
    staged_hex=$(printf '%s' "$staged" | base64 --decode | od -An -v -tx1 | tr -d ' \n')
    [[ $staged_hex == "$(jq -er '.sha256' <<<"$set_entry")" ]] ||
      refuse "$EX_PRECONDITION" staged-input-mismatch "the staged $key is not $set_path (sha256 differs)"
    inputs_json=$(jq -c --arg s "$staged_hex" --arg p "$set_path" '.[-1] += {sha256: $s, setPath: $p}' <<<"$inputs_json")
    [[ $flag != dblp ]] || input=$head
  done
  # The snapshot label the EMR step derives from the same staged checksums (emr-pipeline.sh):
  # sha256 over "<flag> <sha256>" lines in flag order, the same derivation as the local label.
  snapshot="course-bounded-$(jq -r '.[] | .name + " " + .sha256' <<<"$inputs_json" | shasum -a 256 | cut -c1-16)"
  [[ $snapshot =~ ^course-bounded-[a-f0-9]{16}$ ]] || fail "$EX_FAILED" snapshot "the course snapshot label could not be derived"
  step "staged-inputs-match sample-set=$sample_set inputs=$(jq -r 'length' <<<"$inputs_json") snapshot=$snapshot"
  if ((resume == 1)); then
    # Read-only resume preflight (the ER run lives on EFS and is validated by the EMR step).
    [[ $snapshot == "$r_snap" ]] || refuse "$EX_PRECONDITION" resume-snapshot-mismatch "the staged inputs derive $snapshot, not $r_snap"
    r_prefix="curated/phase12/$r_up/hadoop/manifests/run-manifests/"
    r_list=$(sc_aws_read s3api list-objects-v2 --bucket "$bucket" --prefix "$r_prefix" --max-items 1000 --output json) ||
      refuse "$EX_PRECONDITION" resume-hadoop-unreadable "the upstream Hadoop run manifests could not be listed"
    r_keys=$(jq -r '.Contents[]?.Key' <<<"$r_list") || refuse "$EX_PRECONDITION" resume-hadoop-unreadable "the upstream listing is not JSON"
    grep -qE "/run=$r_hadoop/" <<<"$r_keys" ||
      refuse "$EX_PRECONDITION" resume-hadoop-run-mismatch "curated/phase12/$r_up/hadoop/ holds no run $r_hadoop"
    grep -qE "/run=$r_hadoop/_SUCCESS\$" <<<"$r_keys" ||
      refuse "$EX_PRECONDITION" resume-hadoop-marker-missing "the upstream Hadoop run $r_hadoop has no run-level _SUCCESS (incomplete)"
    [[ $(grep -cE "/run=v1-[a-f0-9]{64}/_SUCCESS\$" <<<"$r_keys" || true) == 1 ]] ||
      refuse "$EX_PRECONDITION" resume-hadoop-run-mismatch "curated/phase12/$r_up/hadoop/ holds more than one completed run"
    r_key=$(grep -E "^${r_prefix}v[0-9]+/run=$r_hadoop/manifest\\.json\$" <<<"$r_keys" || true)
    [[ -n $r_key && $(wc -l <<<"$r_key" | tr -d ' ') == 1 ]] ||
      refuse "$EX_PRECONDITION" resume-hadoop-manifest-missing "no manifest.json for $r_hadoop under $r_prefix"
    sc_aws_read s3api get-object --bucket "$bucket" --key "$r_key" "$SC_TMP/resume-hadoop-manifest.json" >/dev/null ||
      refuse "$EX_PRECONDITION" resume-hadoop-unreadable "the upstream Hadoop manifest could not be read"
    [[ $(shasum -a 256 "$SC_TMP/resume-hadoop-manifest.json" | cut -c1-64) == "$r_sha" ]] ||
      refuse "$EX_PRECONDITION" resume-hadoop-manifest-sha256-mismatch "the upstream Hadoop manifest sha256 is not $r_sha"
    jq -e --arg r "run:v1:${r_hadoop#v1-}" --arg s "$r_snap" --arg u "$r_up" \
      '.runId == $r and .nonce == $u and ([.inputs[].snapshot] | unique) == [$s]' "$SC_TMP/resume-hadoop-manifest.json" >/dev/null ||
      refuse "$EX_PRECONDITION" resume-hadoop-run-mismatch "the upstream Hadoop manifest does not name $r_hadoop, nonce $r_up and snapshot $r_snap"
    step "resume-preflight hadoop=$r_hadoop er=$r_er snapshot=$r_snap upstream=$r_up (Spark only)"
  fi
  sc_spend_gate "$(sc_opt max-run-cost-usd)"
  payload=$(jq -cn --arg nonce "$nonce" --arg date "$created_at" --argjson r "$resume_json" \
    '{nonce: $nonce, createdAt: $date} + (if $r == null then {} else {resume: $r} end)')
  # The execution name is the nonce, so a retried start cannot create a second execution.
  # From here on an execution may exist and be billed, so every exit path writes a record.
  attempt_body() { # $1 execution ARN or "", $2 last observed state
    jq -cn --arg x "$1" --arg s "$2" --arg c "$cluster" --arg m "$machine" --argjson input "$input" --argjson inputs "$inputs_json" --arg set "$sample_set" --arg snap "$snapshot" --argjson resume "$resume_json" \
      '{execution: (if $x == "" then null else $x end), lastState: $s, emrCluster: $c, stateMachine: $m, resume: $resume,
        dataset: {bytes: $input.ContentLength, etag: $input.ETag, versionId: ($input.VersionId // null), snapshot: $snap,
                  sampleSet: (if $set == "" then null else $set end), inputs: $inputs}}'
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
  # run_of PREFIX prints exactly one of: the single published run ID under PREFIX; "" when the
  # listing was read and holds no single manifest (absent); or "unreadable" when the listing
  # itself failed (AWS error, throttling, timeout) or was not valid JSON (unknown, never absent).
  # It never ends the script: every command that can fail runs guarded (`|| exit` inside each
  # substitution, `if`/`||` outside), so neither set -e nor the ERR trap fires here and a billed,
  # successful execution always reaches a record below. The listing's own stderr goes through a
  # scratch file; on failure its FAILED lines (for example sc_bounded's reason=timeout) are
  # downgraded to WARN, so the script's last FAILED line is the authoritative reason=run-manifests.
  run_of() {
    local listing run errs
    errs=$(mktemp "$SC_TMP/listing.XXXXXXXX" || exit "$?") || errs=/dev/null
    if listing=$(sc_aws_read s3api list-objects-v2 --bucket "$bucket" --prefix "$1" --max-items 1000 --output json 2>>"$errs" || exit "$?"); then
      cat -- "$errs" >&2 || true
      if run=$(jq -r '[.Contents[]?.Key | capture("/run-manifests/.*/run=(?<r>v1-[0-9a-f]{64})/_SUCCESS$") | .r] | unique | if length == 1 then .[0] else "" end' \
        <<<"$listing" 2>/dev/null || exit "$?"); then
        printf '%s\n' "$run"
      else
        step "run-manifest-listing-unreadable prefix=$1" >&2 # stdout is the captured result
        printf 'unreadable\n'
      fi
    else
      sed 's/^FAILED /WARN /' "$errs" >&2 || true
      step "run-manifest-listing-failed prefix=$1" >&2
      printf 'unreadable\n'
    fi
    return 0
  }
  run_ids() { # run IDs found so far, null when empty
    jq -cn --arg h "$hadoop_run" --arg e "$entity_run" --arg s "$spark_run" \
      'def opt: if . == "" then null else . end; {hadoop: ($h | opt), entityResolution: ($e | opt), spark: ($s | opt)}'
  }
  entity_run=$(run_of "graph/phase12/$nonce/entity/") || entity_run=unreadable
  spark_run=$(run_of "graph/phase12/$nonce/graph/") || spark_run=unreadable
  # Resume reads the upstream Hadoop run; it publishes no Hadoop output of its own.
  hadoop_nonce=$nonce
  ((resume == 0)) || hadoop_nonce=$r_up
  hadoop_run=$(run_of "curated/phase12/$hadoop_nonce/hadoop/") || hadoop_run=unreadable
  # Any unreadable listing (Hadoop included) means the run IDs are unknown, not absent.
  unreadable_listings=""
  [[ $entity_run != unreadable ]] || unreadable_listings="$unreadable_listings entityResolution"
  [[ $spark_run != unreadable ]] || unreadable_listings="$unreadable_listings spark"
  [[ $hadoop_run != unreadable ]] || unreadable_listings="$unreadable_listings hadoop"
  [[ $hadoop_run =~ ^v1-[a-f0-9]{64}$ ]] || hadoop_run=""
  [[ $entity_run =~ ^v1-[a-f0-9]{64}$ ]] || entity_run=""
  [[ $spark_run =~ ^v1-[a-f0-9]{64}$ ]] || spark_run=""
  # Resume: the published runs must be exactly the upstream runs that were validated.
  if ((resume == 1)) && [[ -z $unreadable_listings && ($hadoop_run != "$r_hadoop" || $entity_run != "$r_er") ]]; then
    write_pipeline_record "$(jq -cn --argjson a "$(attempt_body "$execution" SUCCEEDED)" --argjson r "$(run_ids)" '$a + {runIds: $r}')" manifests-missing
    fail "$EX_FAILED" resume-lineage "the published Hadoop or ER run differs from the resumed upstream runs; execution $execution SUCCEEDED and is recorded"
  fi
  if [[ -n $unreadable_listings || -z $entity_run || -z $spark_run ]]; then
    write_pipeline_record "$(jq -cn --argjson a "$(attempt_body "$execution" SUCCEEDED)" --argjson r "$(run_ids)" --arg u "$unreadable_listings" \
      '$a + {runIds: $r, unreadableListings: ($u | split(" ") | map(select(. != "")))}')" manifests-missing
    fail "$EX_FAILED" run-manifests "the published run manifests were not found or could not be listed (unreadable:${unreadable_listings:- none}); execution $execution SUCCEEDED and is recorded"
  fi
  body=$(jq -cn --argjson input "$input" --argjson inputs "$inputs_json" --arg b "$bucket" --arg n "$nonce" --arg h "$hadoop_run" --arg e "$entity_run" \
    --arg s "$spark_run" --arg x "$execution" --arg c "$cluster" --arg set "$sample_set" --arg snap "$snapshot" \
    --argjson resume "$resume_json" --arg hn "$hadoop_nonce" '
    {dataset: {uri: ("s3://" + $b + "/raw/bounded/dblp.xml"), bytes: $input.ContentLength, etag: $input.ETag,
               versionId: ($input.VersionId // null), snapshot: $snap,
               sampleSet: (if $set == "" then null else $set end), inputs: $inputs},
     runIds: {hadoop: (if $h == "" then null else $h end), entityResolution: $e, spark: $s},
     execution: $x, emrCluster: $c, resume: $resume,
     configuration: {mode: (if $resume == null then "full" else "spark-resume" end), reducers: 2, maxRecordBytes: 262144, maxInputRecords: 10000, stepTimeout: "70m", stateMachineTimeoutSeconds: 4800},
     outputs: {hadoop: ("s3://" + $b + "/curated/phase12/" + $hn + "/hadoop/"),
               entityResolution: ("s3://" + $b + "/graph/phase12/" + $n + "/entity/"),
               graph: ("s3://" + $b + "/graph/phase12/" + $n + "/graph/")}}')
fi

write_pipeline_record "$body" succeeded
done_ok "env=$SC_ENV nonce=$nonce"
