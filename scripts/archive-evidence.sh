#!/usr/bin/env bash
# Gathers release evidence into a new, versioned directory under reports/releases/<env>/:
# test reports, the package manifest and artifact checksums, the reviewed plan checksum and
# sanitized summary, an index of deployment records (image digests, revisions, smoke results,
# pipeline run manifests), an index of frozen experiment runs, optional CloudWatch metric
# exports (course), and release metadata. Every file is new (created with '>' under set -C);
# nothing existing is modified, and the directory gets a SHA256SUMS listing last.
#
# Read-only towards AWS (CloudWatch GetMetricData only, and only with --cloudwatch-hours).
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/archive-evidence.sh --env local|course [--plan-summary FILE --plan-sha256 HEX]
                                   [--cloudwatch-hours N]

  --plan-summary      <plan>.summary.json written by scripts/plan.sh (outside the repository)
  --plan-sha256       the independently recorded SHA-256 of that saved plan
  --cloudwatch-hours  course only: export 5-minute API Gateway and ECS metrics for the last N
                      hours (1-72); GetMetricData is billed per metric requested (cents)

Environment (names only): course needs AWS_PROFILE or other short-lived course credentials
when --cloudwatch-hours is used.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "local course" "plan-summary plan-sha256 cloudwatch-hours" "" "$@"
[[ $SC_ENV == course ]] || sc_forbid cloudwatch-hours
plan_summary=""
plan_sha=""
if sc_has plan-summary || sc_has plan-sha256; then
  plan_summary=$(sc_opt plan-summary)
  plan_sha=$(sc_opt plan-sha256)
  [[ $plan_sha =~ ^[a-f0-9]{64}$ ]] || refuse "$EX_APPROVAL" approval-malformed "--plan-sha256 must be 64 hex"
  [[ -f $plan_summary && ! -L $plan_summary ]] || refuse "$EX_USAGE" summary-missing "plan summary not found"
  jq -e --arg s "$plan_sha" '.planSha256 == $s and .environment == "course"' "$plan_summary" >/dev/null ||
    refuse "$EX_APPROVAL" summary-mismatch "the plan summary is not for the approved course plan checksum"
fi
sc_prepare_env
need jq shasum git timeout od
sc_tmpdir

revision=$(sc_revision_or_dirty)
archive="$SC_ROOT/reports/releases/$SC_ENV/$(sc_stamp)-${revision:0:12}-$(sc_nonce)"
sc_check_record_root "$SC_ROOT/reports/releases"
[[ ! -e $archive ]] || fail "$EX_FAILED" archive-exists "archive directory already exists"
mkdir -p -- "$archive"
step "archive dir=${archive#"$SC_ROOT"/}"

