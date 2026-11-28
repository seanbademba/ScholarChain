#!/usr/bin/env bash
# validate-agent-files.sh - ScholarChain control-plane validator.
#
# Wiring (.claude/settings.json): PostToolUse, matcher "Write|Edit". In hook
# mode it runs only when the edited path is a control-plane file (CLAUDE.md,
# docs/agents.md, docs/agent-runs/README.md, .claude/**, .mcp.json) and exits 2
# with findings (feedback to Claude) if validation fails.
#
# Standalone (safe, read-only):  .claude/hooks/validate-agent-files.sh --all
#   exit 0 = all checks pass, 1 = at least one check failed.
#
# Checks: JSON syntax (settings.json, .mcp.json); agent frontmatter (name,
# description, explicit tools); name == filename; unique names; required
# roster; roster <-> files; reviewer tool fence; hook wiring, existence,
# executable bits, bash -n (+ shellcheck if installed); orphan hooks; floor
# invariant wiring and deny rules; commands reference existing agents;
# ownership map covers every owning agent; no inline credentials in .mcp.json;
# CLAUDE.md imports @docs/agents.md. Round 3: --safe-git wrapper, raw git denied
# in the strict fence, --create-record helper, record-overwrite script scan,
# record-create-via-helper, narrowed prompt-level allow entries. Round 9: no
# shell entry in permissions.allow, shell invocations parsed for every caller,
# fail-closed ledger normalization.
# Bash 3.2 compatible. Requires jq.

PROG="validate-agent-files.sh"

# Round 7 (finding B): byte-wise C locale for awk/grep/sed/sort/comm, so the
# checks are deterministic for any file content and session locale.
export LC_ALL=C
unset LANGUAGE

MODE="all"
FILE=""

if [ "${1:-}" = "--all" ] || [ -t 0 ]; then
  MODE="all"
else
  INPUT="$(cat)"
  if [ -n "$INPUT" ]; then
    MODE="hook"
    # Round 6 (finding 14): MultiEdit uses file_path, NotebookEdit notebook_path.
    FILE="$(printf '%s' "$INPUT" | jq -r '.tool_input.file_path // .tool_input.notebook_path // empty' 2>/dev/null)"
  fi
fi

PROJ="${CLAUDE_PROJECT_DIR:-$(git rev-parse --show-toplevel 2>/dev/null)}"
[ -n "$PROJ" ] || PROJ="$(pwd)"
PROJ="$(cd "$PROJ" 2>/dev/null && pwd -P)" || { echo "$PROG: cannot access project dir" >&2; exit 1; }

if [ "$MODE" = "hook" ]; then
  [ -n "$FILE" ] || exit 0
  ABS="$(cd "$(dirname "$FILE")" 2>/dev/null && pwd -P)/$(basename "$FILE")"
  REL="${ABS#"$PROJ"/}"
  case "$REL" in
    CLAUDE.md|docs/agents.md|docs/agent-runs/README.md|.mcp.json|.claude/*) ;;
    *) exit 0 ;;
  esac
fi

cd "$PROJ" || exit 1

REQUIRED_AGENTS="factory-engineer build-engineer domain-engineer dataset-engineer hadoop-engineer entity-resolution-engineer spark-engineer storage-engineer rag-engineer service-engineer test-engineer code-reviewer infra-engineer deploy-engineer experiment-engineer documentation-engineer incident-responder dependency-updater"
REQUIRED_HOOKS="guard-dangerous.sh enforce-ownership.sh format-scala.sh verify-tests-ran.sh validate-agent-files.sh"
REQUIRED_COMMANDS="deploy rollback incident run-pipeline experiment"

FAILS=0
REPORT=""
ok()   { REPORT="$REPORT
PASS  $1"; }
bad()  { REPORT="$REPORT
FAIL  $1"; FAILS=$((FAILS+1)); }
note() { REPORT="$REPORT
NOTE  $1"; }

if ! command -v jq >/dev/null 2>&1; then
  echo "$PROG: FAIL jq is required" >&2
  exit 1
fi

# ---- JSON syntax
for j in .claude/settings.json .mcp.json; do
  if [ ! -f "$j" ]; then bad "$j missing"
  elif jq empty "$j" >/dev/null 2>&1; then ok "$j parses as JSON"
  else bad "$j does not parse as JSON"; fi
done

# ---- Agent frontmatter
fm() { # file key -> value of key in first frontmatter block
  awk -v k="$2" 'NR==1 && $0!="---" {exit} NR>1 && $0=="---" {exit} NR>1 { if (index($0, k":")==1) { sub("^" k ":[ ]*", ""); print; exit } }' "$1"
}
NAMES=""
for f in .claude/agents/*.md; do
  [ -f "$f" ] || continue
  stem="$(basename "$f" .md)"
  n="$(fm "$f" name)"; d="$(fm "$f" description)"; t="$(fm "$f" tools)"
  [ -n "$n" ] && ok "$f has name ($n)" || bad "$f missing name"
  [ -n "$d" ] && ok "$f has description" || bad "$f missing description"
  if [ -z "$t" ]; then bad "$f missing explicit tools field (would inherit every tool)"
  else
    case "$t" in *"*"*|*All*) bad "$f tools field uses a wildcard: $t" ;; *) ok "$f tools: $t" ;; esac
  fi
  [ "$n" = "$stem" ] || bad "$f name '$n' does not match filename '$stem'"
  NAMES="$NAMES $n"
  # Reviewer / auditor / verifier fence.
  case "$n" in
    *review*|*audit*|*verif*)
      if printf '%s' "$t" | tr ',' '\n' | sed 's/^ *//; s/ *$//' | grep -Eq '^(Write|Edit|MultiEdit|NotebookEdit)$|^mcp__.*(create|update|delete|push|merge|write|put|add|remove)'; then
        bad "$f reviewer-class agent has a write tool: $t"
      else
        ok "$f reviewer-class agent has no write tools"
      fi
      if printf '%s' "$t" | grep -q 'Bash'; then note "$f reviewer has Bash; it is fenced to read-only allowlisted commands by guard-dangerous.sh (flagged for human attention)"; fi ;;
  esac
