#!/usr/bin/env bash
# enforce-ownership.sh - ScholarChain one-writer-per-artifact fence.
#
# Wiring: PreToolUse, matcher "Write|Edit|MultiEdit|NotebookEdit" (.claude/settings.json).
# Standalone modes:
#   enforce-ownership.sh --owner-of <path> [base]  print the owner token for a path
#   enforce-ownership.sh --resolve <path> [base]   print the normalized absolute path
#                                                  ("~", ".", ".." and the nearest existing
#                                                  ancestor's symlinks resolved); read-only
#   enforce-ownership.sh < hook.json                evaluate a synthetic PreToolUse payload
#
# The ownership map below MUST match the ownership map in docs/agents.md.
# guard-dangerous.sh calls --owner-of so the map exists in exactly one script.
#
# Identity: PreToolUse stdin carries "agent_type" when the hook fires inside a
# subagent (observed live for Bash and Edit inside a factory-engineer subagent,
# Phase 1). When it is absent the caller is treated as the main session
# (orchestrator or human), which may write only docs/agent-runs/** evidence,
# not its README.md. Any agent_type not in ROSTER is denied every write,
# including writes outside the project (fail closed).
#
# Owner tokens: an agent name, or one of
#   GENERATED  build/runtime output (e.g. .claude/.last-test-run, target/); no writer
#   NOWRITER   personal or tool state (.claude/settings.local.json, .git/, IDE dirs)
#   HUMAN      human-owned (LICENSE)
#   EVIDENCE   docs/agent-runs/** except README.md; human/orchestrator evidence
#   LEDGER     dependency ledger; structure=build-engineer, values=dependency-updater
#   B5PENDING  reports/** other than reports/releases/**, reports/deployments/**
#              (deploy-engineer) and exactly reports/final-report.md
#              (documentation-engineer): no writer; default deny (Phase 1 B5,
#              SPLIT APPROVED BY HUMAN ARCHITECT - PENDING PHASE 1 RATIFICATION)
#   INFRA_APPSRC  application source under infra/** (round 6 list; round 7: one
#              list, INFRA_APPSRC_EXTS below, drives both the rule and the
#              block message): infra-engineer owns infrastructure artifacts
#              only (decision 4)
#   NONASCII   (round 7) a path with a non-ASCII byte: never classified, denied
#              for every caller (APFS folds some non-ASCII names onto ASCII)
#   INFRA_DOCS Markdown (*.md, *.markdown) under infra/**: no infrastructure-
#              documentation artifact is approved, so no writer (decision 4)
#   UNOWNED    no ratified owner; route to orchestrator for a factory amendment
#   SCRATCH    outside the project, inside a disposable scratch root (/tmp,
#              /private/tmp, /var/folders, /private/var/folders, $TMPDIR) after
#              symlinks are resolved: writable by the main session and every
#              rostered agent
#   OUTSIDE    outside the project and outside the scratch roots: default deny
#              (round 6, finding 8); needs human approval
#   CLAUDE_CONFIG  Claude / agent configuration outside the project: ~/.claude
#              and everything under it (CLAUDE.md, agents, commands, settings*,
#              hooks, skills, plugins, projects/*/memory), ~/.claude.json*,
#              ~/.config/claude*, ~/Library/Application Support/Claude*,
#              /Library/Application Support/ClaudeCode, $CLAUDE_CONFIG_DIR, and
#              any other directory named .claude, even when reached through a
#              symlink from a scratch root: never writable
#   SENSITIVE  outside the project and security-sensitive (~/.ssh, ~/.aws, shell rc ...)
#
# deploy-engineer records (reports/releases/**, reports/deployments/**) are
# CREATE-ONLY and are created ONLY through the exclusive-create helper
#   .claude/hooks/guard-dangerous.sh --create-record <reports/...> --from <scratch-file>
# (noclobber exclusive-create, behaviourally tested under race fixtures;
# syscall-level O_EXCL unverified; see guard-dangerous.sh). The Write tool cannot create
# atomically (this hook's existence test and the write are separate steps), so
# Write of a new record is denied (record-create-via-helper), and Write over an
# existing record and Edit/MultiEdit/NotebookEdit are denied (record-immutable).
# Rollback target verification relies on these records, so they are immutable
# once written. (Phase 1 round 3; proposal, pending human ratification.)
#
# Exit codes (hook mode): 0 allow, 2 deny (stderr is shown to Claude).
# Bash 3.2 compatible. Requires jq for hook mode.

