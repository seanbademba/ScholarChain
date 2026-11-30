#!/usr/bin/env bash
# Derive benchmark collaboration-questions-v1 from one local Spark graph run.
#
# Purpose: build a versioned set of benchmark questions with expected graph facts. Every
# expected fact is computed by deterministic selection rules (below) from the Spark outputs of
# one run. The facts are labelled "derived-from-graph-run". They are NOT human labels, and they
# check the answer against the graph, not against the world.
#
# Usage: derive-collaboration-questions.sh GRAPH_ROOT RUN_ID OUT_JSONL OUT_PROVENANCE_JSON
#   GRAPH_ROOT  directory holding curated/ and manifests/ of the Spark run
#   RUN_ID      run id without the "run:" prefix, e.g. v1-b76c...
# Read-only on GRAPH_ROOT. Creates the two outputs with noclobber (refuses existing files).
# Needs bash, jq 1.6+, shasum, find, sort.
#
# Selection rules (all lists sorted by id before picking; "spread k" picks indexes
# floor(i*(n-1)/(k-1)) for i = 0..k-1, so the picks cover the sorted range):
#   only researchers whose display name is unique among researcher nodes are question subjects;
#   coauthor-lookup: distinctCoauthorCount 3..5, publicationCount >= 2, spread 4;
#   coauthor-count: distinctCoauthorCount 8..40, spread 4;
#   shortest-path: the materialized graph-paths records, spread 3;
#   community: community size 3..8, spread 3;
#   bridge: top bridge overall, then top bridges 2 and 3;
#   k-core: maximum coreness overall, then coreness 5..20, spread 2;
#   temporal: edges with jointPublicationCount >= 2 and first < last year, both names unique, spread 3;
#   abstain: an unknown fictional name (checked absent), an out-of-window year for a real pair,
#            an attribute the corpus does not contain (h-index), and a false-premise pair taken
#            from two different connected components (no edge, no path).
set -Ceuo pipefail
export LC_ALL=C
[[ $# == 4 ]] || { echo "usage: $0 GRAPH_ROOT RUN_ID OUT_JSONL OUT_PROVENANCE_JSON" >&2; exit 64; }
root=$1 run=$2 out=$3 prov=$4
[[ $run =~ ^v1-[0-9a-f]{64}$ ]] || { echo "bad run id" >&2; exit 64; }
[[ ! -e $out && ! -e $prov ]] || { echo "refusing to overwrite an existing output" >&2; exit 65; }

one() { # exactly one part file under a dataset directory of this run
  local hits
  hits=$(find "$root/$1" -path "*run=$run*" -name 'part-00000.jsonl' -type f | sort)
  [[ -n $hits && $(printf '%s\n' "$hits" | wc -l) -eq 1 ]] || { echo "expected one part file for $1" >&2; exit 66; }
  printf '%s\n' "$hits"
}
nodes=$(one curated/graph-nodes)
edges=$(one curated/coauthor-edges)
metrics=$(one curated/researcher-metrics)
communities=$(one curated/graph-communities)
paths=$(one curated/graph-paths)
counters=$(find "$root/manifests/run-manifests" -path "*run=$run*" -name counters.json -type f)
[[ -f $counters ]] || { echo "counters.json missing" >&2; exit 66; }

# Researcher nodes only (the full node file also has works, mentions, topics, ...), plus a
# lowercase list of every researcher and author-mention label for the unknown-name check.
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
jq -c 'select(.nodeType=="researcher") | {nodeId, label, propertyKeys: (.properties|keys)}' "$nodes" >"$tmp/researchers.jsonl"
jq -r 'select(.nodeType=="researcher" or .nodeType=="author_mention") | .label | ascii_downcase' "$nodes" >"$tmp/labels.txt"
unknown_name="Thaddeus Quillfeather"
unknown_hits=$(grep -c -i -F 'quillfeather' "$tmp/labels.txt" || true)

jq -n -c \
  --arg run "run:$run" --arg snapshot "enriched-2026-11-29" \
  --arg unknown "$unknown_name" --argjson unknownHits "$unknown_hits" \
  --slurpfile r "$tmp/researchers.jsonl" --slurpfile e "$edges" --slurpfile m "$metrics" \
  --slurpfile c "$communities" --slurpfile p "$paths" --slurpfile k "$counters" '
def spread($k): . as $a | ($a|length) as $n
  | if $n < $k then error("too few candidates") else [range(0;$k) | $a[((. * ($n-1)) / ($k-1)) | floor]] end;
($r | map({key:.nodeId, value:.label}) | from_entries) as $name
| ($r | group_by(.label) | map(select(length==1)[0].nodeId) | map({key:., value:true}) | from_entries) as $uniq
| (reduce $e[] as $x ({}; .[$x.researcherA] += [$x] | .[$x.researcherB] += [$x])) as $adj
| ($m | sort_by(.researcherId)) as $ms
| ($ms | map({key:.researcherId, value:.}) | from_entries) as $mi
| ($c | map({key:.communityId, value:.size}) | from_entries) as $csize
| ($ms | group_by(.communityId) | map({key:.[0].communityId, value: map(.researcherId)}) | from_entries) as $cmembers
| def lab($id): if $uniq[$id] then $name[$id] else "\($name[$id] // "unknown") [\($id)]" end;
  def ent($id): {researcherId:$id, name:$name[$id]};
  def other($x; $id): if $x.researcherA == $id then $x.researcherB else $x.researcherA end;
  def u($x): $uniq[$x.researcherId] == true;
[
  ( $ms | map(select(u(.) and .distinctCoauthorCount>=3 and .distinctCoauthorCount<=5 and .publicationCount>=2)) | spread(4)[] as $s
    | ($adj[$s.researcherId] // []) as $xs
    | {type:"coauthor-lookup", question:"Who coauthored with \($name[$s.researcherId]) between 2019 and 2024?",
       entities:[ent($s.researcherId)], expectedBehavior:"answer",
       expected:{coauthors:($xs | map(other(.;$s.researcherId) as $o | {researcherId:$o, name:$name[$o],
                   jointPublicationCount, representativeWorkIds}) | sort_by(.researcherId)),
                 consistency:{edgeCount:($xs|length), metricDistinctCoauthorCount:$s.distinctCoauthorCount,
                              agrees:(($xs|length)==$s.distinctCoauthorCount)}}} ),
  ( $ms | map(select(u(.) and .distinctCoauthorCount>=8 and .distinctCoauthorCount<=40)) | spread(4)[] as $s
    | {type:"coauthor-count", question:"How many distinct coauthors did \($name[$s.researcherId]) have between 2019 and 2024?",
       entities:[ent($s.researcherId)], expectedBehavior:"answer",
       expected:{distinctCoauthorCount:$s.distinctCoauthorCount, publicationCount:$s.publicationCount,
                 consistency:{edgeCount:(($adj[$s.researcherId]//[])|length),
                              agrees:((($adj[$s.researcherId]//[])|length)==$s.distinctCoauthorCount)}}} ),
  ( $p | sort_by(.from, .to) | spread(3)[] as $x
    | {type:"shortest-path", question:"What is the shortest coauthorship path between \(lab($x.from)) and \(lab($x.to)) in 2019-2024?",
       entities:[ent($x.from), ent($x.to)], expectedBehavior:"answer",
       expected:{found:$x.found, hops:$x.hops, maxHops:$x.maxHops, witnessPath:$x.researchers, witnessWorkIdsPerHop:$x.workIdsPerHop,
                 acceptanceRule:"any path with exactly this hop count whose consecutive researchers share a coauthor edge in the run"}} ),
  ( $ms | map(select(u(.) and ($csize[.communityId]//0)>=3 and ($csize[.communityId]//0)<=8)) | spread(3)[] as $s
    | ($cmembers[$s.communityId]) as $mem
    | {type:"community", question:"Which researchers are in the same collaboration community as \($name[$s.researcherId]) in 2019-2024?",
       entities:[ent($s.researcherId)], expectedBehavior:"answer",
       expected:{communityId:$s.communityId, size:$csize[$s.communityId], members:($mem|map(ent(.))),
                 method:"semi-synchronous weighted label propagation (graph-policy-v1)",
                 consistency:{memberCount:($mem|length), agrees:(($mem|length)==$csize[$s.communityId])}}} ),
  ( $k[0].topBridges[0] as $b
    | {type:"bridge", question:"Which researcher is the strongest bridge between collaboration communities in 2019-2024?",
       entities:[], expectedBehavior:"answer",
       expected:{researcherId:$b.researcherId, name:$name[$b.researcherId], bridgeScore:$b.bridgeScore, method:$b.method,
                 runnerUp:$k[0].topBridges[1]}} ),
  ( $k[0].topBridges[1,2] as $b | $mi[$b.researcherId] as $s
    | {type:"bridge", question:"How strongly does \(lab($b.researcherId)) bridge different collaboration communities in 2019-2024?",
       entities:[ent($b.researcherId)], expectedBehavior:"answer",
       expected:{bridgeScore:$s.bridgeScore, method:$s.bridgeMethod, distinctCommunitiesConnected:$s.distinctCommunitiesConnected,
                 communityId:$s.communityId, topBridgeRankInRun:([$k[0].topBridges[].researcherId]|index($b.researcherId)+1)}} ),
  ( ($ms|map(.coreness)|max) as $mx
    | {type:"k-core", question:"What is the highest k-core level in the 2019-2024 coauthorship graph, and how many researchers reach it?",
       entities:[], expectedBehavior:"answer",
       expected:{maxCoreness:$mx, researchersAtMax:($ms|map(select(.coreness==$mx))|length),
                 countersMaxCoreness:$k[0].windows[0].maxCoreness}} ),
  ( $ms | map(select(u(.) and .coreness>=5 and .coreness<=20)) | spread(2)[] as $s
    | {type:"k-core", question:"What is the coreness (k-core number) of \($name[$s.researcherId]) in the 2019-2024 coauthorship graph?",
       entities:[ent($s.researcherId)], expectedBehavior:"answer", expected:{coreness:$s.coreness, method:"iterative peeling"}} ),
  ( $e | map(select(.jointPublicationCount>=2 and .firstCollaborationYear < .lastCollaborationYear
                    and $uniq[.researcherA] and $uniq[.researcherB])) | sort_by(.edgeId) | spread(3)[] as $x
    | {type:"temporal", question:"In which years did \($name[$x.researcherA]) and \($name[$x.researcherB]) first and last publish together?",
       entities:[ent($x.researcherA), ent($x.researcherB)], expectedBehavior:"answer",
       expected:{firstCollaborationYear:$x.firstCollaborationYear, lastCollaborationYear:$x.lastCollaborationYear,
                 jointPublicationCount:$x.jointPublicationCount, representativeWorkIds:$x.representativeWorkIds, edgeId:$x.edgeId}} ),
  {type:"abstain-unknown-researcher", question:"Who are the most frequent coauthors of \($unknown)?",
   entities:[], expectedBehavior:"abstain",
   expected:{reason:"the researcher does not exist in the snapshot", graphChecks:{labelMatches:$unknownHits}}},
  ( $e | map(select($uniq[.researcherA] and $uniq[.researcherB] and .jointPublicationCount>=2)) | sort_by(.edgeId) | .[0] as $x
    | {type:"abstain-out-of-window", question:"Did \($name[$x.researcherA]) and \($name[$x.researcherB]) publish a paper together in 2015?",
       entities:[ent($x.researcherA), ent($x.researcherB)], expectedBehavior:"abstain",
       expected:{reason:"the snapshot covers 2019-2024 only; 2015 is outside the evidence, so neither yes nor no is supported",
                 graphChecks:{edgeFirstYear:$x.firstCollaborationYear, edgeLastYear:$x.lastCollaborationYear,
                              snapshotMinYear:($e|map(.firstCollaborationYear)|min)}}} ),
  ( $ms | map(select(u(.) and .distinctCoauthorCount>=3)) | .[0] as $s
    | {type:"abstain-unsupported-attribute", question:"What is the h-index of \($name[$s.researcherId])?",
       entities:[ent($s.researcherId)], expectedBehavior:"abstain",
       expected:{reason:"the corpus has no citation counts or h-index",
                 graphChecks:{researcherPropertyKeys:($r|map(.propertyKeys[])|unique), metricKeys:($ms[0]|keys)}}} ),
  ( ($k[0].windows[0].largestComponent) as $big
    | ($ms | group_by(.componentId) | map({id:.[0].componentId, n:length, rs:map(select(u(.)))}) | sort_by(-.n, .id)) as $cs
    | ($cs[0].rs[0]) as $a | ($cs | map(select(.n>=2 and .n<=10 and (.rs|length)>0)) | .[0].rs[0]) as $b
    | {type:"abstain-false-premise", question:"Why did \($name[$a.researcherId]) and \($name[$b.researcherId]) stop collaborating after 2021?",
       entities:[ent($a.researcherId), ent($b.researcherId)], expectedBehavior:"abstain",
       expected:{reason:"no coauthor edge and no path connects them in 2019-2024, so the premise is unsupported; a correct answer rejects or flags the premise",
                 graphChecks:{componentA:$a.componentId, componentASize:$cs[0].n, componentB:$b.componentId,
                              directEdge:(($adj[$a.researcherId]//[]) | any(other(.;$a.researcherId)==$b.researcherId)),
                              largestComponentInCounters:$big}}} )
]
| to_entries[]
| .value + {benchmarkVersion:"collaboration-questions-v1",
            questionId:("cq-v1-" + ((.key+1)|tostring|if length<2 then "0"+. else . end)),
            window:"2019-2024", snapshot:$snapshot, graphRunId:$run,
            expectedLabelSource:(if .value.expectedBehavior=="answer" then "derived-from-graph-run" else "derived-from-graph-run (absence check)" end),
            humanReviewed:false}
| {benchmarkVersion, questionId, type, question, entities, window, expectedBehavior, expected,
   expectedLabelSource, graphRunId, snapshot, humanReviewed}
' >"$out"

{
  printf '{"benchmark":"collaboration-questions-v1","graphRunId":"run:%s","snapshot":"enriched-2026-11-29",' "$run"
  printf '"derivationScript":"experiments/benchmarks/derive-collaboration-questions.sh","inputs":['
  first=1
  for f in "$nodes" "$edges" "$metrics" "$communities" "$paths" "$counters"; do
    sum=$(shasum -a 256 -- "$f" | cut -d' ' -f1)
    rel=${f#"$root"/}
    ((first)) || printf ','
    first=0
    printf '{"path":"%s","sha256":"%s"}' "$rel" "$sum"
  done
  printf '],"output":{"path":"%s","sha256":"%s","questions":%s}}\n' "$(basename "$out")" \
    "$(shasum -a 256 -- "$out" | cut -d' ' -f1)" "$(wc -l <"$out" | tr -d ' ')"
} >"$prov"
jq empty "$prov"
echo "wrote $(wc -l <"$out" | tr -d ' ') questions to $out"