done
DUPS="$(printf '%s\n' $NAMES | sort | uniq -d)"
[ -z "$DUPS" ] && ok "agent names are unique" || bad "duplicate agent names: $DUPS"
for a in $REQUIRED_AGENTS; do
  [ -f ".claude/agents/$a.md" ] && ok "required agent present: $a" || bad "required agent file missing: .claude/agents/$a.md"
done

# ---- Roster in docs/agents.md <-> files
if [ -f docs/agents.md ]; then
  ROSTER="$(awk '/<!-- roster:begin -->/{f=1;next} /<!-- roster:end -->/{f=0} f' docs/agents.md | grep -Eo '^\| `[a-z-]+`' | tr -d '|` ' | sort -u)"
  FILES="$(printf '%s\n' $NAMES | sort -u)"
  MISSING_FILE="$(comm -23 <(printf '%s\n' "$ROSTER") <(printf '%s\n' "$FILES") | grep -v '^$')"
  MISSING_ROSTER="$(comm -13 <(printf '%s\n' "$ROSTER") <(printf '%s\n' "$FILES") | grep -v '^$')"
  [ -z "$MISSING_FILE" ] && ok "every roster agent has a file" || bad "roster agents without files: $MISSING_FILE"
  [ -z "$MISSING_ROSTER" ] && ok "every agent file is in the docs/agents.md roster" || bad "agent files missing from roster: $MISSING_ROSTER"
else
  bad "docs/agents.md missing"
fi