PROG="enforce-ownership.sh"

# Round 7 (finding B): byte-wise C locale for every tr/sed/grep step, so path
# parsing and lowercasing cannot fail or change on non-ASCII or invalid input.
export LC_ALL=C
unset LANGUAGE

# Proposed dependency-ledger path (PENDING HUMAN REVIEW; confirmed in Phase 2).
LEDGER_REL="project/versions.scala"

# Ratified roster (docs/agents.md section 1). validate-agent-files.sh checks
# that this list equals the set of .claude/agents/*.md files.
ROSTER="factory-engineer build-engineer domain-engineer dataset-engineer hadoop-engineer entity-resolution-engineer spark-engineer storage-engineer rag-engineer service-engineer test-engineer code-reviewer infra-engineer deploy-engineer experiment-engineer documentation-engineer incident-responder dependency-updater"

# lc: ASCII lowercase plus (round 7) the APFS folds onto ASCII (KELVIN SIGN,
# LONG S, SHARP S, CAPITAL SHARP S, ligatures U+FB00-FB06); same list as
# guard-dangerous.sh. Paths with any non-ASCII byte are denied before the
# ownership map is consulted (NONASCII), so lc's folding matters only for
# --owner-of callers that classify without denying.
FOLD_SED=$'s/\xe2\x84\xaa/k/g; s/\xc5\xbf/s/g; s/\xc3\x9f/ss/g; s/\xe1\xba\x9e/ss/g; s/\xef\xac\x80/ff/g; s/\xef\xac\x81/fi/g; s/\xef\xac\x82/fl/g; s/\xef\xac\x83/ffi/g; s/\xef\xac\x84/ffl/g; s/\xef\xac\x85/st/g; s/\xef\xac\x86/st/g'
lc() {
  case "$1" in
    *[![:ascii:]]*) printf '%s' "$1" | tr '[:upper:]' '[:lower:]' | sed -e "$FOLD_SED" ;;
    *) printf '%s' "$1" | tr '[:upper:]' '[:lower:]' ;;
  esac
}
# lcx (round 8, LOW 2): fail-checked lc. Stores the result in the variable
# named $1 and returns 1 when any stage of the tr/sed pipeline fails, or when
# the output is implausible: for ASCII input a different length (tr maps byte
# to byte; trailing newlines, which the command substitution strips, are
# removed from the input first), for non-ASCII input empty output. owner_of
# runs in a command substitution, so it cannot deny directly: on failure it
# prints LCFAIL, which the hook denies (tokenizer-failure) and which the
# guard's check_target treats as an unknown owner (bash-write-ownership).
# Every lc call in this hook goes through lcx.
lcx() { # $1 result variable, $2 text
  local __o __t="$2"
  __o="$(set -o pipefail; lc "$2")" || return 1
  while [ "${__t%$'\n'}" != "$__t" ]; do __t="${__t%$'\n'}"; done
  case "$__t" in
    *[![:ascii:]]*) [ -n "$__o" ] || return 1 ;;
    *) [ "${#__o}" -eq "${#__t}" ] || return 1 ;;
  esac
  printf -v "$1" '%s' "$__o"
}