# Test reports (JUnit XML written by sbt test into each project's target/test-reports).
count=0
while IFS= read -r src; do
  rel=${src#"$SC_ROOT"/}
  name=$(printf '%s' "$rel" | tr '/' '_')
  mkdir -p -- "$archive/test-reports"
  cat -- "$src" >"$archive/test-reports/$name"
  count=$((count + 1))
done < <(find "$SC_ROOT/modules" "$SC_ROOT/tests" "$SC_ROOT/target" -path '*/target/test-reports/*.xml' -type f 2>/dev/null | LC_ALL=C sort)
step "test-reports files=$count"
[[ ! -f $SC_ROOT/.claude/.last-test-run ]] || cat -- "$SC_ROOT/.claude/.last-test-run" >"$archive/test-marker.txt"

# Packaging evidence from scripts/package.sh (target/ only; absent until packaged).
for src in "$SC_ROOT/target/package-manifest.json" "$SC_ROOT/target/package-manifest.sha256"; do
  if [[ -f $src && ! -L $src ]]; then
    cat -- "$src" >"$archive/${src##*/}"
    step "package-evidence file=${src##*/}"
  fi
done

# Plan checksum and sanitized summary (no plan body, no state).
if [[ -n $plan_sha ]]; then
  jq -S . "$plan_summary" >"$archive/plan-summary.json"
  printf '%s\n' "$plan_sha" >"$archive/plan.sha256"
  step "plan-evidence sha256=$plan_sha"
fi

# Indexes of existing create-only records and frozen experiment runs (referenced, not copied).
find "$SC_ROOT/reports/deployments/$SC_ENV" -maxdepth 1 -type f -name '*.json' 2>/dev/null | LC_ALL=C sort |
  while IFS= read -r f; do
    jq -c --arg p "${f#"$SC_ROOT"/}" --arg s "$(sha256 "$f")" \
      '{path: $p, sha256: $s, kind: (.kind // null), revision: (.revision // .sourceRevision // .codeVersion // null),
        digests: (.digests // null), runIds: (.runIds // null), result: (.result // null)}' "$f"
  done | jq -s . >"$archive/deployment-records.json"
find "$SC_ROOT/experiments/results" -mindepth 3 -maxdepth 3 -type f -name run-record.json 2>/dev/null | LC_ALL=C sort |
  while IFS= read -r f; do
    jq -c --arg p "${f#"$SC_ROOT"/}" --arg s "$(sha256 "$f")" \
      '{path: $p, sha256: $s, experimentId, runId, environment, commitSha, outcome, metricLocations}' "$f"
  done | jq -s . >"$archive/experiment-runs.json"
step "indexes deployments=$(jq length "$archive/deployment-records.json") experiments=$(jq length "$archive/experiment-runs.json")"

# CloudWatch exports (course, opt-in).
if sc_has cloudwatch-hours; then
  hours=$(sc_opt cloudwatch-hours)
  [[ $hours =~ ^[0-9]{1,2}$ ]] && ((hours >= 1 && hours <= 72)) || refuse "$EX_USAGE" cloudwatch-hours "--cloudwatch-hours must be 1-72"
  need terraform aws
  match_account
  cluster=$(tf_output ecs_cluster | jq -er '.')
  jq -n --arg c "$cluster" '[
      ({id: "api_count", ns: "AWS/ApiGateway", m: "Count", s: "Sum", d: [{Name: "ApiName", Value: "scholarchain-course"}]}),
      ({id: "api_4xx", ns: "AWS/ApiGateway", m: "4XXError", s: "Sum", d: [{Name: "ApiName", Value: "scholarchain-course"}]}),
      ({id: "api_5xx", ns: "AWS/ApiGateway", m: "5XXError", s: "Sum", d: [{Name: "ApiName", Value: "scholarchain-course"}]}),
      ({id: "api_latency", ns: "AWS/ApiGateway", m: "Latency", s: "p90", d: [{Name: "ApiName", Value: "scholarchain-course"}]}),
      (["query", "jobs", "read"][] as $r |
        ({id: ("cpu_" + $r), ns: "AWS/ECS", m: "CPUUtilization", s: "Average", d: [{Name: "ClusterName", Value: $c}, {Name: "ServiceName", Value: $r}]}),
        ({id: ("mem_" + $r), ns: "AWS/ECS", m: "MemoryUtilization", s: "Average", d: [{Name: "ClusterName", Value: $c}, {Name: "ServiceName", Value: $r}]}))
    ] | map({Id: .id, MetricStat: {Metric: {Namespace: .ns, MetricName: .m, Dimensions: .d}, Period: 300, Stat: .s}, ReturnData: true})' \
    >"$SC_TMP/queries.json"
  end_time=$(sc_utc)
  start_time=$(date -u -v-"${hours}"H +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d "-$hours hours" +%Y-%m-%dT%H:%M:%SZ)
  sc_aws_read cloudwatch get-metric-data --metric-data-queries "file://$SC_TMP/queries.json" \
    --start-time "$start_time" --end-time "$end_time" --output json >"$SC_TMP/metrics.json"
  jq -S --arg s "$start_time" --arg e "$end_time" '{startTime: $s, endTime: $e, periodSeconds: 300, results: .MetricDataResults}' \
    "$SC_TMP/metrics.json" >"$archive/cloudwatch-metrics.json"
  step "cloudwatch-export hours=$hours"
fi

# Release metadata, then the checksum listing over everything in the archive.
jq -n --arg env "$SC_ENV" --arg rev "$revision" --arg at "$(sc_utc)" \
  --arg describe "$(sc_git describe --always --dirty=-dirty 2>/dev/null || printf unknown)" \
  --arg tf "$(terraform version -json 2>/dev/null | jq -r '.terraform_version // empty' || true)" \
  --arg java "$(java -version 2>&1 | head -n 1 || true)" \
  --arg docker "$(docker version --format '{{.Server.Version}}' 2>/dev/null || true)" \
  '{schemaVersion: 1, kind: "release-evidence", environment: $env, sourceRevision: $rev, describe: $describe,
    archivedAt: $at, tools: {terraform: $tf, java: $java, docker: $docker}}' >"$archive/release.json"
(cd -- "$archive" && find . -type f ! -name SHA256SUMS -print | LC_ALL=C sort | while IFS= read -r f; do shasum -a 256 -- "$f"; done) >"$SC_TMP/sums"
cat -- "$SC_TMP/sums" >"$archive/SHA256SUMS"
step "archive-sealed sha256sums=$(sha256 "$archive/SHA256SUMS")"
done_ok "dir=${archive#"$SC_ROOT"/}"