# ---- Ownership map coverage (enforce-ownership.sh is the executable map)
if [ -f .claude/hooks/enforce-ownership.sh ]; then
  for a in $NAMES; do
    [ "$a" = "code-reviewer" ] && continue
    if grep -Eq "echo $a( |;|$)" .claude/hooks/enforce-ownership.sh; then ok "ownership map has paths for $a"
    elif grep -Fq "\"\$AGENT\" = \"$a\"" .claude/hooks/enforce-ownership.sh; then ok "ownership map grants $a a bounded share (LEDGER rule)"
    else bad "ownership map has no paths for $a"; fi
  done
  if grep -Eq 'echo code-reviewer' .claude/hooks/enforce-ownership.sh; then bad "code-reviewer must own no paths"; else ok "code-reviewer owns no paths"; fi
  # Hook roster must equal the agent files (unknown agents are denied).
  HROSTER="$(sed -n 's/^ROSTER="\(.*\)"$/\1/p' .claude/hooks/enforce-ownership.sh | tr ' ' '\n' | grep -v '^$' | sort -u)"
  if [ -n "$HROSTER" ] && [ "$HROSTER" = "$(printf '%s\n' $NAMES | sort -u)" ]; then ok "enforce-ownership.sh ROSTER equals the agent files"
  else bad "enforce-ownership.sh ROSTER differs from .claude/agents/*.md"; fi
  grep -q 'deny "unknown-agent"' .claude/hooks/enforce-ownership.sh && ok "unknown agents are denied (fail closed)" || bad "enforce-ownership.sh lacks the unknown-agent denial"
  # B5 split (approved by the human architect, pending Phase 1 ratification):
  # exactly three writable report classes, everything else
  # under reports/** default-deny. The documentation-engineer row is one exact
  # path (no glob) and sits after deploy-engineer's prefixes and before the
  # catch-all, so it can neither shadow them nor be shadowed.
  EO=.claude/hooks/enforce-ownership.sh
  L_DEP="$(grep -nE '^ *reports/deployments/\*\|reports/releases/\*\) echo deploy-engineer ;;$' "$EO" | cut -d: -f1 | head -n 1)"
  L_DOC="$(grep -nE '^ *reports/final-report\.md\) echo documentation-engineer ;;$' "$EO" | cut -d: -f1 | head -n 1)"
  L_ALL="$(grep -nE '^ *reports\|reports/\*\) echo B5PENDING ;;$' "$EO" | cut -d: -f1 | head -n 1)"
  N_RPT="$(grep -cE '^ *[^#]*reports[^)]*\) echo ' "$EO")"
  if [ -n "$L_DEP" ] && [ -n "$L_DOC" ] && [ -n "$L_ALL" ] && [ "$L_DEP" -lt "$L_DOC" ] && [ "$L_DOC" -lt "$L_ALL" ] && [ "$N_RPT" -eq 3 ] \
     && ! grep -Eq 'reports/[^)]*\) echo dependency-updater' "$EO"; then
    ok "reports/** split (B5, approved, pending Phase 1 ratification): reports/releases/** + reports/deployments/** -> deploy-engineer, exactly reports/final-report.md -> documentation-engineer (ordered between them and the catch-all), all else default-deny"
  else bad "reports/** ownership rows in enforce-ownership.sh do not match the approved B5 split (dep=$L_DEP doc=$L_DOC all=$L_ALL rows=$N_RPT)"; fi
  grep -q 'deny "record-immutable"' "$EO" && ok "deploy-engineer records are create-only (record-immutable)" || bad "enforce-ownership.sh lacks the deploy-engineer create-only record rule"
  # Round 6 (finding 13), restated in round 7 (finding C): one extension list,
  # INFRA_APPSRC_EXTS, drives both the INFRA_APPSRC rule and its block message.
  # It must contain every required source extension, the rule must test it
  # before any infra-engineer row, and the message must be generated from it.
  APPSRC_LIST="$(sed -n 's/^INFRA_APPSRC_EXTS="\(.*\)"$/\1/p' "$EO" | head -n 1)"
  APPSRC_MISSING=""
  for ext in scala sc sbt java kt kts py js ts go rb; do
    case " $APPSRC_LIST " in *" $ext "*) ;; *) APPSRC_MISSING="$APPSRC_MISSING $ext" ;; esac
  done
  if [ -n "$APPSRC_LIST" ] && [ -z "$APPSRC_MISSING" ] \
     && grep -Eq '^ *infra/\*\) if is_infra_appsrc "\$r"; then echo INFRA_APPSRC$' "$EO" \
     && grep -Fq 'case "$1" in infra/*."$e") return 0 ;; esac' "$EO"; then ok "application source under infra/** is denied (decision 4; round 6 list incl. .sc .kt .py .js .ts .go .rb; round 7: one list drives rule and message)"
  else bad "infra/** application-source denial missing or incomplete (missing:${APPSRC_MISSING:- list or rule})"; fi
  if grep -Fq 'application source ($(infra_appsrc_list)) is never infrastructure' "$EO" && ! grep -Eq 'application source \(\*\.scala, \*\.java, \*\.sbt\)' "$EO"; then
    ok "infra-application-source message is generated from INFRA_APPSRC_EXTS (round 7, finding C)"
  else bad "infra-application-source message is not generated from INFRA_APPSRC_EXTS (round 7, finding C)"; fi
  # Round 7: non-ASCII write paths are denied (APFS folds some onto ASCII names).
  for must in 'case "$p" in *[![:ascii:]]*) echo NONASCII; return ;; esac' 'case "$abs" in *[![:ascii:]]*) echo NONASCII; return ;; esac' 'deny "non-ascii-path"'; do
    grep -Fq -- "$must" "$EO" && ok "enforce-ownership.sh has (round 7): $must" || bad "enforce-ownership.sh lacks round 7 rule: $must"
  done
  # Round 6 (finding 12): build output is classified by exact build-output roots only.
  if grep -Fq "GENERATED_RE='^(target|project/target|project/project|modules/[^/]+/target|tests/target|tests/[^/]+/target)(/|\$)'" "$EO" \
     && ! grep -Eq '^ *[^#]*\*/target/\*' "$EO"; then ok "target/ classification limited to build-output roots (round 6)"
  else bad "enforce-ownership.sh target/ classification is not limited to build-output roots (a */target/* row would override module ownership)"; fi
  # Round 6 (finding 8): writes outside the repository are default-deny.
  for must in 'deny "outside-repo-default-deny"' 'deny "claude-config"' 'SCRATCH) exit 0 ;;' 'echo CLAUDE_CONFIG; return ;;' 'resolve_links()' 'abs="$(resolve_links "$abs")"'; do
    grep -Fq -- "$must" "$EO" && ok "outside-repo default deny (round 6): $must" || bad "enforce-ownership.sh lacks round 6 outside-repo rule: $must"
  done
  if grep -Eq '^ *OUTSIDE\) exit 0 ;;' "$EO"; then bad "enforce-ownership.sh allows OUTSIDE writes (round 6 requires default deny)"; fi
  grep -Fq 'else case "$r" in infra/*.md|infra/*.markdown) echo INFRA_DOCS ;; *) echo infra-engineer ;; esac; fi ;;' "$EO" && grep -q 'deny "infra-documentation"' "$EO" && ok "Markdown under infra/** is denied (decision 4; no infra documentation approved)" || bad "infra/** Markdown denial missing"
fi

# ---- Tool fences narrowed in Phase 1 round 2
DU_T="$(fm .claude/agents/dependency-updater.md tools 2>/dev/null)"
if printf '%s' "$DU_T" | tr ',' '\n' | sed 's/^ *//; s/ *$//' | grep -qx 'Write'; then bad "dependency-updater must not hold Write (no writable report path; ledger Write is denied by B3)"
else ok "dependency-updater has no Write tool"; fi

# ---- B5 label in docs/agents.md (round 4: split approved by the human
# architect, never marked ratified before the human explicitly ratifies Phase 1)
if [ -f docs/agents.md ]; then
  if grep -Fq 'B5. Reports. SPLIT APPROVED BY HUMAN ARCHITECT — PENDING PHASE 1 RATIFICATION' docs/agents.md; then ok "docs/agents.md labels B5 SPLIT APPROVED BY HUMAN ARCHITECT — PENDING PHASE 1 RATIFICATION"
  else bad "docs/agents.md does not carry the B5 label 'SPLIT APPROVED BY HUMAN ARCHITECT — PENDING PHASE 1 RATIFICATION'"; fi
  B5_BAD="$(grep -E 'B5\. Reports\.' docs/agents.md | grep -E 'ACCEPTED|RATIFIED' | grep -v 'PENDING' || true)"
  if [ -n "$B5_BAD" ]; then bad "docs/agents.md marks B5 ACCEPTED or RATIFIED without PENDING; only the human architect ratifies Phase 1"; fi
fi