# Round 7: application-source extensions denied under infra/** (decision 4).
# One list drives both the rule (owner_of_rel) and the block message.
INFRA_APPSRC_EXTS="scala sc sbt java kt kts groovy clj py js mjs cjs ts tsx jsx go rb rs c cc cpp h cs php pl swift"
is_infra_appsrc() { # $1 lowercased repo-relative path under infra/
  local e
  for e in $INFRA_APPSRC_EXTS; do
    case "$1" in infra/*."$e") return 0 ;; esac
  done
  return 1
}
infra_appsrc_list() { local e o=""; for e in $INFRA_APPSRC_EXTS; do o="$o${o:+, }*.$e"; done; printf '%s' "$o"; }

project_dir() {
  local d="${CLAUDE_PROJECT_DIR:-}"
  if [ -z "$d" ]; then
    d="$(git rev-parse --show-toplevel 2>/dev/null)"
  fi
  [ -z "$d" ] && d="$(pwd)"
  (cd "$d" 2>/dev/null && pwd -P) || printf '%s' "$d"
}

# normalize_path <path> <base-dir>: absolute path, "." and ".." collapsed,
# nearest existing ancestor resolved through symlinks (pwd -P).
normalize_path() {
  local p="$1" base="$2" comp out="" i n
  case "$p" in
    /*) ;;
    "~") p="$HOME" ;;
    "~/"*) p="$HOME/${p#\~/}" ;;
    *) p="$base/$p" ;;
  esac
  local -a parts stack
  stack=()
  IFS='/' read -r -a parts <<EOF
$p
EOF
  for comp in "${parts[@]}"; do
    case "$comp" in
      ""|".") ;;
      "..")
        n=${#stack[@]}
        if [ "$n" -gt 0 ]; then
          unset "stack[$((n-1))]"
          if [ "$n" -gt 1 ]; then stack=("${stack[@]}"); else stack=(); fi
        fi ;;
      *) stack[${#stack[@]}]="$comp" ;;
    esac
  done
  n=${#stack[@]}
  i=0
  while [ "$i" -lt "$n" ]; do out="$out/${stack[$i]}"; i=$((i+1)); done
  [ -z "$out" ] && out="/"
  # Resolve the nearest existing ancestor directory physically.
  local dir="$out" rest=""
  while [ "$dir" != "/" ] && [ ! -d "$dir" ]; do
    rest="/$(basename "$dir")$rest"
    dir="$(dirname "$dir")"
  done
  local real
  real="$(cd "$dir" 2>/dev/null && pwd -P)" || real="$dir"
  [ "$real" = "/" ] && real=""
  printf '%s%s' "$real" "$rest"
}

# resolve_links <absolute normalized path>: follow every symlink component that
# normalize_path could not resolve (the leaf, and dangling links in the
# not-yet-existing tail), up to 20 hops, re-normalizing each target. A link in
# a scratch root that points at ~/.claude/CLAUDE.md or ~/.claude/agents is
# therefore classified by what it points to (round 6, finding 8). A loop or
# an unreadable link yields a path outside every allowed root (denied).
resolve_links() {
  local p="$1" hops=0 pre rest comp t changed
  while [ "$hops" -lt 20 ]; do
    changed=0; pre=""; rest="${p#/}"
    while [ -n "$rest" ]; do
      comp="${rest%%/*}"
      if [ "$comp" = "$rest" ]; then rest=""; else rest="${rest#*/}"; fi
      pre="$pre/$comp"
      if [ -L "$pre" ]; then
        t="$(readlink "$pre" 2>/dev/null)" || { printf '%s' "/nonexistent-unreadable-symlink"; return; }
        case "$t" in /*) ;; *) t="$(dirname "$pre")/$t" ;; esac
        [ -n "$rest" ] && t="$t/$rest"
        p="$(normalize_path "$t" /)"; changed=1; hops=$((hops+1))
        break
      fi
    done
    [ "$changed" -eq 1 ] || { printf '%s' "$p"; return; }
  done
  printf '%s' "/nonexistent-symlink-loop"
}

# Build output (round 6, finding 12): only top-level target/, project/target/,
# project/project/, modules/<module>/target/, tests/target/ and
# tests/<suite>/target/ are generated. A source package directory named
# "target" (for example modules/core/src/main/scala/target/X.scala) keeps its
# module owner.
GENERATED_RE='^(target|project/target|project/project|modules/[^/]+/target|tests/target|tests/[^/]+/target)(/|$)'

# owner_of_rel <lowercased repo-relative path>
owner_of_rel() {
  local r="$1"
  if [[ "$r" =~ $GENERATED_RE ]]; then echo GENERATED; return; fi
  case "$r" in
    .claude/.last-test-run) echo GENERATED ;;
    .claude/settings.local.json) echo NOWRITER ;;
    claude.md|docs/agents.md|docs/agent-runs/readme.md|.mcp.json|.claude/settings.json) echo factory-engineer ;;
    .claude/agents/*|.claude/hooks/*|.claude/commands/*) echo factory-engineer ;;
    .claude|.claude/*) echo UNOWNED ;;
    .git|.git/*|.bsp/*|.metals/*|.bloop/*|.idea/*|.vscode/*|.ds_store|*/.ds_store) echo NOWRITER ;;
    docs/agent-runs/*) echo EVIDENCE ;;
    docs/incidents/*) echo incident-responder ;;
    docs/*) echo documentation-engineer ;;
    readme.md) echo documentation-engineer ;;
    license|license.*) echo HUMAN ;;
    "$LEDGER_REL") echo LEDGER ;;
    build.sbt|project/*|.scalafmt.conf|.scalafix.conf|.gitignore|.sbtopts|.jvmopts|.dockerignore) echo build-engineer ;;
    docker-compose*.yml|docker-compose*.yaml|compose*.yml|compose*.yaml|packaging/*) echo build-engineer ;;
    modules/core/*) echo domain-engineer ;;
    modules/hadoop/*) echo hadoop-engineer ;;
    modules/entity-resolution/*) echo entity-resolution-engineer ;;
    modules/spark/*) echo spark-engineer ;;
    modules/storage/*) echo storage-engineer ;;
    modules/rag/*) echo rag-engineer ;;
    modules/services/*) echo service-engineer ;;
    datasets/*) echo dataset-engineer ;;
    prompts/*) echo rag-engineer ;;
    tests/*) echo test-engineer ;;
    infra/*) if is_infra_appsrc "$r"; then echo INFRA_APPSRC
             else case "$r" in infra/*.md|infra/*.markdown) echo INFRA_DOCS ;; *) echo infra-engineer ;; esac; fi ;;
    scripts/*|.github/*) echo infra-engineer ;;
    experiments/*|load-tests/*) echo experiment-engineer ;;
    reports/deployments/*|reports/releases/*) echo deploy-engineer ;;
    reports/final-report.md) echo documentation-engineer ;;
    reports|reports/*) echo B5PENDING ;;
    *) echo UNOWNED ;;
  esac
}

# owner_of <path> [base-dir] -> prints owner token
owner_of() {
  local p="$1" base="${2:-$(pwd)}" proj abs rel abs_lc proj_lc home_lc tmp_lc cfg_lc
  proj="$(project_dir)"
  # Round 7 (finding B, fail closed): a path with any non-ASCII byte is not
  # classified. The case-insensitive APFS volume folds some non-ASCII spellings
  # onto ASCII names (observed: docs/agent<U+017F>.md opens docs/agents.md,
  # hoo<U+212A>s opens hooks), so the map could name the wrong owner.
  case "$p" in *[![:ascii:]]*) echo NONASCII; return ;; esac
  abs="$(normalize_path "$p" "$base")"
  abs="$(resolve_links "$abs")"
  case "$abs" in *[![:ascii:]]*) echo NONASCII; return ;; esac
  lcx abs_lc "$abs" || { echo LCFAIL; return; }
  lcx proj_lc "$proj" || { echo LCFAIL; return; }
  if [ "$abs_lc" = "$proj_lc" ]; then echo UNOWNED; return; fi
  case "$abs_lc" in
    "$proj_lc"/*)
      rel="${abs_lc#"$proj_lc"/}"
      owner_of_rel "$rel"
      return ;;
  esac
  # Outside the project (round 6, finding 8): default deny. Claude / agent
  # configuration first, then credential and shell-startup files, then the
  # disposable scratch roots; everything else is OUTSIDE (denied).
  lcx home_lc "$(cd "$HOME" 2>/dev/null && pwd -P)" || { echo LCFAIL; return; }
  cfg_lc=""
  if [ -n "${CLAUDE_CONFIG_DIR:-}" ]; then
    lcx cfg_lc "$(normalize_path "$CLAUDE_CONFIG_DIR" /)" || { echo LCFAIL; return; }
  fi
  if [ -n "$cfg_lc" ]; then
    case "$abs_lc" in "$cfg_lc"|"$cfg_lc"/*) echo CLAUDE_CONFIG; return ;; esac
  fi
  case "$abs_lc" in
    "$home_lc"/.claude|"$home_lc"/.claude/*|"$home_lc"/.claude.json|"$home_lc"/.claude.json.*|\
    "$home_lc"/.config/claude|"$home_lc"/.config/claude/*|"$home_lc"/.config/claude-*|\
    "$home_lc/library/application support/claude"*|"/library/application support/claudecode"|"/library/application support/claudecode/"*|\
    */.claude|*/.claude/*)
      echo CLAUDE_CONFIG; return ;;
    "$home_lc"/.ssh|"$home_lc"/.ssh/*|"$home_lc"/.aws|"$home_lc"/.aws/*|"$home_lc"/.gnupg|"$home_lc"/.gnupg/*|\
    "$home_lc"/.config/git/*|"$home_lc"/.gitconfig|\
    "$home_lc"/.zshrc|"$home_lc"/.zprofile|"$home_lc"/.zshenv|"$home_lc"/.bashrc|"$home_lc"/.bash_profile|"$home_lc"/.profile|\
    "$home_lc"/.netrc|"$home_lc"/.git-credentials|"$home_lc"/.docker/*|"$home_lc"/library/launchagents/*|/etc/*|/private/etc/*)
      echo SENSITIVE; return ;;
  esac
  case "$abs_lc" in
    /tmp/?*|/private/tmp/?*|/var/folders/?*|/private/var/folders/?*) echo SCRATCH; return ;;
  esac
  if [ -n "${TMPDIR:-}" ]; then
    lcx tmp_lc "$(normalize_path "$TMPDIR" /)" || { echo LCFAIL; return; }
    tmp_lc="${tmp_lc%/}"
    case "$tmp_lc" in ""|/|"$home_lc"|"$proj_lc") ;; *)
      case "$abs_lc" in "$tmp_lc"/?*) echo SCRATCH; return ;; esac ;;
    esac
  fi
  echo OUTSIDE
}

deny() {
  # $1 rule id, $2 what, $3 why, $4 owner/gate
  printf 'BLOCKED by %s [%s]\nWhat: %s\nWhy: %s\nOwner/gate: %s\n' "$PROG" "$1" "$2" "$3" "$4" >&2
  exit 2
}

if [ "${1:-}" = "--owner-of" ]; then
  [ -n "${2:-}" ] || { echo "usage: $PROG --owner-of <path>" >&2; exit 64; }
  owner_of "$2" "${3:-$(pwd)}"
  exit 0
fi
if [ "${1:-}" = "--resolve" ]; then
  [ -n "${2:-}" ] || { echo "usage: $PROG --resolve <path> [base]" >&2; exit 64; }
  normalize_path "$2" "${3:-$(pwd)}"
  echo
  exit 0
fi

command -v jq >/dev/null 2>&1 || deny "jq-missing" "a file write" "jq is required to evaluate ownership; failing closed" "Install jq (documented prerequisite in docs/agents.md)"

INPUT="$(cat)"
[ -n "$INPUT" ] || { echo "usage: $PROG < PreToolUse-hook-json | $PROG --owner-of <path>" >&2; exit 64; }

TOOL="$(printf '%s' "$INPUT" | jq -r '.tool_name // empty' 2>/dev/null)" || deny "bad-json" "unparseable hook input" "cannot verify ownership; failing closed" "factory-engineer (hook bug report)"
AGENT="$(printf '%s' "$INPUT" | jq -r '.agent_type // empty' 2>/dev/null)"
CWD="$(printf '%s' "$INPUT" | jq -r '.cwd // empty' 2>/dev/null)"
FILE="$(printf '%s' "$INPUT" | jq -r '.tool_input.file_path // .tool_input.notebook_path // .tool_input.path // empty' 2>/dev/null)"
[ -n "$CWD" ] || CWD="$(project_dir)"
WHO="${AGENT:-main session (orchestrator)}"

[ -n "$FILE" ] || deny "no-path" "$TOOL with no file path" "ownership cannot be checked without a target path" "orchestrator"

if [ -n "$AGENT" ]; then
  case " $ROSTER " in
    *" $AGENT "*) ;;
    *) deny "unknown-agent" "$TOOL to $FILE by unrostered agent '$AGENT'" "only agents in the ratified roster (docs/agents.md section 1) may write; unknown or built-in agent types own nothing (fail closed)" "Orchestrator: route the work to a rostered owner, or a factory-engineer roster amendment" ;;
  esac
fi

if [ -L "$FILE" ] || { case "$FILE" in /*) false ;; *) [ -L "$CWD/$FILE" ] ;; esac; }; then
  deny "symlink-write" "$TOOL to symlink $FILE by $WHO" "writes through symlinks could bypass the ownership map" "Write the real path, or ask the orchestrator to route to its owner"
fi

OWNER="$(owner_of "$FILE" "$CWD")"

case "$OWNER" in
  SCRATCH) exit 0 ;;
  OUTSIDE)
    deny "outside-repo-default-deny" "$TOOL to $FILE by $WHO" "writes outside the repository are default-deny; only the disposable scratch roots /tmp, /private/tmp, /var/folders and \$TMPDIR are writable (round 6, finding 8)" "Write scratch output under /tmp or \$TMPDIR; any other location needs human approval through a ratified factory-engineer amendment" ;;
  CLAUDE_CONFIG)
    deny "claude-config" "$TOOL to $FILE by $WHO" "Claude and agent configuration outside this repository (~/.claude/** including CLAUDE.md, agents, commands, settings, hooks, skills, plugins and project memory; ~/.claude.json; any .claude directory) is a side door around the constitution and is never agent-writable, even through a symlink from a scratch root (round 6, finding 8)" "Human only; this repository's constitution changes only through factory-engineer proposals and human ratification" ;;
  SENSITIVE)
    deny "sensitive-path" "$TOOL to $FILE by $WHO" "credential, shell-startup, or user-level Claude settings files are never agent-writable" "Human only, outside Claude Code" ;;
  GENERATED)
    deny "generated-artifact" "$TOOL to $FILE by $WHO" "this path is generated build/runtime state (e.g. .claude/.last-test-run is written only by the Phase 2 sbt markTestRun task after tests pass); forging it would defeat the test gate" "build-engineer owns the generator; run the test command (sbt check, delivered Phase 2) instead" ;;
  NOWRITER)
    deny "no-agent-writer" "$TOOL to $FILE by $WHO" "personal, VCS, or IDE state has no agent writer (.claude/settings.local.json is personal and uncommitted)" "Human only" ;;
  HUMAN)
    deny "human-owned" "$TOOL to $FILE by $WHO" "this artifact is human-owned (LICENSE is the instructor/human legal baseline)" "Human architect" ;;
  B5PENDING)
    deny "b5-pending-reports" "$TOOL to $FILE by $WHO" "reports/** has exactly three writable classes: reports/releases/** and reports/deployments/** (deploy-engineer) and the exact file reports/final-report.md (documentation-engineer); every other report path, including dependency update reports, is default-deny (Phase 1 B5, split approved by the human architect, pending Phase 1 ratification); review, test and dependency update reports are returned as final messages and stored by the orchestrator under docs/agent-runs/phase-NN/" "Return the report in your final message; a new report path needs a ratified factory-engineer amendment" ;;
  LCFAIL)
    deny "tokenizer-failure" "$TOOL to $FILE by $WHO" "the hook could not lowercase the path for the ownership map (a tr/sed step failed); an unclassified path is denied (round 8, LOW 2; fail closed)" "Retry; if a harmless write is denied here, report it to factory-engineer through the orchestrator" ;;
  NONASCII)
    deny "non-ascii-path" "$TOOL to $FILE by $WHO" "a write path with a non-ASCII byte is denied: on the case-insensitive APFS volume some non-ASCII spellings open ASCII files (docs/agent<LONG S>.md opens docs/agents.md), so the ownership map cannot be applied to them (round 7, fail closed)" "Use the plain ASCII path; a genuine non-ASCII file name needs a ratified factory-engineer amendment" ;;
  INFRA_APPSRC)
    deny "infra-application-source" "$TOOL to $FILE by $WHO" "infra/** is owned by infra-engineer for infrastructure artifacts only; application source ($(infra_appsrc_list)) is never infrastructure (Phase 1 decision 4)" "Module owner (docs/agents.md section 2) via the orchestrator" ;;
  INFRA_DOCS)
    deny "infra-documentation" "$TOOL to $FILE by $WHO" "infra/** grants no documentation ownership (Phase 1 decision 4) and no infrastructure-documentation artifact is approved, so Markdown under infra/** has no writer" "documentation-engineer under docs/** via the orchestrator; a specific infra document needs a ratified factory-engineer amendment" ;;
  UNOWNED)
    deny "unowned-path" "$TOOL to $FILE by $WHO" "no agent owns this path in the ratified ownership map (docs/agents.md); unowned paths are default-deny" "Orchestrator: route a factory-engineer ownership amendment for human ratification" ;;
  EVIDENCE)
    if [ -z "$AGENT" ]; then exit 0; fi
    deny "human-evidence" "$TOOL to $FILE by $AGENT" "docs/agent-runs/** (except README.md) is human/orchestrator evidence; agents return reports and the orchestrator assembles them" "Orchestrator / human architect" ;;
  LEDGER)
    if [ "$AGENT" = "build-engineer" ]; then exit 0; fi
    if [ "$AGENT" = "dependency-updater" ]; then
      if [ "$TOOL" != "Edit" ]; then
        deny "ledger-value-only" "$TOOL to dependency ledger by dependency-updater" "dependency-updater may change version values only, via Edit; whole-file writes could change ledger structure" "build-engineer owns ledger structure"
      fi
      # Round 9 (LOW 4): every step is fail-closed. jq and sed run with their
      # exit status checked (pipefail), each output carries an end marker
      # (which also keeps trailing newlines, which a bare command substitution
      # strips), and the normalized text must keep the input's line count
      # (the substitution never adds or removes a line). Any failure, a
      # missing marker or a truncated result denies the edit
      # (ledger-normalize-failure).
      ledger_fail() { deny "ledger-normalize-failure" "Edit to dependency ledger by dependency-updater" "the hook could not read or normalize the edit text (a jq or sed step failed, or its output was empty or truncated); an edit that cannot be shown to change only quoted version values is denied (round 9, LOW 4; fail closed)" "Retry; if a version-only edit is denied here, report it to factory-engineer through the orchestrator"; }
      LEDGER_END="@@LEDGER_END_R9@@"
      ledger_field() { # $1 result variable, $2 field name: the raw string, end marker checked
        local __o
        __o="$(set -o pipefail; printf '%s' "$INPUT" | jq -j --arg f "$2" --arg m "$LEDGER_END" '(.tool_input[$f] // "" | if type == "string" then . else error("not a string") end), $m')" || return 1
        case "$__o" in *"$LEDGER_END") ;; *) return 1 ;; esac
        printf -v "$1" '%s' "${__o%"$LEDGER_END"}"
      }
      norm() { # $1 result variable, $2 text: quoted version literals replaced by "<VERSION>"
        local __o __n_in __n_out
        __o="$(set -o pipefail; { printf '%s' "$2"; printf '\n%s\n' "$LEDGER_END"; } | sed -E 's/"[0-9][0-9A-Za-z.+_-]*"/"<VERSION>"/g')" || return 1
        case "$__o" in *"
$LEDGER_END") ;; *) return 1 ;; esac
        __o="${__o%"
$LEDGER_END"}"
        __n_in="$(printf '%s' "$2" | tr -cd '\n' | wc -c)" || return 1
        __n_out="$(printf '%s' "$__o" | tr -cd '\n' | wc -c)" || return 1
        [ "$((__n_in))" -eq "$((__n_out))" ] || return 1
        [ -z "$2" ] || [ -n "$__o" ] || return 1
        printf -v "$1" '%s' "$__o"
      }
      ledger_field OLD old_string || ledger_fail
      ledger_field NEW new_string || ledger_fail
      norm OLD_N "$OLD" || ledger_fail
      norm NEW_N "$NEW" || ledger_fail
      if [ -n "$OLD" ] && [ "$OLD_N" = "$NEW_N" ] && [ "$OLD" != "$NEW" ]; then exit 0; fi
      deny "ledger-value-only" "Edit to dependency ledger by dependency-updater that changes more than quoted version values" "dependency-updater owns version values only; names, entries, and structure belong to build-engineer" "build-engineer (structure) via orchestrator"
    fi
    deny "wrong-owner" "$TOOL to dependency ledger by $WHO" "ledger structure is owned by build-engineer and version values by dependency-updater" "build-engineer or dependency-updater via orchestrator" ;;
esac

# OWNER is an agent name.
# deploy-engineer records are create-only (immutable once written): rollback
# target verification relies on them, so an existing record is never rewritten.
# New records are created only through the exclusive-create --create-record
# helper (behaviourally tested under race fixtures; syscall-level O_EXCL
# unverified): the Write tool's create is not atomic with this hook's existence
# test (TOCTOU).
if [ "$AGENT" = "deploy-engineer" ] && [ "$OWNER" = "deploy-engineer" ]; then
  if [ "$TOOL" != "Write" ]; then
    deny "record-immutable" "$TOOL to $FILE by deploy-engineer" "release and deployment records are create-only and never edited; rollback target verification relies on them" "Create a new, separately named record (for example a dated correction record) with the --create-record helper; the human architect handles any genuine correction"
  fi
  TARGET_ABS="$(normalize_path "$FILE" "$CWD")"
  if [ -e "$TARGET_ABS" ] || [ -L "$TARGET_ABS" ]; then
    deny "record-immutable" "Write over existing record $FILE by deploy-engineer" "release and deployment records are immutable once written; rollback target verification relies on them" "Create a new, separately named record (for example a dated correction record) with the --create-record helper; the human architect handles any genuine correction"
  fi
  deny "record-create-via-helper" "Write of new record $FILE by deploy-engineer" "the Write tool cannot create a file atomically (this hook's existence test and the write are separate steps), so records are created only through the fail-closed, noclobber exclusive-create helper" "Write the content to a scratch file (\$TMPDIR or /tmp), then run: .claude/hooks/guard-dangerous.sh --create-record <reports/releases|deployments/...> --from <absolute scratch file>"
fi
if [ "$AGENT" = "$OWNER" ]; then exit 0; fi
if [ -z "$AGENT" ]; then
  deny "orchestrator-inline-work" "$TOOL to $FILE by main session" "the orchestrator must not perform a specialist's work inline; it may write only docs/agent-runs/** evidence (not its README.md)" "Route to $OWNER through the orchestrator"
fi
deny "wrong-owner" "$TOOL to $FILE by $AGENT" "one writer per artifact: this path is owned by $OWNER (docs/agents.md ownership map); $AGENT must decline and route" "$OWNER via the orchestrator"