# ---- Reviewer Bash fence (decision 9) and remote-URL rules (decision 11)
G=.claude/hooks/guard-dangerous.sh
if [ -f "$G" ]; then
  for must in 'code-reviewer) [ "$TOOL" = "Bash" ] && check_strict_bash "$CMD" reviewer' \
              'strict_segment_ok()' \
              'command or process substitution' \
              'shell redirection or here-document' \
              'background execution or &-redirection' \
              'subshell or grouping parentheses' \
              'block "git-remote-url-exposure"' \
              '--sanitized-remotes'; do
    grep -Fq -- "$must" "$G" && ok "guard has: $must" || bad "guard is missing reviewer/remote rule: $must"
  done
  # Phase 1 round 3: read-only git wrapper, raw git denied in the strict
  # fence, exclusive-create record helper, record-overwrite script scan.
  for must in 'if [ "${1:-}" = "--safe-git" ]; then' \
              'SG_ENV=(env -i ' \
              '"GIT_CONFIG_NOSYSTEM=1" "GIT_CONFIG_GLOBAL=/dev/null"' \
              '-c core.fsmonitor=false' \
              'diff|log|show) SG_FORCE=(--no-ext-diff --no-textconv --ignore-submodules=all) ;;' \
              'if [ "${1:-}" = "--create-record" ]; then' \
              '( set -C; exec 4>"$CR_ABS" || exit 65; cat <&3 >&4 || exit 70 )' \
              'block "record-helper-operator"' \
              'check_record_writes "$content"' \
              'block "record-overwrite-risk"'; do
    grep -Fq -- "$must" "$G" && ok "guard has (round 3): $must" || bad "guard is missing round 3 rule: $must"
  done
  # Phase 1 round 6: exact option allowlists, command-aware classification,
  # glob/quote-aware secret detection, git/aws local-write targets.
  for must in 'safe_git_args_ok() {' \
              'safe_git_args_ok "$SG_SUB" "$@" || sg_die' \
              'safe_git_args_ok "${R[$i]}" "${R[@]:$((i+1))}"' \
              '"GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1"' \
              'opts_ok "$SORT_S0" "$SORT_S1" "$SORT_L" "${R[@]:1}"' \
              'opts_ok "$RG_S0" "$RG_S1" "$RG_L" "${R[@]:1}"' \
              'check_command_resolution "$CMD" 0' \
              'check_glob_secrets "$CMD"' \
              'xf_run CMD_DEOB deob "$CMD_LC"' \
              'git) check_git_output_targets ;;' \
              'aws) check_aws_local_targets ;;' \
              'block "outside-repo-write"' \
              'block "record-create-via-helper"'; do
    grep -Fq -- "$must" "$G" && ok "guard has (round 6): $must" || bad "guard is missing round 6 rule: $must"
  done
  for bad_opt in -- '--output' '--pre' '--hostname-bin' '--search-zip' '--compress-program' '--temporary-directory' '--open-files-in-pager' '--ext-diff' '--textconv' '--no-index' '--untracked'; do
    [ "$bad_opt" = "--" ] && continue
    if grep -E '^(SG_DIFF_L|SG_REV_L|SORT_L|RG_L)=|^ *SG_L=' "$G" | grep -Eq -- "[\" ]${bad_opt}[=?\" ]"; then bad "an exact option allowlist contains the forbidden option $bad_opt"; fi
  done
  ok "exact option allowlists checked for forbidden options (--output, --pre, --hostname-bin, --search-zip, --compress-program, --temporary-directory, --open-files-in-pager, --ext-diff, --textconv, --no-index, --untracked)"
  if grep -Eq '^ *\\\$tmpdir\*\|.*\\\$tmp/\*' "$G"; then bad "guard still allows \$TMP/ write targets by spelling"; fi
  # Phase 1 round 7 (finding A): safe-git values and post-"--" words are never
  # skipped unchecked; --format (log/show/diff-tree/shortlog) is attached-only
  # and --unified optional-attached; a de-quoted output-option backstop.
  # The value check and the after-"--" check are distinct lines; each must exist
  # as a whole line (a substring match would let one stand in for the other).
  for must in '      case "$a" in -*) return 1 ;; esac' \
              '      case "$a" in -*) return 1 ;; esac                  # round 7: never unchecked'; do
    grep -Fxq -- "$must" "$G" && ok "guard has (round 7, A, whole line): $must" || bad "guard is missing round 7 rule (A): $must"
  done
  for must in 'case " $SG_L " in *" $k= "*|*" $k? "*|*" $k: "*) ;; *) return 1 ;; esac ;;' \
              'block "safe-git-output"' \
              'if has '"'"'guard-dangerous\.sh[^|;&]*--safe-git'"'"' "$CMD_DEOB" && has "$SG_OUT_RE" "$CMD_DEOB"; then' \
              'block "readonly-bash-fence" "ANSI-C or locale quoting' \
              'block "readonly-bash-fence" "unquoted brace expansion'; do
    grep -Fq -- "$must" "$G" && ok "guard has (round 7, A): $must" || bad "guard is missing round 7 rule (A): $must"
  done
  if grep -E '^SG_DIFF_L=' "$G" | grep -Eq -- ' --unified[=:]'; then bad "SG_DIFF_L lists --unified with a separate value (git 2.54: optional attached only; round 7)"; else ok "SG_DIFF_L lists --unified as optional-attached only (round 7)"; fi
  SG_FMT_BAD="$(awk '/^sg_spec\(\)/{f=1} f && /^    (log|show|diff-tree|shortlog)\)/{s=1} f && s && / --format= /{print; exit} f && /^    (blame|describe)\)/{s=0} /^safe_git_args_ok\(\)/{f=0}' "$G")"
  [ -z "$SG_FMT_BAD" ] && ok "--format is attached-only for log, show, diff-tree and shortlog (round 7)" || bad "--format takes a separate value for log/show/diff-tree/shortlog (git 2.54: attached only; round 7)"
  # Phase 1 round 7 (finding B): C locale and fail-closed tokenizers.
  for must in 'tok_run() {' 'block "tokenizer-failure"' 'xf_run CMD_LC lc "$CMD"' 'tok_run MAIN_SEGS segments "$CMD"' 'tok_run sb_segs split_unquoted "$raw"' 'tok_run uq unquoted "$raw"' 'tok_run cr_segs split_cmd "$1"' 'tok_run gw_out glob_words "$1" allow-empty' 'tok_run mc_toks tokenize "$raw"'; do
    grep -Fq -- "$must" "$G" && ok "guard has (round 7, B): $must" || bad "guard is missing round 7 rule (B): $must"
  done
  N_END="$(grep -c 'END { print "@@TOK_END_R7@@" }' "$G")"
  [ "$N_END" -ge 7 ] && ok "every awk tokenizer prints the end marker ($N_END)" || bad "awk tokenizers without the end marker (found $N_END, need 7: tokenize, unquoted, split_unquoted, segments, glob_words, split_cmd, const_split)"
  if grep -Eq '\$\((tokenize|unquoted|split_unquoted|segments|split_cmd|glob_words|const_split|const_candidates) ' "$G"; then
    bad "a tokenizer is still called through a bare command substitution (must go through tok_run; round 7)"
  else ok "every tokenizer call goes through tok_run (round 7)"; fi
fi
for h in .claude/hooks/*.sh; do
  [ -f "$h" ] || continue
  head -n 100 "$h" | grep -Eq '^export LC_ALL=C$' && ok "$h runs in the C locale (round 7, B)" || bad "$h does not export LC_ALL=C near the top (round 7, B)"
done
# Phase 1 round 7 (findings D and E): documentation accuracy.
if [ -f docs/agents.md ] && grep -Fq '2>&1 | tail' docs/agents.md; then
  bad "docs/agents.md recommends '2>&1 | tail', which the strict fence rejects for code-reviewer and deploy-engineer (round 7, D)"
else ok "docs/agents.md recommends no redirection workaround (round 7, D)"; fi
for f in docs/agents.md .claude/agents/code-reviewer.md .claude/agents/deploy-engineer.md; do
  [ -f "$f" ] || continue
  if grep -Fq 'abbreviated, unknown, output-writing, pager and external-program options are refused.' "$f"; then
    bad "$f keeps the round 6 safe-git claim that finding A disproved (round 7, E)"
  else ok "$f does not repeat the round 6 safe-git over-claim (round 7, E)"; fi
done
if [ -f "$G" ]; then
  if awk '/^strict_segment_ok\(\)/{f=1} f && /^    git\)/{g=1; next} g{print; exit}' "$G" | grep -Eq '^[[:space:]]*#|^[[:space:]]*return 1 ;;'; then
    if awk '/^strict_segment_ok\(\)/{f=1} f && /^    git\)/{g=1; next} g && /return 0/{print "ALLOW"; exit} g && /return 1 ;;/{exit}' "$G" | grep -q ALLOW; then
      bad "strict fence allows raw git (round 3 requires --safe-git)"
    else ok "strict fence denies raw git for code-reviewer and deploy-engineer (round 3)"; fi
  else bad "strict fence git branch not found"; fi
fi
if [ -f .claude/hooks/enforce-ownership.sh ]; then
  grep -q 'deny "record-create-via-helper"' .claude/hooks/enforce-ownership.sh && ok "deploy-engineer Write of a new record is routed to the exclusive-create helper (record-create-via-helper)" || bad "enforce-ownership.sh lacks record-create-via-helper"
fi
# Phase 1 round 3: prompt-level allow entries narrowed (item 5).
if jq empty .claude/settings.json >/dev/null 2>&1; then
  ALLOW="$(jq -r '.permissions.allow // [] | .[]' .claude/settings.json)"
  ASK="$(jq -r '.permissions.ask // [] | .[]' .claude/settings.json)"
  printf '%s\n' "$ALLOW" | grep -Eq '^Bash\(python3? ' && bad "settings allow still has a python entry" || ok "settings allow has no python entry (python3 -m json.tool removed; jq empty)"
  # Phase 13 permission amendment: the sbt and docker allow entries are exactly
  # the guard's FA_ALLOW list (single source of truth, between the
  # forced-ask:begin/end markers in guard-dangerous.sh), and the guard's
  # forced-ask step is present and runs after the per-segment block rules.
  FA_LIST="$(awk '/^# forced-ask:begin/{f=1;next} /^# forced-ask:end/{f=0} f' "$G" 2>/dev/null | sed -e "s/^FA_ALLOW='//" -e "s/'\$//")"
  FA_WANT="$(printf '%s\n' "$FA_LIST" | grep -v '^$' | sed 's/^\(.*\)$/Bash(\1)/' | sort)"
  FA_GOT="$(printf '%s\n' "$ALLOW" | grep -E '^Bash\((sbtn?|docker(-compose)?)([ )]|$)' | sort || true)"
  if [ "$(printf '%s\n' "$FA_WANT" | grep -c .)" -eq 14 ] && [ "$FA_WANT" = "$FA_GOT" ]; then
    ok "settings allow sbt/docker entries equal the guard's FA_ALLOW list exactly (14 forms, no other sbt or docker entry)"
  else
    bad "settings allow sbt/docker entries differ from the guard's FA_ALLOW list (want: $(printf '%s' "$FA_WANT" | tr '\n' ' ')| got: $(printf '%s' "$FA_GOT" | tr '\n' ' '))"
  fi
  printf '%s\n' "$FA_LIST" | grep -q '\*.' && bad "FA_ALLOW has a wildcard that is not a trailing ' *'" || ok "FA_ALLOW wildcards are trailing ' *' only"
  printf '%s\n' "$FA_LIST" | grep -E '\*$' | grep -Evq '^docker (image|buildx imagetools) inspect \*$' && bad "FA_ALLOW has a wildcard entry other than the two read-only docker inspect forms" || ok "FA_ALLOW wildcards are only docker image inspect and docker buildx imagetools inspect"
  for must in 'fa_ask "guard-dangerous.sh [forced-ask-sbt-docker]' 'permissionDecision: "ask"' 'FA_HIT="${FA_HIT:+$FA_HIT, }$name"' 'FA_UNRES=1' 'block "forced-ask-failure"'; do
    grep -Fq -- "$must" "$G" && ok "guard has the Phase 13 forced-ask rule: $must" || bad "guard is missing the Phase 13 forced-ask rule: $must"
  done
  fa_step="$(grep -n '^# 5\. Phase 13 forced ask' "$G" | head -n 1 | cut -d: -f1)"
  fa_loop="$(grep -n '^\$MAIN_SEGS$' "$G" | tail -n 1 | cut -d: -f1)"
  if [ -n "$fa_step" ] && [ -n "$fa_loop" ] && [ "$fa_step" -gt "$fa_loop" ]; then ok "guard forced-ask step runs after the per-segment block rules"
  else bad "guard forced-ask step missing or not after the per-segment block rules"; fi
  printf '%s\n' "$ASK" | grep -Fxq 'Bash(sbt)' && ok "settings ask keeps bare Bash(sbt)" || bad "settings ask lacks Bash(sbt)"
  printf '%s\n' "$ALLOW" | grep -Eq '^Bash\((\./)?scripts/' && bad "settings allow has a scripts/ entry (scripts stay in ask)" || ok "settings allow has no scripts/ entry (scripts stay in ask)"
  printf '%s\n' "$ALLOW" | grep -Eq '^Bash\(terraform validate' && bad "settings allow still has terraform validate" || ok "settings allow has no terraform validate (ask)"
  printf '%s\n' "$ASK" | grep -Fxq 'Bash(terraform validate *)' && ok "settings ask has terraform validate" || bad "settings ask lacks Bash(terraform validate *)"
  # Phase 1 round 9 (MEDIUM 1): no prompt-free allow entry for a shell invocation.
  printf '%s\n' "$ALLOW" | grep -Eq '^Bash\((bash|sh|zsh|dash|ksh)([ :)]|$)' && bad "settings allow has a shell invocation entry (round 9 removed Bash(bash -n *): 'bash -n +n FILE' runs FILE)" || ok "settings allow has no bash/sh/zsh/dash/ksh entry (round 9, MEDIUM 1)"
fi
# Phase 1 round 9: shell invocations parsed for every caller (MEDIUM 1, LOW 2)
# and the ledger value-only rule fail-closed (LOW 4).
if [ -f "$G" ]; then
  for must in 'block "syntax-check-operands"' 'sh_ambiguous() {' 'check_shell_payload "$operand"' 'script_policy "$x" "${SA[@]:$((op_i+1))}"' 'check_shell_invocation'; do
    grep -Fq -- "$must" "$G" && ok "guard has (round 9): $must" || bad "guard is missing round 9 rule: $must"
  done
  grep -Fq '[ "${W[1]:-}" = "-n" ] && return 0' "$G" && bad "guard still returns early on 'bash -n' in check_script_segment (round 9, MEDIUM 1)" || ok "guard has no early return for 'bash -n' (round 9, MEDIUM 1)"
fi
# Environment configuration gate (human authorization 2026-11-27): exactly the
# three approved names, explicit --env only, local/emulator isolation.
if [ -f "$G" ]; then
  [ "$(grep -c '^APPROVED_ENVS=' "$G")" = "1" ] && grep -Fxq 'APPROVED_ENVS="local emulator course"' "$G" && ok "APPROVED_ENVS is exactly 'local emulator course' (2026-11-27 gate)" || bad "APPROVED_ENVS is not exactly \"local emulator course\" (2026-11-27 gate)"
  grep -q '^env_arg_of()' "$G" && bad "guard keeps env_arg_of (positional environment fallback; 2026-11-27 gate)" || ok "guard has no env_arg_of positional fallback (2026-11-27 gate)"
  for must in 'env_arg_parse() {' 'block "environment-argument-ambiguous"' 'check_local_isolation() {' 'block "local-env-real-aws"' 'env_arg_parse "$@"' 'check_local_isolation "scripts/$name"'; do
    grep -Fq -- "$must" "$G" && ok "guard has (2026-11-27 gate): $must" || bad "guard is missing 2026-11-27 gate rule: $must"
  done
  # Repair round (environment-gate review findings 2-6).
  for must in "*'\$'*|*'\`'*|*'*'*|*'?'*|*'['*|*']'*|*'{'*|*'}'*)" "*'\`'*|*'\$('*|*'<('*|*'>('*)" 'li_re() {' 'block "tokenizer-failure" "local/emulator isolation regex error' 'li_url_ok "$val"' '[ "$sw_c" -eq 1 ] && break' '[ "${#W[@]}" -gt 0 ] || [ "${#W_SH[@]}" -gt 0 ] || continue'; do
    grep -Fq -- "$must" "$G" && ok "guard has (gate repair): $must" || bad "guard is missing gate repair rule: $must"
  done
  # Repair 02 (review-02 items 1 and 2).
  [ "$(grep -cF "*\$'\\n'*|*\$'\\r'*)" "$G")" -ge 2 ] && ok "guard treats multi-line commands as ambiguous in script_policy and check_local_isolation (repair 02)" || bad "guard lacks the multi-line checks in script_policy and check_local_isolation (repair 02)"
  grep -Fq 'XARGS_SEEN=1' "$G" && grep -Fq 'if [ "${XARGS_SEEN:-0}" -eq 1 ]; then' "$G" && ok "guard marks xargs-run operator scripts ambiguous (repair 02)" || bad "guard lacks the xargs flag or its script_policy check (repair 02)"
  grep -Fq 'so it cannot fail open' "$G" && bad "guard keeps the 'cannot fail open' claim (gate repair, finding 5)" || ok "no 'cannot fail open' claim in the guard (gate repair, finding 5)"
  [ "$(grep -cE '^ *\[ "\$\{#W\[@\]\}" -gt 0 \] \|\| continue$' "$G")" = "0" ] && ok "no per-segment loop skips a segment that has a shell invocation (gate repair, finding 6)" || bad "a per-segment loop still skips segments with an empty W (gate repair, finding 6)"
  for c in deploy rollback run-pipeline; do
    grep -Fq 'argument-hint: --env <local|emulator|course>' ".claude/commands/$c.md" && ok "command $c uses the --env contract (gate repair)" || bad "command $c lacks the --env <local|emulator|course> contract (gate repair)"
  done
fi
if [ -f .claude/hooks/enforce-ownership.sh ]; then
  grep -Fq 'deny "ledger-normalize-failure"' .claude/hooks/enforce-ownership.sh && ok "ledger value-only rule fails closed (ledger-normalize-failure, round 9)" || bad "enforce-ownership.sh lacks the fail-closed ledger normalization (round 9, LOW 4)"
  grep -Fq "norm() { printf '%s' \"\$1\" | sed -E" .claude/hooks/enforce-ownership.sh && bad "enforce-ownership.sh keeps the unchecked ledger norm() (round 9, LOW 4)" || ok "no unchecked ledger norm() (round 9, LOW 4)"
fi

# ---- Hooks: wiring, existence, executable, syntax, orphans
if jq empty .claude/settings.json >/dev/null 2>&1; then
  REFS="$(jq -r '.hooks // {} | to_entries[] | .value[] | .hooks[] | .command' .claude/settings.json | grep -Eo '\.claude/hooks/[A-Za-z0-9_.-]+' | sort -u)"
  for r in $REFS; do
    if [ -f "$r" ]; then ok "referenced hook exists: $r"; else bad "referenced hook missing: $r"; fi
    if [ -x "$r" ]; then ok "referenced hook executable: $r"; else bad "referenced hook not executable: $r"; fi
  done
  for h in .claude/hooks/*; do
    [ -f "$h" ] || continue
    printf '%s\n' "$REFS" | grep -qx "$h" && ok "hook referenced in settings: $h" || bad "orphan hook (not referenced in settings.json): $h"
  done
  for h in $REQUIRED_HOOKS; do
    printf '%s\n' "$REFS" | grep -qx ".claude/hooks/$h" || bad "required hook not wired: $h"
  done
  wired() { # event matcher-regex hook
    jq -e --arg e "$1" --arg m "$2" --arg h "$3" '
      (.hooks[$e] // []) | map(select(((.matcher // "") | test($m)) and (.hooks | map(.command) | any(contains($h))))) | length > 0' .claude/settings.json >/dev/null 2>&1
  }
  wired PreToolUse 'Bash' guard-dangerous.sh && ok "floor: PreToolUse Bash -> guard-dangerous.sh" || bad "floor: guard not wired on PreToolUse Bash"
  wired PreToolUse 'Read' guard-dangerous.sh && ok "floor: PreToolUse Read|Grep|Glob -> guard-dangerous.sh (secret paths)" || bad "secret-path guard not wired on Read"
  wired PreToolUse 'mcp__aws-api' guard-dangerous.sh && ok "PreToolUse mcp__aws-api -> guard-dangerous.sh" || bad "guard not wired on mcp__aws-api"
  wired PreToolUse 'Write' enforce-ownership.sh && wired PreToolUse 'Edit' enforce-ownership.sh && ok "PreToolUse Write|Edit -> enforce-ownership.sh" || bad "ownership fence not wired"
  wired PostToolUse 'Write' format-scala.sh && wired PostToolUse 'Edit' format-scala.sh && ok "floor: PostToolUse Write|Edit -> format-scala.sh" || bad "floor: formatter not wired"
  wired PostToolUse 'Write' validate-agent-files.sh && ok "PostToolUse Write|Edit -> validate-agent-files.sh" || bad "validator not wired"
  # Round 6 (finding 14): the PostToolUse hooks also cover MultiEdit and NotebookEdit.
  for tl in MultiEdit NotebookEdit; do
    wired PostToolUse "^(.*\\|)?$tl(\\|.*)?\$" format-scala.sh && wired PostToolUse "^(.*\\|)?$tl(\\|.*)?\$" validate-agent-files.sh \
      && ok "PostToolUse $tl -> format-scala.sh and validate-agent-files.sh (round 6)" || bad "PostToolUse formatter/validator not wired for $tl"
  done
  wired Stop '' verify-tests-ran.sh && ok "floor: Stop -> verify-tests-ran.sh" || bad "floor: Stop test gate not wired"
  wired SubagentStop '' verify-tests-ran.sh && ok "floor: SubagentStop -> verify-tests-ran.sh" || bad "floor: SubagentStop test gate not wired"
  DENY="$(jq -r '.permissions.deny // [] | .[]' .claude/settings.json)"
  for must in 'Bash(terraform apply' 'Bash(terraform destroy' 'Bash(git push --force' 'Bash(git push -f' 'Bash(git push --force-with-lease' 'Read(./.env)' 'Read(./.env.*)' 'Bash(aws s3 rb' 'Bash(aws s3 rm' 'Bash(aws * delete-*)'; do
    printf '%s\n' "$DENY" | grep -Fq -- "$must" && ok "deny rule present: $must" || bad "deny rule missing: $must"
  done
fi
for h in .claude/hooks/*.sh; do
  [ -f "$h" ] || continue
  if bash -n "$h" 2>/dev/null; then ok "bash -n $h"; else bad "bash -n failed: $h"; fi
  if command -v shellcheck >/dev/null 2>&1; then
    shellcheck -S error "$h" >/dev/null 2>&1 && ok "shellcheck (errors) $h" || bad "shellcheck errors: $h"
  fi
done
command -v shellcheck >/dev/null 2>&1 || note "shellcheck not installed; skipped"

# ---- Commands
for c in $REQUIRED_COMMANDS; do
  [ -f ".claude/commands/$c.md" ] && ok "command present: /$c" || bad "command missing: .claude/commands/$c.md"
done
for c in .claude/commands/*.md; do
  [ -f "$c" ] || continue
  refs="$(grep -Eo '`[a-z]+(-[a-z]+)*-(engineer|reviewer|responder|updater)`' "$c" | tr -d '`' | sort -u)"
  [ -n "$refs" ] || bad "$c names no responsible agent"
  for r in $refs; do
    [ -f ".claude/agents/$r.md" ] && ok "$c -> $r exists" || bad "$c references missing agent $r"
  done
  grep -qi 'gate' "$c" && ok "$c states gates" || bad "$c does not state gates"
done

# ---- MCP: no inline credentials
if jq empty .mcp.json >/dev/null 2>&1; then
  if jq -r '.. | strings' .mcp.json | grep -Eq '(ghp_|gho_|github_pat_|AKIA[0-9A-Z]{12}|ASIA[0-9A-Z]{12}|-----BEGIN|xox[bp]-)'; then
    bad ".mcp.json contains what looks like an inline credential"
  else ok ".mcp.json has no inline credential patterns"; fi
  INLINE="$(jq -r '.mcpServers // {} | to_entries[] | .key as $s | (.value.env // {}) | to_entries[] | select((.key | test("TOKEN|SECRET|PASSWORD|KEY"; "i")) and ((.value | startswith("${")) | not)) | "\($s).\(.key)"' .mcp.json)"
  [ -z "$INLINE" ] && ok ".mcp.json secret-like env vars use \${VAR} placeholders" || bad "inline secret-like env values: $INLINE"
  # Decision 10: no floating @latest unless the server's pin is recorded as
  # PENDING VERIFICATION in docs/agents.md section 9 (then NOTE, never PASS).
  for srv in $(jq -r '.mcpServers // {} | keys[]' .mcp.json); do
    # Floating = a "@latest" package spec, or a docker image reference with no
    # tag or digest (implicitly :latest).
    if jq -e --arg s "$srv" '.mcpServers[$s] | (.args // [] | map(strings)) as $a |
         ($a | any(test("@latest$"))) or
         ((.command // "") == "docker" and ($a | any(test("^[a-z0-9.-]+(/[a-z0-9._-]+)+$") and (test("[:@]") | not))))' .mcp.json >/dev/null 2>&1; then
      if awk '/^## 9\./{f=1;next} /^## /{f=0} f' docs/agents.md 2>/dev/null | grep -E "^\| \`$srv\` \|" | grep -q 'PENDING VERIFICATION'; then
        note ".mcp.json server '$srv' still floats (@latest or untagged image); its pin is PENDING VERIFICATION in docs/agents.md section 9 (not a pass)"
      else
        bad ".mcp.json server '$srv' floats (@latest or untagged image) without a PENDING VERIFICATION pin record in docs/agents.md section 9"
      fi
    else
      ok ".mcp.json server '$srv' is pinned (no @latest, image tagged)"
    fi
  done
fi
# Decision 10: the human approves each MCP server's first launch.
for sf in .claude/settings.json; do
  if jq -e '(.enableAllProjectMcpServers == true) or (.enabledMcpjsonServers // [] | length > 0)' "$sf" >/dev/null 2>&1; then
    bad "$sf auto-enables project MCP servers (first launch must be human-approved)"
  else ok "$sf does not auto-enable project MCP servers"; fi
done

# ---- CLAUDE.md import
if [ -f CLAUDE.md ]; then
  if awk '/^```/{f=!f; next} !f && /^@docs\/agents\.md[[:space:]]*$/{found=1} END{exit !found}' CLAUDE.md; then ok "CLAUDE.md imports @docs/agents.md outside code fences"
  else bad "CLAUDE.md does not import @docs/agents.md"; fi
else
  bad "CLAUDE.md missing"
fi

if [ "$MODE" = "hook" ]; then
  if [ "$FAILS" -gt 0 ]; then
    printf '%s: %d control-plane check(s) failed after editing %s:%s\n' "$PROG" "$FAILS" "$FILE" "$(printf '%s\n' "$REPORT" | grep '^FAIL')" >&2
    exit 2
  fi
  exit 0
fi
printf '%s\n' "$REPORT" | sed '/^$/d'
printf 'SUMMARY: %d failure(s)\n' "$FAILS"
[ "$FAILS" -eq 0 ]
