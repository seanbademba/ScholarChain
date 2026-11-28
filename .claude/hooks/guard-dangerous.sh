#!/usr/bin/env bash
# guard-dangerous.sh - ScholarChain PreToolUse dangerous-command guard.
#
# Wiring (.claude/settings.json, PreToolUse):
#   matcher "Bash"              -> command policy (all rules below)
#   matcher "mcp__aws-api__.*"  -> AWS policy applied to MCP call_aws input
#   matcher "Read|Grep|Glob"    -> secret-path denial for built-in read tools
# Standalone: guard-dangerous.sh < synthetic-PreToolUse.json   (exit 0 allow, 2 block)
#             guard-dangerous.sh --sanitized-remotes            (decision 11; see below)
#             guard-dangerous.sh --safe-git [-C dir] <sub> ...  (round 3; read-only git
#                                                                with repo-config programs
#                                                                neutralized; see below)
#             guard-dangerous.sh --create-record <reports/releases|deployments/...>
#                                --from <scratch file>           (round 3; noclobber
#                                                                exclusive-create record
#                                                                create; syscall-level
#                                                                O_EXCL unverified)
#
# This is executable policy, not a suggestion. Permission deny rules in
# settings.json are the first layer; this hook is the bypass-resistant layer
# (sh -c, absolute paths, git -C, quoting, wrapper scripts).
#
# Identity: "agent_type" in stdin = subagent name; absent = main session.
# Errors are actionable: rule id, what was blocked, why, and the owning gate.
# Bash 3.2 compatible. Requires jq (fails closed without it).

PROG="guard-dangerous.sh"

# Round 7 (finding B): every awk, sed, grep and tr step runs byte-wise in the C
# locale, whatever locale the session has. In a UTF-8 locale the system awk
# aborted on multibyte input ("towc: multibyte conversion failure") and tr/sed
# failed on invalid bytes, so tokenizers could return nothing and checks could
# see a truncated command. In the C locale every byte is an ordinary character:
# parsing is deterministic and cannot fail on encoding. The tokenizers are also
# checked for exit status, an end marker and empty output (tok_run, below).
export LC_ALL=C
unset LANGUAGE

HOOK_DIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd -P)"
OWNERSHIP="$HOOK_DIR/enforce-ownership.sh"

# Environments in which deploy-engineer / experiment-engineer may run approved
# cloud scripts. Names approved by the human architect on 2026-11-27
# (docs/agent-runs/phase-12/environment-authorization.md, Part 1):
#   local    - local development and testing;
#   emulator - isolated AWS Emulator testing (extra-credit workstream);
#   course   - real AWS course infrastructure in us-east-1.
# The environment is taken ONLY from an explicit --env <env> / --env=<env>
# argument (env_arg_parse). Approval of a name does NOT authorize deployment,
# AWS writes, Terraform apply, inference, provisioning or spending: scripts stay
# in the settings.json "ask" list and every other rule below still applies.
# 'persistent' (a Phase 12 Terraform state name) is NOT approved. Any change to
# this list needs a human-ratified factory-engineer amendment. Effective only
# after human ratification and a session restart.
APPROVED_ENVS="local emulator course"
XARGS_SEEN=0 # set by set_words when it unwraps xargs (repair 02)

# lc: ASCII lowercase, then (round 7) fold the code points that the
# case-insensitive APFS volume folds onto ASCII names, so that a path spelled
# with them is checked as the file it opens: KELVIN SIGN -> k, LONG S -> s,
# SHARP S and CAPITAL SHARP S -> ss, ligatures U+FB00-FB06 -> ff fi fl ffi ffl
# st st. Observed on this machine's APFS volume (round 7 fold survey: e.g.
# docs/agent<LONG S>.md opens docs/agents.md, ~/.aw<LONG S>/x opens ~/.aws/x).
# The list is the complete set of candidates that folded in that survey;
# completeness for every Unicode code point is UNVERIFIED, so writes to any
# path with a non-ASCII byte are denied outright by enforce-ownership.sh.
FOLD_SED=$'s/\xe2\x84\xaa/k/g; s/\xc5\xbf/s/g; s/\xc3\x9f/ss/g; s/\xe1\xba\x9e/ss/g; s/\xef\xac\x80/ff/g; s/\xef\xac\x81/fi/g; s/\xef\xac\x82/fl/g; s/\xef\xac\x83/ffi/g; s/\xef\xac\x84/ffl/g; s/\xef\xac\x85/st/g; s/\xef\xac\x86/st/g'
lc() {
  case "$1" in
    *[![:ascii:]]*) printf '%s' "$1" | tr '[:upper:]' '[:lower:]' | sed -e "$FOLD_SED" ;;
    *) printf '%s' "$1" | tr '[:upper:]' '[:lower:]' ;;
  esac
}
# lc_ok <input> <output> (round 8, LOW 2): 0 when <output> is a plausible
# result of lc <input>. ASCII input: the same length (tr maps byte to byte;
# the command substitution strips only trailing newlines, which are removed
# from the input first). Non-ASCII input: non-empty when the input is
# non-empty (the folds shorten text but never empty it). Catches a tr/sed
# that exits 0 but prints nothing or a truncated result.
lc_ok() {
  local t="$1"
  while [ "${t%$'\n'}" != "$t" ]; do t="${t%$'\n'}"; done
  case "$t" in
    *[![:ascii:]]*) [ -n "$2" ] ;;
    *) [ "${#2}" -eq "${#t}" ] ;;
  esac
}

# ---------------------------------------------------------------- patterns
# .env, .env.*, .envrc; key/cert stores; ssh/aws/gnupg dirs; secret dirs;
# terraform state; credential files.
SECRET_PATH_RE='(^|[^a-z0-9_.-])\.env(rc)?($|[^a-z0-9_-])|[a-z0-9_-]\.(pem|key|p12|pfx|jks|keystore|ppk)($|[^a-z0-9_])|id_(rsa|dsa|ecdsa|ed25519)|(^|[^a-z0-9_-])\.(aws|ssh|gnupg)($|[/[:space:]"'"'"'])|(^|[[:space:]"'"'"'/=])\.?secrets?/|\.tfstate|credentials\.(json|csv)|\.git-credentials|(^|[^a-z0-9_-])\.netrc|\.pgpass|\.docker/config\.json|service-account[a-z0-9_-]*\.json'

# --------------------------------------------------- sanitized remote listing
# Phase 1 decision 11: subagents may see remote names (bare `git remote`), never
# raw URLs. `guard-dangerous.sh --sanitized-remotes` prints, per remote, only a
# URL REBUILT from strictly validated parts (scheme, host[:port], path). It never
# prints a raw config value: anything that fails validation prints a fixed
# REDACTED marker. Userinfo, query and fragment are always dropped; any '@'
# outside the authority, any '%', or a token-like host/path segment redacts the
# whole URL (fail closed). Read-only: runs `git config --get-all` only.
sanitize_url() { # $1 raw url; prints sanitized url, or returns 1 printing nothing
  local u="$1" scheme auth rest host path seg
  local re_url='^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)(.*)$'
  local re_host='^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+(:[0-9]{1,5})?$'
  local re_path='^(/[A-Za-z0-9._~-]+)*/?$'
  local re_scp='^([A-Za-z0-9._-]+@)?([A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+):([A-Za-z0-9._~-]+(/[A-Za-z0-9._~-]+)*/?)$'
  local re_tok='^(gh[pousr]_|github_pat_|glpat-|x-access-token|x-oauth|oauth2|akia|asia)'
  case "$u" in ""|*[[:space:]]*|*[[:cntrl:]]*|*%*) return 1 ;; esac
  if [[ "$u" =~ $re_url ]]; then
    scheme="$(printf '%s' "${BASH_REMATCH[1]}" | tr '[:upper:]' '[:lower:]')"
    auth="${BASH_REMATCH[2]}"; rest="${BASH_REMATCH[3]}"
    case "$scheme" in https|http|ssh|git) ;; *) return 1 ;; esac
    case "$rest" in *@*) return 1 ;; esac
    host="${auth##*@}"
    [[ "$host" =~ $re_host ]] || return 1
    path="${rest%%[?#]*}"
    [[ "$path" =~ $re_path ]] || return 1
  elif [[ "$u" =~ $re_scp ]]; then
    scheme=""; host="${BASH_REMATCH[2]}"; path="${BASH_REMATCH[4]}"
  else
    return 1
  fi
  for seg in $(printf '%s' "$host/$path" | tr '/.:' '   ' | tr '[:upper:]' '[:lower:]'); do
    [[ "$seg" =~ $re_tok ]] && return 1
    [ "${#seg}" -ge 32 ] && return 1
  done
  if [ -n "$scheme" ]; then printf '%s://%s%s\n' "$scheme" "$host" "$path"
  else printf '%s:%s\n' "$host" "$path"; fi
}

if [ "${1:-}" = "--sanitized-remotes" ]; then
  [ "$#" -eq 1 ] || { echo "usage: $PROG --sanitized-remotes" >&2; exit 64; }
  remotes="$(git remote 2>/dev/null)" || { echo "not a git repository (no remotes listed)"; exit 1; }
  set -f  # remote names are data; never glob-expand them
  for r in $remotes; do
    case "$r" in *[!A-Za-z0-9._-]*) printf '%s\t%s\n' "[REDACTED remote name]" "[REDACTED: not sanitizable]"; continue ;; esac
    for kind in url pushurl; do
      vals="$(git config --get-all "remote.$r.$kind" 2>/dev/null)" || continue
      while IFS= read -r v; do
        [ -n "$v" ] || continue
        s="$(sanitize_url "$v")" || s=""
        if [ -n "$s" ]; then printf '%s\t%s\t%s\n' "$r" "$kind" "$s"
        else printf '%s\t%s\t%s\n' "$r" "$kind" "[REDACTED: URL could not be sanitized]"; fi
      done <<EOF
$vals
EOF
    done
  done
  exit 0
fi

# ------------------------------------------------ read-only git wrapper (round 3)
# code-reviewer and deploy-engineer run git ONLY through
#   guard-dangerous.sh --safe-git [-C <dir>] <allowlisted-subcommand> [args]
# (their raw `git` is denied by the strict fence). A repository's own config
# (.git/config, config.worktree, include.path/includeIf files) can make
# "read-only" git run programs: core.pager and pager.<cmd>; diff.external;
# diff.<driver>.command and .textconv (selected by .gitattributes);
# filter.<driver>.clean/smudge/process (status/diff re-hash modified files);
# core.fsmonitor; gpg.program, gpg.<format>.program (log --show-signature,
# log.showSignature, %G? formats); core.hooksPath and .git/hooks (the
# post-index-change hook fires when status refreshes the index); and, only when
# a transport runs (for example a partial-clone lazy fetch), core.sshCommand,
# credential.helper and remote.<name>.uploadpack. Aliases cannot shadow the
# allowlisted builtins. Agents cannot edit .git/config (NOWRITER), but the
# wrapper does not assume the file is safe:
#   - git runs under `env -i` (no inherited GIT_*, PAGER, GIT_EXTERNAL_DIFF,
#     GIT_SSH*, askpass or trace variables) with system and global config
#     disabled, HOME/XDG_CONFIG_HOME=/dev/null, GIT_OPTIONAL_LOCKS=0 (no index
#     refresh write, so no post-index-change hook), GIT_NO_LAZY_FETCH=1 and
#     GIT_NO_REPLACE_OBJECTS=1;
#   - --no-pager plus command-line -c overrides (highest precedence, inherited
#     by child git processes) neutralize every key above, and every
#     diff/filter/merge driver program key found in the repository's config
#     is overridden to empty (a driver name outside [A-Za-z0-9._-] fails closed);
#   - --no-ext-diff --no-textconv (diff/log/show/diff-tree), --no-textconv
#     (blame/grep) and --ignore-submodules=all (status/diff/log/show) are forced;
#   - round 6 (code-reviewer finding 1): every option is checked against an
#     EXACT per-subcommand allowlist (safe_git_args_ok below). Anything not on
#     the list is refused, so abbreviated long options (git accepts unambiguous
#     prefixes: `grep --open=PROG` is --open-files-in-pager and runs PROG) and
#     unknown options fail closed. As defence in depth the wrapper also exports
#     GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1 (git 2.54 then refuses `--open=`
#     itself), but the allowlist does not rely on it.
# Canary-fixture evidence: factory-engineer Phase 1 round 3 and round 6 reports.
SAFE_GIT_SUBS="status diff log show blame ls-files ls-tree rev-parse grep shortlog describe cat-file merge-base name-rev rev-list diff-tree remote"
# sg_spec <sub>: exact option allowlist for one subcommand (round 6). Sets
#   SG_S0  short flags without a value (may be grouped, e.g. -sb)
#   SG_S1  short flags that take a value (attached -n5, or the next word)
#   SG_S2  short flags with an optional ATTACHED value only (-M, -M50%, -uno)
#   SG_L   long options, matched exactly: "--x" no value; "--x=" required
#          value, attached or as the next word; "--x?" optional value,
#          attached only; "--x:" (round 7) required value, ATTACHED ONLY
#          (--x=VALUE; the bare word --x is refused)
#   SG_N   1 = a bare count -<digits> is accepted
# Round 7 (finding A): arity follows the installed git (2.54.0), measured in a
# scratch repository by r7/realbin-git-r7.sh: git consumes the next word only
# for the "=" options and SG_S1 letters below; --format (log, show,
# diff-tree, shortlog) is attached-only ("--format" alone is "unrecognized
# argument"), and --unified/-U is optional-attached (diff, log, show,
# diff-tree): "--unified '--output=F'" and "--format '--output=F'" made raw git
# create F. safe_git_args_ok no longer depends on arity being right: it never
# skips a word. A separate value word that begins with '-' is refused (use the
# attached form, e.g. --grep=-x or -e-x), and after "--" every word that
# begins with '-' is refused too, so a word git could read as an option is
# always either an allowlisted option or refused.
# Deliberately absent everywhere: --output, --ext-diff, --textconv, --filters,
# -O/--open-files-in-pager, -f/--file, --contents, -S <revs-file> (blame),
# --no-index, --untracked, --dirty/--broken, --show-signature, --notes,
# --stdin, every submodule option, and every abbreviation.
SG_DIFF_L="--patch --no-patch --raw --stat? --numstat --shortstat --summary --name-only --name-status --compact-summary --no-color --color? --no-renames --find-renames? --find-copies? --ignore-all-space --ignore-space-change --ignore-space-at-eol --ignore-blank-lines --minimal --patience --histogram --full-index --abbrev? --check --exit-code --quiet --text --unified? --diff-filter= --relative? --word-diff? --color-words? --dirstat? --no-ext-diff --no-textconv"
SG_REV_L="--max-count= --skip= --all --branches? --tags? --remotes? --reverse --since= --until= --after= --before= --author= --committer= --grep= --all-match --invert-grep --regexp-ignore-case --extended-regexp --fixed-strings --perl-regexp --first-parent --no-merges --merges --left-right --cherry-pick --cherry-mark --boundary --topo-order --date-order --author-date-order --abbrev-commit --no-abbrev-commit --full-history --ancestry-path? --simplify-by-decoration"
sg_spec() { # $1 subcommand; 1 = not an allowlisted subcommand
  SG_S0=""; SG_S1=""; SG_S2=""; SG_L=""; SG_N=0
  case "$1" in
    status)     SG_S0="sbvz"; SG_S2="u"
                SG_L="--short --branch --porcelain? --long --verbose --untracked-files? --ignored? --ahead-behind --no-ahead-behind --renames --no-renames --find-renames? --show-stash --null" ;;
    diff)       SG_S0="psuRwbzaW"; SG_S2="MCBU"; SG_L="$SG_DIFF_L --cached --staged --merge-base" ;;
    log)        SG_S0="psuRwbzaWimc"; SG_S1="nSGL"; SG_S2="MCBU"; SG_N=1
                SG_L="$SG_DIFF_L $SG_REV_L --oneline --graph --decorate? --no-decorate --follow --format: --pretty? --date= --source --pickaxe-all --pickaxe-regex --cc" ;;
    show)       SG_S0="psuRwbzaWmc"; SG_S2="MCBU"
                SG_L="$SG_DIFF_L --oneline --format: --pretty? --date= --abbrev-commit --no-abbrev-commit --decorate? --no-decorate --first-parent --cc" ;;
    diff-tree)  SG_S0="psuRwbzaWrtmcv"; SG_S2="MCBU"
                SG_L="$SG_DIFF_L --root --no-commit-id --cc --pretty? --format: --oneline --abbrev-commit --first-parent" ;;
    blame)      SG_S0="ltsewpfncb"; SG_S1="L"; SG_S2="MC"
                SG_L="--porcelain --line-porcelain --root --show-name --show-number --show-email --abbrev? --date= --incremental" ;;
    ls-files)   SG_S0="cdmoisuktvfz"; SG_S1="x"
                SG_L="--cached --deleted --modified --others --ignored --stage --unmerged --killed --directory --no-empty-directory --eol --deduplicate --full-name --error-unmatch --exclude-standard --exclude= --with-tree= --abbrev? --debug --sparse --format= --resolve-undo" ;;
    ls-tree)    SG_S0="drtlz"; SG_L="--long --name-only --name-status --object-only --full-name --full-tree --abbrev? --format=" ;;
    rev-parse)  SG_S0="q"
                SG_L="--show-toplevel --show-prefix --show-cdup --git-dir --absolute-git-dir --git-common-dir --is-inside-work-tree --is-inside-git-dir --is-bare-repository --is-shallow-repository --show-object-format? --verify --quiet --short? --abbrev-ref? --symbolic --symbolic-full-name --all --branches? --tags? --remotes?" ;;
    grep)       SG_S0="niIwvlLchHEGFPoqzpWar"; SG_S1="eABCm"; SG_N=1
                SG_L="--line-number --ignore-case --word-regexp --invert-match --files-with-matches --name-only --files-without-match --count --full-name --extended-regexp --basic-regexp --fixed-strings --perl-regexp --only-matching --quiet --null --heading --break --column --show-function --function-context --and --or --not --all-match --cached --max-depth= --max-count= --context= --after-context= --before-context= --text --no-color --color? --recursive --no-recursive --threads= --exclude-standard" ;;
    shortlog)   SG_S0="snec"; SG_S2="w"
                SG_L="--summary --numbered --email --committer --format: --group= --all --since= --until= --no-merges --first-parent --branches? --tags?" ;;
    describe)   SG_L="--tags --all --always --long --abbrev? --exact-match --contains --first-parent --candidates= --match= --exclude=" ;;
    cat-file)   SG_S0="tsep" ;;
    merge-base) SG_S0="a"; SG_L="--is-ancestor --all --octopus --independent --fork-point" ;;
    name-rev)   SG_L="--name-only --tags --always --no-undefined --refs= --exclude= --all" ;;
    rev-list)   SG_S1="n"; SG_N=1; SG_L="$SG_REV_L --count --oneline --parents --children" ;;
    remote)     ;;
    *) return 1 ;;
  esac
  return 0
}
safe_git_args_ok() { # $1 subcommand, then its arguments; 0 = every argument is allowlisted
  local sub="$1" a k rest c want=0 dd=0
  shift
  sg_spec "$sub" || return 1
  if [ "$sub" = "remote" ] && [ "$#" -gt 0 ]; then return 1; fi
  for a in "$@"; do
    case "$a" in *[[:cntrl:]]*) return 1 ;; esac
    if [ "$want" -eq 1 ]; then
      # Round 7 (finding A): the separate value of a required-value option is
      # checked, never skipped. A value word git could read as an option
      # (anything beginning with '-', including '-' and '--') is refused.
      want=0
      case "$a" in -*) return 1 ;; esac
      continue
    fi
    if [ "$dd" -eq 1 ]; then                             # after --: pathspecs
      case "$a" in -*) return 1 ;; esac                  # round 7: never unchecked
      continue
    fi
    case "$a" in
      --) dd=1 ;;
      -) return 1 ;;
      --*=*) k="${a%%=*}"
             case " $SG_L " in *" $k= "*|*" $k? "*|*" $k: "*) ;; *) return 1 ;; esac ;;
      --*) case " $SG_L " in
             *" $a "*|*" $a? "*) ;;
             *" $a= "*) want=1 ;;
             *) return 1 ;;   # includes "--x:" given without its attached value
           esac ;;
      -[0-9]*) [ "$SG_N" -eq 1 ] || return 1
               case "${a#-}" in *[!0-9]*) return 1 ;; esac ;;
      -?*) rest="${a#-}"
           while [ -n "$rest" ]; do
             c="${rest%"${rest#?}"}"; rest="${rest#?}"
             case "$c" in [A-Za-z]) ;; *) return 1 ;; esac
             case "$SG_S0" in *"$c"*) continue ;; esac
             case "$SG_S2" in *"$c"*) rest=""; break ;; esac
             case "$SG_S1" in *"$c"*) [ -z "$rest" ] && want=1; rest=""; break ;; esac
             return 1
           done ;;
      *) ;;   # revision or path
    esac
  done
  [ "$want" -eq 0 ]
}

if [ "${1:-}" = "--safe-git" ]; then
  shift
  sg_die() {
    printf 'BLOCKED by %s [safe-git]\nWhat: %s\nWhy: %s\nOwner/gate: %s\n' "$PROG" "$1" \
      "the read-only git wrapper accepts only [-C dir], an allowlisted subcommand ($SAFE_GIT_SUBS; remote only bare) and that subcommand's exact allowlisted options (round 6): abbreviated, unknown, output-writing, pager, external-program and submodule options are refused; a separate option value, or a word after --, that begins with '-' is refused, and attached-only options (--format, --unified) take their value only as --x=VALUE (round 7)" \
      "Use an allowed form; anything else goes to the orchestrator" >&2
    exit 64
  }
  SG_PRE=()
  if [ "${1:-}" = "-C" ]; then
    [ "$#" -ge 3 ] || sg_die "-C without a directory and a subcommand"
    SG_PRE=(-C "$2"); shift 2
  fi
  SG_SUB="${1:-}"
  [ -n "$SG_SUB" ] || sg_die "no subcommand"
  shift
  case " $SAFE_GIT_SUBS " in *" $SG_SUB "*) ;; *) sg_die "git $SG_SUB is not an allowlisted read-only subcommand" ;; esac
  if [ "$SG_SUB" = "remote" ] && [ "$#" -gt 0 ]; then sg_die "git remote with arguments (only bare 'git remote', names only, decision 11)"; fi
  safe_git_args_ok "$SG_SUB" "$@" || sg_die "git $SG_SUB $* (an option is not on the exact allowlist for git $SG_SUB)"
  SG_GIT="$(command -v git 2>/dev/null)"
  case "$SG_GIT" in /*) ;; *) sg_die "git is not available as an absolute path" ;; esac
  SG_ENV=(env -i "PATH=/usr/bin:/bin:/usr/sbin:/sbin" "HOME=/dev/null" "XDG_CONFIG_HOME=/dev/null"
    "GIT_CONFIG_NOSYSTEM=1" "GIT_CONFIG_GLOBAL=/dev/null" "GIT_PAGER=cat" "PAGER=cat"
    "GIT_OPTIONAL_LOCKS=0" "GIT_TERMINAL_PROMPT=0" "GIT_NO_LAZY_FETCH=1" "GIT_NO_REPLACE_OBJECTS=1"
    "GIT_ATTR_NOSYSTEM=1" "GIT_EDITOR=false" "GIT_SEQUENCE_EDITOR=false" "GIT_ASKPASS=false"
    "SSH_ASKPASS=false" "LC_ALL=C" "GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1")
  SG_CFG=(-c core.pager=cat -c "pager.$SG_SUB=false" -c core.fsmonitor=false
    -c core.hooksPath=/dev/null -c core.attributesFile=/dev/null -c core.untrackedCache=false
    -c diff.external= -c log.showSignature=false -c gpg.program=false
    -c gpg.openpgp.program=false -c gpg.ssh.program=false -c gpg.x509.program=false
    -c protocol.allow=never -c core.sshCommand=false -c core.askPass=false
    -c credential.helper= -c submodule.recurse=false -c diff.ignoreSubmodules=all
    -c status.submoduleSummary=false -c gc.auto=0 -c maintenance.auto=false)
  SG_KEYS="$("${SG_ENV[@]}" "$SG_GIT" "${SG_PRE[@]}" --no-pager config --name-only --get-regexp '^(diff|filter|merge)\..+\.(command|textconv|clean|smudge|process|driver)$' 2>/dev/null)"
  while IFS= read -r sg_k; do
    [ -n "$sg_k" ] || continue
    case "$sg_k" in *[!A-Za-z0-9._-]*) sg_die "repository config defines a diff/filter/merge driver whose name cannot be safely overridden (fail closed)" ;; esac
    SG_CFG[${#SG_CFG[@]}]="-c"; SG_CFG[${#SG_CFG[@]}]="$sg_k="
    case "$sg_k" in
      filter.*) sg_d="${sg_k#filter.}"; sg_d="${sg_d%.*}"
        SG_CFG[${#SG_CFG[@]}]="-c"; SG_CFG[${#SG_CFG[@]}]="filter.$sg_d.required=false" ;;
    esac
  done <<EOF
$SG_KEYS
EOF
  SG_FORCE=()
  case "$SG_SUB" in
    diff|log|show) SG_FORCE=(--no-ext-diff --no-textconv --ignore-submodules=all) ;;
    diff-tree) SG_FORCE=(--no-ext-diff --no-textconv) ;;
    blame|grep) SG_FORCE=(--no-textconv) ;;
    status) SG_FORCE=(--ignore-submodules=all) ;;
  esac
  exec "${SG_ENV[@]}" "$SG_GIT" "${SG_PRE[@]}" --no-pager "${SG_CFG[@]}" "$SG_SUB" "${SG_FORCE[@]}" "$@"
fi

# ----------------------------- exclusive-create record create helper (round 3)
# Exclusive-create: behaviourally tested under race fixtures; syscall-level
# O_EXCL unverified.
# deploy-engineer creates reports/releases/** and reports/deployments/** records
# ONLY through
#   guard-dangerous.sh --create-record <reports/releases|deployments/...> --from <scratch file>
# The Write tool cannot create atomically (the ownership hook's existence test and
# the write are separate steps), so enforce-ownership.sh denies deploy-engineer's
# Write to those prefixes and points here. This helper:
#   - takes the destination relative to the repository that contains this hook
#     (never the caller's directory or environment), exact lowercase prefix,
#     characters [A-Za-z0-9._/-], no empty, ".", ".." or hidden components;
#   - takes the content from a regular, non-symlink file under a scratch root
#     (/tmp, /private/tmp, /var/folders, /private/var/folders or $TMPDIR),
#     outside the repository, not secret-like, 1 byte to 1 MiB; it opens the
#     source once and refuses if the opened file is not the checked file;
#   - creates parent directories one component at a time, refusing symlinks;
#   - creates the record with bash noclobber (set -C), which is expected to open
#     a new file with O_CREAT|O_EXCL (not traced at syscall level; UNVERIFIED;
#     behaviourally exclusive in the race fixtures): if the path exists (including as a dangling or live
#     symlink), or is created concurrently, the create fails and nothing is
#     overwritten; the record is then made read-only (0444);
#   - never uses >|, >> or any overwrite; prints the path, size and sha256.
# Exit codes: 0 created; 64 usage; 65 refused (nothing written); 70 partial write
# (the new record exists but is incomplete: the human architect decides).
if [ "${1:-}" = "--create-record" ]; then
  cr_die() { # $1 rule, $2 what, $3 why, [$4 exit code]
    printf 'BLOCKED by %s [%s]\nWhat: %s\nWhy: %s\nOwner/gate: %s\n' "$PROG" "$1" "$2" "$3" \
      "deploy-engineer creates each record once, as a new file; corrections are new, separately named records; the human architect handles anything else" >&2
    exit "${4:-65}"
  }
  [ "$#" -eq 4 ] && [ "$3" = "--from" ] || cr_die "create-record-usage" "$*" "usage:$PROG --create-record <reports/releases/...|reports/deployments/...> --from <absolute scratch file>" 64
  CR_DEST="$2"; CR_SRC="$4"
  CR_PROJ="$(cd "$HOOK_DIR/../.." 2>/dev/null && pwd -P)" || cr_die "create-record-path" "$CR_DEST" "cannot locate the repository root from the hook directory"
  case "$CR_DEST" in reports/releases/?*|reports/deployments/?*) ;; *)
    cr_die "create-record-path" "$CR_DEST" "records are created only under reports/releases/ or reports/deployments/ (repository-relative, lowercase)" ;; esac
  case "$CR_DEST" in *[!A-Za-z0-9._/-]*|*//*|*/) cr_die "create-record-path" "$CR_DEST" "record paths use only [A-Za-z0-9._/-], with no empty components" ;; esac
  case "/$CR_DEST" in */.*) cr_die "create-record-path" "$CR_DEST" "record paths have no '.', '..' or hidden components" ;; esac
  [ "${#CR_DEST}" -le 255 ] || cr_die "create-record-path" "$CR_DEST" "record path longer than 255 characters"
  case "$CR_SRC" in /*) ;; *) cr_die "create-record-source" "$CR_SRC" "the content file must be an absolute path" ;; esac
  case "$CR_SRC" in *[[:cntrl:]]*) cr_die "create-record-source" "content file path" "control characters in the content file path" ;; esac
  # Round 8 (LOW 2): the lowercasing is failure-checked; xf_run is not defined
  # yet at this point, so the same pipefail check is written out here.
  CR_SRC_LC="$(set -o pipefail; lc "$CR_SRC")" && lc_ok "$CR_SRC" "$CR_SRC_LC" || cr_die "create-record-source" "content file path" "the guard could not lowercase the content file path (tr/sed failed; fail closed, round 8)"
  if printf '%s\n' "$CR_SRC_LC" | grep -Eq -- "$SECRET_PATH_RE"; then
    cr_die "secret-read" "$CR_SRC" "the content file path looks like a secret location"
  fi
  if [ -L "$CR_SRC" ] || [ ! -f "$CR_SRC" ]; then cr_die "create-record-source" "$CR_SRC" "the content file must be a regular file, not a symlink"; fi
  CR_SDIR="$(cd "$(dirname "$CR_SRC")" 2>/dev/null && pwd -P)" || cr_die "create-record-source" "$CR_SRC" "cannot resolve the content file's directory"
  CR_TMP="$( (cd "${TMPDIR:-/tmp}" 2>/dev/null && pwd -P) )"
  CR_OK=0
  case "$CR_SDIR/" in /tmp/*|/private/tmp/*|/var/folders/*|/private/var/folders/*) CR_OK=1 ;; esac
  if [ "$CR_OK" -eq 0 ] && [ -n "$CR_TMP" ] && [ "$CR_TMP" != "/" ]; then case "$CR_SDIR/" in "$CR_TMP"/*) CR_OK=1 ;; esac; fi
  case "$CR_SDIR/" in "$CR_PROJ"/*) CR_OK=0 ;; esac
  [ "$CR_OK" -eq 1 ] || cr_die "create-record-source" "$CR_SRC" "the content file must live in scratch space (/tmp, /private/tmp, /var/folders or \$TMPDIR), outside the repository"
  CR_SIZE="$(wc -c < "$CR_SRC" 2>/dev/null | tr -d ' ')"
  { [ -n "$CR_SIZE" ] && [ "$CR_SIZE" -gt 0 ] && [ "$CR_SIZE" -le 1048576 ]; } || cr_die "create-record-source" "$CR_SRC" "the content file must hold 1 byte to 1 MiB"
  CR_DIR="$CR_PROJ"
  IFS='/' read -r -a CR_PARTS <<EOF
$(dirname "$CR_DEST")
EOF
  for cr_p in "${CR_PARTS[@]}"; do
    CR_DIR="$CR_DIR/$cr_p"
    [ -L "$CR_DIR" ] && cr_die "create-record-path" "$CR_DEST" "a parent component is a symlink"
    if [ ! -d "$CR_DIR" ]; then mkdir "$CR_DIR" 2>/dev/null || [ -d "$CR_DIR" ] || cr_die "create-record-path" "$CR_DEST" "cannot create parent directory"; fi
    [ -L "$CR_DIR" ] && cr_die "create-record-path" "$CR_DEST" "a parent component is a symlink"
  done
  [ "$( (cd "$CR_DIR" 2>/dev/null && pwd -P) )" = "$CR_DIR" ] || cr_die "create-record-path" "$CR_DEST" "the parent directory resolves elsewhere (symlink or case mismatch)"
  CR_ABS="$CR_PROJ/$CR_DEST"
  if [ -e "$CR_ABS" ] || [ -L "$CR_ABS" ]; then
    cr_die "record-immutable" "create of existing record $CR_DEST" "release and deployment records are immutable once written; rollback target verification relies on them"
  fi
  cr_id_path() { stat -f '%i:%z:%m' "$1" 2>/dev/null || stat -c '%i:%s:%Y' "$1" 2>/dev/null; }
  cr_id_fd() { stat -L -f '%i:%z:%m' "/dev/fd/$1" 2>/dev/null || stat -L -c '%i:%s:%Y' "/dev/fd/$1" 2>/dev/null; }
  exec 3<"$CR_SRC" || cr_die "create-record-source" "$CR_SRC" "cannot open the content file"
  CR_ID1="$(cr_id_path "$CR_SRC")"; CR_ID2="$(cr_id_fd 3)"
  if [ -L "$CR_SRC" ] || [ -z "$CR_ID1" ] || [ "$CR_ID1" != "$CR_ID2" ]; then
    cr_die "create-record-source" "$CR_SRC" "the content file changed between the check and the open (refusing)"
  fi
  # bash 3.2 does not abort the subshell when the noclobber open fails, so the
  # failure is mapped explicitly (65 = not created, 70 = created but copy failed).
  ( set -C; exec 4>"$CR_ABS" || exit 65; cat <&3 >&4 || exit 70 ) 2>/dev/null
  CR_RC=$?
  exec 3<&-
  if [ "$CR_RC" -eq 70 ]; then
    cr_die "record-partial" "$CR_DEST" "the record was created exclusively but the copy failed; it is incomplete and must not be trusted" 70
  elif [ "$CR_RC" -ne 0 ]; then
    cr_die "record-immutable" "create of $CR_DEST" "the record already exists or was created concurrently: the noclobber exclusive create was refused and nothing was overwritten"
  fi
  chmod 0444 "$CR_ABS" 2>/dev/null
  printf 'CREATED %s (%s bytes, sha256 %s); read-only (0444); never overwritten\n' "$CR_DEST" \
    "$(wc -c < "$CR_ABS" | tr -d ' ')" "$(shasum -a 256 "$CR_ABS" 2>/dev/null | cut -d' ' -f1)"
  exit 0
fi

CONTEXT=""

block() {
  # $1 rule id, $2 what, $3 why, $4 owner/gate
  printf 'BLOCKED by %s [%s]\nWhat: %s%s\nWhy: %s\nOwner/gate: %s\n' "$PROG" "$1" "$CONTEXT" "$2" "$3" "$4" >&2
  exit 2
}

# noquotes: unwrap quoted redirect targets, then drop remaining quoted strings,
# so that '>' or '|' inside quoted arguments (jq filters, grep patterns) is not
# misread as shell syntax.
noquotes() {
  printf '%s' "$1" | sed -E "s/(>{1,2}[[:space:]]*)\"([^\"]*)\"/\1\2/g; s/(>{1,2}[[:space:]]*)'([^']*)'/\1\2/g; s/'[^']*'//g; s/\"[^\"]*\"//g"
}
has() { printf '%s\n' "$2" | grep -Eq -- "$1"; }

# Round 7 (finding B): fail-closed tokenizer runner. Every awk tokenizer prints
# the end marker @@TOK_END_R7@@ from its END block, which awk reaches only after
# reading all input without a fatal error. tok_run runs the tokenizer in a
# command substitution with pipefail, IN THE CALLING SHELL (so a failure can
# block), and denies the command when:
#   - any stage of the tokenizer pipeline exits non-zero (awk, sed);
#   - the end marker is missing (awk aborted or output was cut short);
#   - the input has a non-blank character but the tokenizer printed no line at
#     all (unless $4 is "allow-empty": glob_words prints nothing for most
#     commands). A printed empty line (the word '' or a lone quote) is output.
# The marker is removed before the result is stored in the variable named $1.
TOK_END="@@TOK_END_R7@@"
tok_run() { # $1 result variable, $2 tokenizer function, $3 input, [$4 allow-empty]
  local __o __rc __none=0
  __o="$(set -o pipefail; "$2" "$3")"; __rc=$?
  if [ "$__rc" -ne 0 ]; then tok_fail "$2" "exit status $__rc"; fi
  case "$__o" in
    "$TOK_END") __o=""; __none=1 ;;
    *"
$TOK_END") __o="${__o%"
$TOK_END"}" ;;
    *) tok_fail "$2" "end marker missing (the tokenizer aborted or its output was cut short)" ;;
  esac
  if [ "${4:-}" != "allow-empty" ] && [ "$__none" -eq 1 ]; then
    case "$3" in *[![:space:]]*) tok_fail "$2" "no output for non-blank input" ;; esac
  fi
  printf -v "$1" '%s' "$__o"
}
tok_fail() { # $1 tokenizer, $2 reason
  block "tokenizer-failure" "command that the guard's $1 step could not parse ($2), by ${WHO:-caller}" "the guard must parse a command before it can allow it; a tokenizer that fails, aborts or returns nothing denies the command (round 7, finding B; fail closed)" "Rephrase the command; if a harmless command is denied here, report it to factory-engineer through the orchestrator"
}
# xf_run: the same exit-status check for the sed/tr text transforms (lc,
# normalize_redirs, strip_devnull, noquotes, deob). Their output can
# legitimately be empty (a command made only of quoted text), so emptiness is
# not an error for them; the end-marker check applies to the awk tokenizers.
# Round 8 (LOW 2): EVERY lc call in this hook goes through xf_run (directly,
# or through lcx below), or, in the --create-record helper, which runs before
# xf_run is defined, through the same pipefail and lc_ok checks with cr_die.
# No "$(lc ...)" is left unchecked. For lc, xf_run also applies lc_ok, so an
# lc that exits 0 with empty or truncated output is refused too. A failure
# denies the command (tokenizer-failure). No xf_run call runs in a subshell,
# so the denial ends the hook.
xf_run() { # $1 result variable, $2 transform function, $3 input
  local __o __rc
  __o="$(set -o pipefail; "$2" "$3")"; __rc=$?
  [ "$__rc" -eq 0 ] || tok_fail "$2" "exit status $__rc"
  if [ "$2" = "lc" ]; then lc_ok "$3" "$__o" || tok_fail lc "empty or truncated output"; fi
  printf -v "$1" '%s' "$__o"
}
lcx() { xf_run "$1" lc "$2"; } # $1 result variable, $2 text: fail-checked lc

command -v jq >/dev/null 2>&1 || block "jq-missing" "tool call" "jq is required to evaluate the guard; failing closed" "Install jq (prerequisite in docs/agents.md)"

INPUT="$(cat)"
if [ -z "$INPUT" ]; then
  echo "usage: $PROG < PreToolUse-hook-json" >&2
  exit 64
fi

TOOL="$(printf '%s' "$INPUT" | jq -r '.tool_name // empty' 2>/dev/null)" || block "bad-json" "unparseable hook input" "cannot evaluate policy; failing closed" "factory-engineer (hook defect)"
AGENT="$(printf '%s' "$INPUT" | jq -r '.agent_type // empty' 2>/dev/null)"
CWD="$(printf '%s' "$INPUT" | jq -r '.cwd // empty' 2>/dev/null)"
PROJ="${CLAUDE_PROJECT_DIR:-}"
[ -n "$PROJ" ] || PROJ="$(git rev-parse --show-toplevel 2>/dev/null)"
[ -n "$PROJ" ] || PROJ="$(pwd)"
PROJ="$( (cd "$PROJ" 2>/dev/null && pwd -P) || printf '%s' "$PROJ")"
[ -n "$CWD" ] || CWD="$PROJ"
lcx PROJ_LC "$PROJ"
HOME_PHYS="$( (cd "$HOME" 2>/dev/null && pwd -P) || printf '%s' "$HOME")"
lcx HOME_LC "$HOME_PHYS"
WHO="${AGENT:-main session}"

# ---------------------------------------------------------------- helpers
# normalize_redirs (round 3): drop file-descriptor duplications and closes
# (2>&1, >&2, 1>&-, <&3), which are not file writes; turn &>, &>> and the bash
# FILE form >&word (word not a number, e.g. >&1x or >&out.txt) into > / >>, so
# the target is still checked. Previously '[0-9]?>&[0-9-]' also stripped the
# first character of '>&1file', hiding a real file redirect.
normalize_redirs() {
  printf '%s\n' "$1" | sed -E 's/[0-9]*[<>]&([0-9]+-?|-)([[:space:]|;&)<>]|$)/ \2/g; s/&>>/>>/g; s/&>/>/g; s/>&/>/g'
}
# strip_devnull: drop redirections to /dev/null, /dev/stdout, /dev/stderr, /dev/fd/N.
strip_devnull() {
  printf '%s\n' "$1" | sed -E 's#[0-9]*>{1,2}\|?[[:space:]]*/dev/(null|stdout|stderr|fd/[0-9]+)([^a-z0-9_./-]|$)# \2#g'
}

# Print one shell segment per line (split on ; && || | & ( ) backticks $( newline).
segments() {
  normalize_redirs "$1" | awk '{ gsub(/(&&|\|\||;|\||&|`|\$\(|\(|\))/, "\n"); print }
  END { print "@@TOK_END_R7@@" }'
}

# tokenize: quote-aware word split (single quotes literal, double quotes with
# backslash escapes, backslash outside quotes). One word per output line, so a
# quoted argument containing spaces (e.g. git -C "/x/CS 441/repo") stays one word.
tokenize() {
  printf '%s\n' "$1" | awk -v sq="'" -v dq='"' '
  { s = $0; n = length(s); tok = ""; q = ""; have = 0
    for (i = 1; i <= n; i++) {
      c = substr(s, i, 1)
      if (q == sq) { if (c == sq) q = ""; else tok = tok c; continue }
      if (q == dq) { if (c == dq) q = ""; else if (c == "\\" && i < n) { i++; tok = tok substr(s, i, 1) } else tok = tok c; continue }
      if (c == sq || c == dq) { q = c; have = 1; continue }
      if (c == "\\" && i < n) { i++; tok = tok substr(s, i, 1); have = 1; continue }
      if (c == " " || c == "\t") { if (have) { print tok; tok = ""; have = 0 }; continue }
      tok = tok c; have = 1
    }
    if (have) print tok }
  END { print "@@TOK_END_R7@@" }'
}

# unquoted: the command with every quoted span replaced by Q and every
# backslash-escaped character replaced by E, so shell operators can be detected
# only where the shell would honour them.
unquoted() {
  printf '%s\n' "$1" | awk -v sq="'" -v dq='"' '
  { s = $0; n = length(s); out = ""; q = ""
    for (i = 1; i <= n; i++) {
      c = substr(s, i, 1)
      if (q == sq) { if (c == sq) { q = ""; out = out "Q" }; continue }
      if (q == dq) { if (c == dq) { q = ""; out = out "Q" } else if (c == "\\" && i < n) i++; continue }
      if (c == sq || c == dq) { q = c; continue }
      if (c == "\\" && i < n) { i++; out = out "E"; continue }
      out = out c
    }
    if (q != "") out = out "UNTERMINATED_QUOTE"
    print out }
  END { print "@@TOK_END_R7@@" }'
}

# split_unquoted: one segment per line, split on unquoted | || && ; only.
split_unquoted() {
  printf '%s\n' "$1" | awk -v sq="'" -v dq='"' '
  { s = $0; n = length(s); seg = ""; q = ""
    for (i = 1; i <= n; i++) {
      c = substr(s, i, 1)
      if (q == sq) { if (c == sq) q = ""; seg = seg c; continue }
      if (q == dq) { if (c == dq) q = ""; else if (c == "\\" && i < n) { seg = seg c; i++; c = substr(s, i, 1) }; seg = seg c; continue }
      if (c == sq || c == dq) { q = c; seg = seg c; continue }
      if (c == "\\" && i < n) { seg = seg c substr(s, i + 1, 1); i++; continue }
      if (c == "|" || c == ";" || (c == "&" && substr(s, i + 1, 1) == "&")) {
        print seg; seg = ""
        if ((c == "|" || c == "&") && substr(s, i + 1, 1) == c) i++
        continue
      }
      seg = seg c
    }
    print seg }
  END { print "@@TOK_END_R7@@" }'
}

# Set global array W to the words of a segment, quotes removed, with leading
# wrappers (VAR=x, env, command, exec, nohup, time, nice, timeout N, {, !) dropped.
# W_ASSIGN=1 when the segment started with a VAR=value assignment prefix.
# Round 9: W_SH = the words of the first shell invocation (bash/sh/zsh/dash/ksh)
# met while unwrapping, kept before any -c unwrap, so check_script_segment
# parses the shell's own options (empty when there is none).
set_words() {
  local l sw_toks sw_k sw_c=0
  W=()
  W_SH=()
  W_ASSIGN=0
  tok_run sw_toks tokenize "$1"
  while IFS= read -r l; do
    [ -n "$l" ] && W[${#W[@]}]="$l"
  done <<EOF
$sw_toks
EOF
  # Round 9 (LOW 2): a wrapper's own options are dropped with it, as
  # resolve_segment already does, so the wrapped command is the one checked.
  # Until round 8 only the wrapper word was dropped: 'env -i bash +x F',
  # 'nice -n 5 rm -rf /' and 'timeout -s KILL 5 CMD' left an option word in
  # W[0], and the per-segment checks saw no command. env -S/--split-string
  # stays unwrapped here; resolve_segment checks its string. Wrappers and
  # shells are matched by lowercased basename, so /usr/bin/env, /bin/bash
  # and BASH are recognised (round 9 real-binary suite: '/usr/bin/env -i
  # /bin/bash +x F' ran F).
  while [ "${#W[@]}" -gt 0 ]; do
    sw_k="${W[0]}"
    case "$sw_k" in
      [A-Za-z_]*=*) ;;
      */*|*[A-Z]*) sw_k="${sw_k##*/}"; case "$sw_k" in *[A-Z]*) lcx sw_k "$sw_k" ;; esac ;;
    esac
    case "$sw_k" in
      [A-Za-z_]*=*)
        # Repair (review finding 6): after a -c unwrap, W[0] is the whole command
        # string ("X=1 rm -rf /" or "env X=1 scripts/cleanup.sh"), not a word.
        # Dropping it as an assignment emptied W, so the segment skipped every
        # per-segment check. It is kept; check_shell_payload splits it.
        [ "$sw_c" -eq 1 ] && break
        W_ASSIGN=1; W=("${W[@]:1}") ;;
      nohup|builtin|then|do|else|"{"|"!")
        W=("${W[@]:1}") ;;
      env)
        W=("${W[@]:1}")
        while [ "${#W[@]}" -gt 0 ]; do
          case "${W[0]}" in
            -u|-P|-C|--unset|--chdir) sw_drop 2 ;;
            -S*|--split-string*) break ;;
            -*) sw_drop 1 ;;
            *) break ;;
          esac
        done ;;
      command)
        W=("${W[@]:1}")
        while [ "${#W[@]}" -gt 0 ]; do case "${W[0]}" in -p) sw_drop 1 ;; *) break ;; esac; done ;;
      exec)
        W=("${W[@]:1}")
        while [ "${#W[@]}" -gt 0 ]; do case "${W[0]}" in -a) sw_drop 2 ;; -c|-l|-cl|-lc) sw_drop 1 ;; *) break ;; esac; done ;;
      time)
        W=("${W[@]:1}")
        while [ "${#W[@]}" -gt 0 ]; do case "${W[0]}" in -p|-l|-h) sw_drop 1 ;; *) break ;; esac; done ;;
      nice)
        W=("${W[@]:1}")
        while [ "${#W[@]}" -gt 0 ]; do case "${W[0]}" in -n) sw_drop 2 ;; -*) sw_drop 1 ;; *) break ;; esac; done ;;
      timeout|gtimeout)
        W=("${W[@]:1}")
        while [ "${#W[@]}" -gt 0 ]; do case "${W[0]}" in -s|-k|--signal|--kill-after) sw_drop 2 ;; -*) sw_drop 1 ;; *) break ;; esac; done
        sw_drop 1 ;;
      bash|sh|zsh|dash|ksh)
        [ "${#W_SH[@]}" -eq 0 ] && W_SH=("${W[@]}")
        case "${W[1]:-}" in
          -c|-lc|-ec|-xc|-ic) sw_c=1; if [ "${#W[@]}" -gt 2 ]; then W=("${W[@]:2}"); else W=(); fi ;;
          *) break ;;
        esac ;;
      xargs)
        # Repair 02 (review-02 item 2): xargs appends words from stdin that the
        # guard never sees. The flag is sticky for the whole command, so
        # script_policy treats an operator script's environment as ambiguous.
        XARGS_SEEN=1
        W=("${W[@]:1}")
        while [ "${#W[@]}" -gt 0 ]; do
          case "${W[0]}" in
            -I|-J|-L|-n|-P|-s|-E|-d|-a|-R|-S) sw_drop 2 ;;
            -*) sw_drop 1 ;;
            *) break ;;
          esac
        done ;;
      *) break ;;
    esac
  done
}
sw_drop() { # $1 count: drop that many leading words of W (all of them if fewer)
  if [ "${#W[@]}" -gt "$1" ]; then W=("${W[@]:$1}"); else W=(); fi
}

# ------------------------------------------------------------- rule groups
check_secrets() { # $1 lowercased text
  local t="$1"
  if has "$SECRET_PATH_RE" "$t"; then
    block "secret-read" "command or path referencing a secret location (.env*, keys, ~/.aws, ~/.ssh, secrets/, *.tfstate, credential files)" "secrets are never read by agents; secrets come only from AWS Secrets Manager at runtime or approved local placeholders (docs/agents.md, Security invariants)" "Human; security changes escalate to the human architect"
  fi
  if has '(^|[;&|[:space:]])(printenv|env)[[:space:]]*($|[;&|])|export[[:space:]]+-p|declare[[:space:]]+-[a-z]*x|(^|[;&|])[[:space:]]*set[[:space:]]*($|[;&|])' "$t"; then
    block "env-dump" "environment dump" "the process environment may hold tokens (GITHUB_PERSONAL_ACCESS_TOKEN, AWS keys)" "Human"
  fi
  if has '\$\{?[a-z0-9_]*(token|secret|passw|access_key|private_key|api_key|apikey|session_key)|printenv[[:space:]]+[a-z0-9_]*(token|secret|passw|key)' "$t"; then
    block "secret-env-var" "expansion of a secret-bearing environment variable" "secret values must never be printed or passed through agent commands" "Human"
  fi
  if has '\baws\b' "$t"; then
    if has 'secretsmanager[[:space:]]+(batch-)?get-secret-value|ssm[[:space:]]+get-parameters?(-by-path)?\b.*with-decryption|configure[[:space:]]+(get|export-credentials)|sts[[:space:]]+(get-session-token|get-federation-token|assume-role)|get-login-password|get-authorization-token|kms[[:space:]]+decrypt' "$t"; then
      block "secret-read-aws" "AWS call that returns secret or credential material" "agents never retrieve secret values or mint credentials" "Human; runtime services read Secrets Manager under their own IAM role"
    fi
  fi
}

check_terraform() { # $1 lowercased text
  local t="$1"
  if has '\b(terraform|tofu|opentofu|terragrunt)\b.*\b(apply|destroy)\b' "$t" || has '(^|[[:space:]])-auto-approve' "$t" || has 'tf_cli_args' "$t"; then
    block "terraform-apply-destroy" "terraform/tofu/terragrunt apply or destroy (including -auto-approve, plan -destroy, TF_CLI_ARGS, quoted or echoed forms)" "agents may author Terraform and inspect plans but never apply or destroy (control rule 4, addendum item 7)" "Human architect runs the approved apply manually after reviewing the plan (Phase 14 gate)"
  fi
  if has '\b(terraform|tofu|terragrunt)\b.*\b(state[[:space:]]+(rm|mv|push|replace-provider)|force-unlock|taint|untaint|import|workspace[[:space:]]+delete)\b' "$t" || has '\bterragrunt\b.*\brun-all\b' "$t"; then
    block "terraform-state-mutation" "Terraform state mutation" "state changes bypass the reviewed plan" "Human architect (Terraform gate)"
  fi
  if has '\bcdk[[:space:]]+(deploy|destroy)|\bpulumi[[:space:]]+(up|update|destroy)|\bsam[[:space:]]+(deploy|delete)|cloudformation[[:space:]]+(deploy|create-stack|update-stack|delete-stack|execute-change-set)' "$t"; then
    block "non-terraform-infra" "CDK/Pulumi/SAM/CloudFormation deployment" "all AWS infrastructure goes through reviewed Terraform; no side doors" "infra-engineer authors Terraform; human applies"
  fi
}

check_aws_destructive() { # $1 lowercased text
  local t="$1" verb
  has '\baws\b|\bboto3\b|\bbotocore\b|aws-sdk|awssdk|software\.amazon' "$t" || return 0
  if has '\bs3[[:space:]]+(rb|rm|mv)\b' "$t" || has '\bs3[[:space:]]+sync\b.*--delete' "$t"; then
    block "aws-s3-destructive" "S3 bucket removal, object deletion (rm, rm --recursive, mv) or sync --delete" "destructive S3 operations are never run by agents" "Human architect (data-destruction escalation; cleanup.sh is human-invoked)"
  fi
  if has '(^|[[:space:]"/])(delete|batch-delete|terminate|purge|detach|deregister|disassociate|remove|revoke|disable)-[a-z0-9-]+' "$t" || has 'schedule-key-deletion|fast-reset' "$t"; then
    block "aws-destructive" "AWS delete/terminate/purge/detach/deregister/remove/revoke/disable or KMS key-deletion call (e.g. dynamodb delete-table, neptune delete-db-cluster, s3vectors delete-index, ecr batch-delete-image, kms schedule-key-deletion, emr terminate-job-flows)" "destructive cloud operations are denied for every agent" "Human architect (data-destruction / security escalation in docs/agents.md)"
  fi
  if has '\biam[[:space:]]+[a-z]' "$t"; then
    verb="$(printf '%s\n' "$t" | grep -Eo '\biam[[:space:]]+[a-z][a-z0-9-]*' | awk '{print $2}' | grep -Ev '^(get|list|generate|simulate)-' | head -n 1)"
    if [ -n "$verb" ]; then
      block "aws-iam-mutation" "IAM change (iam $verb)" "IAM changes are security changes and go through reviewed Terraform only" "infra-engineer authors; human ratifies (security escalation)"
    fi
  fi
  if has 'kms[[:space:]]+(put-key-policy|create-grant|retire-grant|disable-key-rotation)|s3api[[:space:]]+(put-bucket-policy|put-bucket-acl|put-object-acl|put-public-access-block|put-bucket-lifecycle-configuration)|s3control[[:space:]]+put-public-access-block|organizations[[:space:]]+[a-z]+-|dynamodb[[:space:]]+(update-continuous-backups|batch-write-item.*deleterequest)' "$t"; then
    block "aws-security-or-data-mutation" "KMS policy/grant, S3 policy/ACL/public-access/lifecycle, Organizations, or DynamoDB backup/delete-request change" "security and data-retention changes go through reviewed Terraform" "infra-engineer authors; human ratifies"
  fi
  if has '\b(boto3|botocore)\b|aws-sdk|awssdk|software\.amazon' "$t" && has '(delete|terminate|purge|detach|deregister|schedule_?key_?deletion|disable_?key)[a-z_]*[[:space:]]*\(' "$t"; then
    block "aws-sdk-destructive" "inline AWS SDK delete/terminate/detach call" "destructive SDK calls are denied the same as CLI calls" "Human architect"
  fi
}

check_emr_scaling() { # direct (unreviewed) EMR capacity and lifecycle commands
  local t="$1"
  if has '\bemr[[:space:]]+(modify-instance-groups|put-managed-scaling-policy|remove-managed-scaling-policy|modify-cluster|add-instance-groups|add-instance-fleet|modify-instance-fleet|put-auto-scaling-policy|create-cluster|run-job-flow|terminate-clusters|terminate-job-flows|set-termination-protection|set-keep-job-flow-alive-when-no-steps)\b' "$t" || has 'dynamodb[[:space:]]+update-table' "$t"; then
    block "aws-unreviewed-scale" "direct EMR cluster creation, scale-out, scaling-policy change or termination (or DynamoDB capacity change)" "capacity and termination changes must come from reviewed Terraform or a reviewed, approved script/experiment manifest (expensive-scale escalation)" "Human architect approves; experiment-engineer runs approved manifests via scripts/run-experiment.sh"
  fi
}

check_db() { # $1 lowercased text
  local t="$1"
  if has '\bdrop[[:space:]]+(table|database|schema|keyspace|index|graph|collection)\b|\btruncate[[:space:]]+table\b|\bdelete[[:space:]]+from[[:space:]]+[a-z0-9_."]+[[:space:]]*($|;|"|'"'"')|\bflushall\b|\bflushdb\b|dropdatabase\(' "$t" \
     || { has '\bg\.(v|e)\(' "$t" && has '\.drop\(' "$t"; }; then
    block "database-destructive" "database drop/truncate/unbounded delete or Gremlin drop()" "destructive data repair is never autonomous" "Human architect (data-destruction escalation)"
  fi
}

check_disk_wipe() { # $1 lowercased text
  local t="$1"
  if has '\bmkfs(\.[a-z0-9]+)?\b|\bdd\b[^|;&]*\bof=/dev/|\bdiskutil\b[^|;&]*\b(erase|zerodisk|randomdisk|secureerase|partitiondisk|reformat|apfs[[:space:]]+delete)|\bshred\b|\bwipefs\b|\bnewfs|\bfdisk\b|>[[:space:]]*/dev/(sd|disk|rdisk|nvme|hd)|:\(\)[[:space:]]*\{|--no-preserve-root' "$t"; then
    block "disk-wipe" "disk or filesystem wipe / fork bomb / --no-preserve-root" "irreversible host damage" "Human only, outside Claude Code"
  fi
}

check_disk() { # $1 lowercased text
  local t="$1"
  check_disk_wipe "$t"
  if has '(^|[;&|(`[:space:]])(sudo|doas)[[:space:]]' "$t"; then
    block "privilege-escalation" "sudo/doas" "agents never escalate host privileges" "Human only"
  fi
  if has '\b(base64|xxd|openssl)\b.*\|[[:space:]]*(ba|z|da|k)?sh\b|\|[[:space:]]*(ba|z|da|k)?sh([[:space:]]|$)|(^|[;&|[:space:]])eval[[:space:]]' "$t"; then
    block "obfuscated-exec" "piping data into a shell or eval" "obfuscated or remote code execution bypasses review of what actually runs" "Human; put the command in a reviewed script instead"
  fi
}

# ---------------------------------------- round 6: quoting, escapes and globs
# deob: the text with every quote character and backslash removed, so that
# t'erraform' apply, \terraform apply, "terraform" "apply", cat .e''nv and
# cat .\env read as the shell would execute them. Used only as an EXTRA layer
# on top of the raw-text checks (which are kept unchanged).
deob() { printf '%s' "$1" | tr -d "\"'\\\\"; }

# Secret-path samples for glob matching (round 6, finding 4). A glob word that
# could expand to one of these names is treated as a secret read.
SECRET_SAMPLES=".env .env.local .env.production .envrc x.pem x.key x.p12 x.pfx x.jks x.keystore x.ppk id_rsa id_dsa id_ecdsa id_ed25519 .aws .ssh .gnupg secrets .secrets secret .secret x.tfstate x.tfstate.backup credentials.json credentials.csv .git-credentials .netrc .pgpass service-account.json service-account-x.json"
# glob_words: one line per shell word that contains an UNQUOTED glob character
# (* ? [). Quoted or backslash-escaped characters are re-escaped with a
# backslash, so the printed word is a bash pattern with the shell's meaning.
glob_words() {
  printf '%s\n' "$1" | awk -v sq="'" -v dq='"' '
  function esc(ch) { return (ch ~ /[][*?\\]/) ? "\\" ch : ch }
  { s = $0; n = length(s); tok = ""; q = ""; have = 0; g = 0
    for (i = 1; i <= n; i++) {
      c = substr(s, i, 1)
      if (q == sq) { if (c == sq) q = ""; else tok = tok esc(c); continue }
      if (q == dq) { if (c == dq) q = ""; else if (c == "\\" && i < n) { i++; tok = tok esc(substr(s, i, 1)) } else tok = tok esc(c); continue }
      if (c == sq || c == dq) { q = c; have = 1; continue }
      if (c == "\\" && i < n) { i++; tok = tok esc(substr(s, i, 1)); have = 1; continue }
      if (c ~ /[ \t;&|()<>`]/) { if (have && g) print tok; tok = ""; have = 0; g = 0; continue }
      if (c == "*" || c == "?" || c == "[") g = 1
      tok = tok c; have = 1
    }
    if (have && g) print tok }
  END { print "@@TOK_END_R7@@" }'
}
# glob_secret_static <pattern> -> 0 when some path component that holds a glob
# could match a secret sample name. Shell semantics: a component that does not
# start with a literal '.' never matches a dot-file. Components made only of
# * and ? ("pure" wildcards) and generic "*.<ext>" components for non-secret
# extensions are left to glob_secret_expand (real expansion), to avoid
# blocking ordinary commands such as ls * or jq empty *.json.
glob_secret_static() {
  local p comp s IFS_OLD
  lcx p "$1"
  case "$p" in "~/"*) p="${p#\~/}" ;; esac
  IFS_OLD="$IFS"; IFS='/'
  # shellcheck disable=SC2086
  set -f; set -- $p; set +f
  IFS="$IFS_OLD"
  for comp in "$@"; do
    case "$comp" in *[\*\?\[]*) ;; *) continue ;; esac
    case "$comp" in *[!\*\?]*) ;; *) continue ;; esac            # pure wildcard
    if printf '%s' "$comp" | grep -Eq '^[*?]+\.[a-z0-9]+$' && ! printf '%s' "$comp" | grep -Eq '\.(pem|key|p12|pfx|jks|keystore|ppk|tfstate|env|envrc|netrc|pgpass)$'; then continue; fi
    comp="$(printf '%s' "$comp" | sed -E 's/\{[^}]*\}/*/g')"     # Glob-tool braces: any
    for s in $SECRET_SAMPLES; do
      case "$s" in .*) case "$comp" in .*|\\.*) ;; *) continue ;; esac ;; esac
      # shellcheck disable=SC2053
      [[ "$s" == $comp ]] && return 0
    done
  done
  return 1
}
# glob_secret_expand <pattern> <dir>: expand the glob as the shell would (names
# only; no file is opened) and test every match against SECRET_PATH_RE.
glob_secret_expand() {
  local p="$1" d="$2" m m_lc
  case "$p" in "~/"*) p="$HOME/${p#\~/}" ;; esac
  while IFS= read -r m; do
    [ -n "$m" ] || continue
    lcx m_lc "$m"
    has "$SECRET_PATH_RE" "$m_lc" && return 0
  done <<EOF
$( (cd "$d" 2>/dev/null && compgen -G "$p" 2>/dev/null | head -n 2000) )
EOF
  return 1
}
check_glob_secrets() { # $1 raw command
  local w gw_out
  tok_run gw_out glob_words "$1" allow-empty
  while IFS= read -r w; do
    [ -n "$w" ] || continue
    case "$w" in "["|"[["|"]]") continue ;; esac
    if glob_secret_static "$w" || glob_secret_expand "$w" "$CWD"; then
      block "secret-read" "glob '$w' that could expand to a secret location (.env*, keys, ~/.aws, ~/.ssh, secrets/, *.tfstate, credential files) by $WHO" "globs are expanded before the command runs, so a pattern such as .en? or ~/.ss?/id_* reads the secret it matches (round 6, finding 4)" "Name the exact non-secret file; secrets are never read by agents"
    fi
  done <<EOF
$gw_out
EOF
}

# --------------------- round 6: command-aware dangerous-command classification
# The raw-text checks above match plain spellings. check_command_resolution
# adds a per-segment, quote- and escape-normalised view of every command:
#   - segments are split on unquoted ; | & ( ) and newlines ($( ... ) stays
#     inside its word);
#   - words are de-quoted by the tokenizer; wrappers are unwrapped: VAR=x,
#     env (with -i/-u/-P/-C/-S), command, exec, builtin, nohup, time, nice,
#     timeout, stdbuf, caffeinate, then/do/else/if/while/until/!, { and xargs
#     (with its options); sh/bash/zsh/dash/ksh -c PAYLOAD, env -S PAYLOAD and
#     eval ARGS are analysed recursively (3 levels; deeper is blocked);
#   - the command name is reduced to its basename (/usr/bin/terraform);
#   - FAIL CLOSED: a command name that cannot be resolved (it contains $, `,
#     a glob or a brace) is blocked when a later word is a dangerous verb; for
#     the dangerous families (terraform/tofu/opentofu/terragrunt, aws,
#     diskutil) a subcommand or service/verb that cannot be resolved is
#     blocked, as is a family command run through xargs without an explicit
#     subcommand (xargs supplies it from stdin);
#   - the resolved words are re-checked with the Terraform, AWS, EMR, database
#     and disk rules, and sudo/doas are blocked however they are spelled.
UNRESOLVED_RE='[$`*?{}]|\[.'
DANGER_VERB_RE='^(apply|destroy|-auto-approve.*|-destroy|rb|rm|mv|sync|drop|truncate|flushall|flushdb|state|import|taint|untaint|force-unlock|run-all|push|reset|deploy|up|erase.*|zerodisk|randomdisk|secureerase|partitiondisk|reformat|(batch-)?delete.*|terminate.*|purge.*|detach.*|deregister.*|disassociate.*|remove.*|revoke.*|disable.*|schedule-key-deletion|put-.*polic.*|put-.*acl|put-public-access-block|of=/dev/.*|--no-preserve-root)$'
split_cmd() { # one segment per line: split on unquoted ; | & ( ) and newlines
  printf '%s\n' "$1" | awk -v sq="'" -v dq='"' '
  { s = $0; n = length(s); seg = ""; q = ""; d = 0
    for (i = 1; i <= n; i++) {
      c = substr(s, i, 1)
      if (q == sq) { if (c == sq) q = ""; seg = seg c; continue }
      if (q == dq) { if (c == dq) q = ""; else if (c == "\\" && i < n) { seg = seg c; i++; c = substr(s, i, 1) }; seg = seg c; continue }
      if (c == "\\" && i < n) { seg = seg c substr(s, i + 1, 1); i++; continue }
      if (d > 0) { if (c == "(") d++; else if (c == ")") d--; seg = seg c; continue }
      if (c == sq || c == dq) { q = c; seg = seg c; continue }
      if (c == "$" && substr(s, i + 1, 1) == "(") { d = 1; seg = seg "$("; i++; continue }
      if (c == "|" || c == ";" || c == "&" || c == "(" || c == ")") { print seg; seg = ""; continue }
      seg = seg c
    }
    print seg }
  END { print "@@TOK_END_R7@@" }'
}
unresolved() { has "$UNRESOLVED_RE" "$1"; }
cr_block() { # $1 rule, $2 what, $3 why
  block "$1" "$2 by $WHO" "$3" "Human architect; spell the command plainly (no variables, substitutions, globs or quoting tricks in a dangerous command's name or subcommand)"
}
resolve_segment() { # $1 segment text, $2 depth
  local seg="$1" depth="$2" l i n name sub verb svc via_xargs=0 xrepl="" payload w w_lc rest rs_toks
  local -a V SW SA
  V=()
  tok_run rs_toks tokenize "$seg"
  while IFS= read -r l; do [ -n "$l" ] && V[${#V[@]}]="$l"; done <<EOF
$rs_toks
EOF
  n=${#V[@]}; i=0
  # Unwrap assignments and wrappers.
  while [ "$i" -lt "$n" ]; do
    w="${V[$i]}"
    w="${w#"${w%%[!({]*}"}"            # leading ( or { glued to the word
    [ -n "$w" ] || { i=$((i+1)); continue; }
    V[$i]="$w"
    case "$w" in
      [A-Za-z_]*=*) case "${w%%=*}" in *[!A-Za-z0-9_]*) break ;; esac; i=$((i+1)) ;;
      command|builtin|nohup|then|do|else|if|while|until|"!"|exec|caffeinate)
        i=$((i+1))
        while [ "$i" -lt "$n" ]; do case "${V[$i]}" in -v|-V) return 0 ;; -a) i=$((i+2)) ;; -*) i=$((i+1)) ;; *) break ;; esac; done ;;
      time) i=$((i+1)); [ "${V[$i]:-}" = "-p" ] && i=$((i+1)) ;;
      nice) i=$((i+1)); case "${V[$i]:-}" in -n) i=$((i+2)) ;; -*) i=$((i+1)) ;; esac ;;
      timeout|gtimeout)
        i=$((i+1))
        while [ "$i" -lt "$n" ]; do case "${V[$i]}" in -s|-k|--signal|--kill-after) i=$((i+2)) ;; -*) i=$((i+1)) ;; *) break ;; esac; done
        i=$((i+1)) ;;
      stdbuf) i=$((i+1)); while [ "$i" -lt "$n" ]; do case "${V[$i]}" in -i|-o|-e) i=$((i+2)) ;; -*) i=$((i+1)) ;; *) break ;; esac; done ;;
      env)
        i=$((i+1))
        while [ "$i" -lt "$n" ]; do
          case "${V[$i]}" in
            -S|--split-string) check_command_resolution "${V[$((i+1))]:-}" $((depth+1)); i=$((i+2)) ;;
            -S*) check_command_resolution "${V[$i]#-S}" $((depth+1)); i=$((i+1)) ;;
            --split-string=*) check_command_resolution "${V[$i]#*=}" $((depth+1)); i=$((i+1)) ;;
            -u|-P|-C|--unset|--chdir) i=$((i+2)) ;;
            -*) i=$((i+1)) ;;
            [A-Za-z_]*=*) i=$((i+1)) ;;
            *) break ;;
          esac
        done ;;
      xargs)
        via_xargs=1; i=$((i+1))
        while [ "$i" -lt "$n" ]; do
          case "${V[$i]}" in
            -I|-J) xrepl="${V[$((i+1))]:-}"; i=$((i+2)) ;;
            -I*|-J*) xrepl="${V[$i]#-?}"; i=$((i+1)) ;;
            -i) xrepl="{}"; i=$((i+1)) ;;
            -L|-n|-P|-s|-E|-d|-a|-R|-S) i=$((i+2)) ;;
            -*) i=$((i+1)) ;;
            *) break ;;
          esac
        done ;;
      *) break ;;
    esac
  done
  [ "$i" -lt "$n" ] || return 0
  name="${V[$i]}"
  case "$name" in "["|"[["|"]]"|"}") return 0 ;; esac
  lcx rest "${V[*]:$((i+1))}"
  if unresolved "$name"; then
    FA_UNRES=1 # Phase 13 forced ask: an unresolvable command name could be sbt or docker
    for w in "${V[@]:$((i+1))}"; do
      lcx w_lc "$w"
      if printf '%s\n' "$w_lc" | grep -Eq -- "$DANGER_VERB_RE" || has '(^|[[:space:]])(apply|destroy|-auto-approve)([[:space:]]|$)' "$w_lc"; then
        cr_block "unresolvable-command" "command whose name cannot be resolved ('$name') followed by the dangerous word '$w'" "the guard cannot tell which program runs, so a dangerous verb after an unresolvable command name fails closed (round 6, finding 3)"
      fi
    done
    return 0
  fi
  lcx name "${name##*/}"
  case "$name" in sbt|sbtn|docker|docker-compose) FA_HIT="${FA_HIT:+$FA_HIT, }$name" ;; esac # Phase 13 forced ask
  case "$name" in
    sh|bash|zsh|dash|ksh)
      # Round 9: the shared parser (sh_parse), so '+c CMD', combined '-o'
      # letters, -O/+O and --rcfile/--init-file values are read as the shell
      # reads them. An option it cannot parse fails closed here only inside a
      # nested string (env -S, eval, -c); at the top level check_script_segment
      # denies it after the strict fences have reported first.
      SW=("${V[@]:$i}")
      sh_strip_redirs
      sh_parse
      # Round 10: a startup-file option is denied at every depth, so wrappers
      # that only this function unwraps (if, while, until, caffeinate, stdbuf)
      # cannot carry it past check_script_segment.
      if [ -n "$SH_ERR" ]; then
        if [ "$depth" -gt 0 ] || [ "$SH_RC" -eq 1 ]; then sh_parse_fail "$name"; fi
        return 0
      fi
      if [ "$SH_C" -eq 1 ] && [ "$SH_I" -lt "${#SA[@]}" ]; then
        payload="${SA[$SH_I]}"; check_command_resolution "$payload" $((depth+1))
      fi
      return 0 ;;
    eval) check_command_resolution "$(printf '%s ' "${V[@]:$((i+1))}")" $((depth+1)) ;;
    sudo|doas)
      cr_block "privilege-escalation" "$name" "agents never escalate host privileges" ;;
    terraform|tofu|opentofu|terragrunt)
      i=$((i+1)); sub=""
      while [ "$i" -lt "$n" ]; do case "${V[$i]}" in -*) i=$((i+1)) ;; *) sub="${V[$i]}"; break ;; esac; done
      if [ -z "$sub" ]; then
        [ "$via_xargs" -eq 1 ] && cr_block "terraform-unresolvable" "$name run through xargs without an explicit subcommand" "xargs supplies the subcommand from stdin, so it cannot be checked (fail closed)"
        has '(^|[[:space:]])-(auto-approve|destroy)' "$rest" && cr_block "terraform-apply-destroy" "$name with -auto-approve/-destroy" "agents never apply or destroy"
        return 0
      fi
      if unresolved "$sub" || { [ -n "$xrepl" ] && case "$sub" in *"$xrepl"*) true ;; *) false ;; esac; }; then
        cr_block "terraform-unresolvable" "$name subcommand '$sub' that cannot be resolved" "a Terraform subcommand built from variables, substitutions, globs or xargs input could be apply or destroy (fail closed)"
      fi
      check_terraform "$name $rest" ;;
    aws)
      i=$((i+1))
      while [ "$i" -lt "$n" ]; do
        case "${V[$i]}" in
          --debug|--no-verify-ssl|--no-paginate|--no-sign-request|--no-cli-pager|--no-cli-auto-prompt|--cli-auto-prompt) i=$((i+1)) ;;
          --*=*) i=$((i+1)) ;;
          --*) i=$((i+2)) ;;
          *) break ;;
        esac
      done
      svc="${V[$i]:-}"; verb="${V[$((i+1))]:-}"
      if [ -z "$svc" ] || [ -z "$verb" ]; then
        [ "$via_xargs" -eq 1 ] && cr_block "aws-unresolvable" "aws run through xargs without an explicit service and operation" "xargs supplies them from stdin, so they cannot be checked (fail closed)"
        return 0
      fi
      if unresolved "$svc" || unresolved "$verb" || { [ -n "$xrepl" ] && case "$svc $verb" in *"$xrepl"*) true ;; *) false ;; esac; }; then
        cr_block "aws-unresolvable" "aws service/operation '$svc $verb' that cannot be resolved" "an AWS operation built from variables, substitutions, globs or xargs input could be destructive (fail closed)"
      fi
      check_aws_destructive "aws $rest"
      check_emr_scaling "aws $rest"
      check_secrets "aws $rest" ;;
    diskutil)
      for w in "${V[@]:$((i+1))}"; do
        unresolved "$w" && cr_block "disk-wipe" "diskutil with an unresolvable argument '$w'" "disk operations built from variables or globs fail closed"
      done
      check_disk_wipe "diskutil $rest" ;;
    mkfs|mkfs.*|newfs*|wipefs|fdisk|shred)
      cr_block "disk-wipe" "$name" "irreversible host damage" ;;
    dd) check_disk_wipe "dd $rest" ;;
  esac
  check_db "$name $rest"
  return 0
}
check_command_resolution() { # $1 command text, $2 depth
  local s cr_segs
  if [ "${2:-0}" -gt 3 ]; then
    cr_block "unresolvable-command" "more than 3 nested levels of sh -c / eval / env -S" "deeply nested commands cannot be classified (fail closed)"
  fi
  tok_run cr_segs split_cmd "$1"
  while IFS= read -r s; do
    case "$s" in *[![:space:]]*) resolve_segment "$s" "${2:-0}" ;; esac
  done <<EOF
$cr_segs
EOF
}

is_danger_target() { # $1 lowercased rm/find target
  local x="$1"
  x="${x%/}"
  case "$x" in
    ""|"/"|"/*"|"~"|"~/*"|"\$home"|"\${home}"|"\$home/*"|"\${home}/*"|"."|"./*"|"*"|".."|"../*"|".git"|"./.git"|"\$claude_project_dir"|"\${claude_project_dir}"|"\$pwd"|"\${pwd}") return 0 ;;
    "$PROJ_LC"|"$PROJ_LC/*"|"$PROJ_LC/.git"|"$HOME_LC"|"$HOME_LC/*") return 0 ;;
    /users|/users/*|/home|/home/*) case "$x" in */*/*/*) return 1 ;; *) return 0 ;; esac ;;
    /[a-z]*) case "$x" in /*/*) return 1 ;; *) return 0 ;; esac ;;
  esac
  return 1
}

check_rm_segment() { # uses W
  local i n cmd recursive=0 tok all_lc
  n=${#W[@]}
  [ "$n" -gt 0 ] || return 0
  cmd="${W[0]##*/}"
  case "$cmd" in
    rm)
      i=1
      while [ "$i" -lt "$n" ]; do
        lcx tok "${W[$i]}"
        case "$tok" in
          --recursive) recursive=1 ;;
          --*) ;;
          -*r*|-*R*) recursive=1 ;;
        esac
        i=$((i+1))
      done
      [ "$recursive" -eq 1 ] || return 0
      i=1
      while [ "$i" -lt "$n" ]; do
        lcx tok "${W[$i]}"
        case "$tok" in -*) ;; *)
          if is_danger_target "$tok"; then
            block "rm-recursive-root" "recursive deletion of '$tok'" "recursive deletion of root, top-level system dirs, home, the repository, or .git is never allowed" "Human only"
          fi ;;
        esac
        i=$((i+1))
      done ;;
    find)
      lcx all_lc "${W[*]}"
      if has '(-delete|-exec[[:space:]]+rm|-execdir[[:space:]]+rm)' "$all_lc"; then
        lcx tok "${W[1]:-.}"
        if is_danger_target "$tok"; then
          block "find-delete-root" "find -delete/-exec rm rooted at '$tok'" "bulk deletion of root, home, or the repository" "Human only"
        fi
      fi ;;
  esac
}

# Whole-text git floor checks (defence in depth for every caller, including the
# main session): catch force pushes and hard resets even when per-segment
# parsing is confused by quoting, assignment prefixes or wrappers.
check_git_whole() { # $1 lowercased text
  local t="$1" q="[\"']"
  if has "\\bgit\\b.*\\bpush\\b.*([[:space:]]|$q)(--force|--force-with-lease|--force-if-includes|--mirror|-[a-z]*f[a-z]*)([[:space:]=]|$q|$)" "$t" \
     || has "\\bgit\\b.*\\bpush\\b.*([[:space:]]|$q)\\+[a-z0-9_./*-]" "$t"; then
    block "git-force-push" "git push with a force flag (--force, -f, --force-with-lease, --force-if-includes, --mirror) or a +refspec" "force pushes are denied on every branch (floor invariant)" "Human architect, outside agent sessions"
  fi
  if has "\\bgit\\b.*\\breset\\b.*--hard" "$t"; then
    block "git-reset-hard" "git reset --hard" "discards work and rewrites shared branch state (floor invariant)" "Human architect"
  fi
}

git_sub_index() { # uses W; prints index of git subcommand or nothing
  local i=1 n=${#W[@]}
  while [ "$i" -lt "$n" ]; do
    case "${W[$i]}" in
      -c|-C|--git-dir|--work-tree|--namespace|--exec-path) i=$((i+2)) ;;
      -*) i=$((i+1)) ;;
      *) echo "$i"; return ;;
    esac
  done
}

check_git_segment() { # uses W; $1 = 1 if caller is a subagent
  local sub_i sub n i tok sublc all
  n=${#W[@]}
  [ "$n" -gt 0 ] || return 0
  [ "${W[0]##*/}" = "git" ] || return 0
  sub_i="$(git_sub_index)"
  [ -n "$sub_i" ] || return 0
  # Round 3: cut the subcommand word at the first whitespace, quote or
  # backslash. The quote-unaware segment splitter can cut a quoted grep
  # alternation ('git status\|git diff\|git rev-parse') into fake segments such
  # as "git diff\" or "git rev-parse' FILE" (tokenized as "rev-parse FILE").
  # git receives such a word as ONE argv entry, which names no builtin and no
  # alias (alias keys cannot contain whitespace, quotes or backslashes), so
  # nothing can run under the cut name; any other character (for example '.')
  # is kept, so the word stays off the allowlist. Cutting can only make the
  # destructive cases below match more often.
  lcx sub "${W[$sub_i]}"
  sub="${sub%%[[:space:]\\\'\"]*}"
  lcx all "${W[*]}"
  case "$sub" in
    push)
      i=$((sub_i+1))
      while [ "$i" -lt "$n" ]; do
        tok="${W[$i]}"
        case "$tok" in
          --force|--force=*|--force-with-lease|--force-with-lease=*|--force-if-includes|--mirror|--delete|--prune|-d|+*|:*|*:+*)
            block "git-force-push" "git push with '$tok'" "force pushes (--force, -f, --force-with-lease, --force-if-includes, +refspec), --mirror, and remote branch deletion are denied on every branch" "Human architect, outside agent sessions" ;;
          --*) ;;
          -*f*)
            block "git-force-push" "git push with '$tok'" "short flags containing -f force-push" "Human architect, outside agent sessions" ;;
        esac
        i=$((i+1))
      done ;;
    reset)
      has '--hard|--merge|--keep' "$all" && block "git-reset-hard" "git reset --hard/--merge/--keep" "discards work and rewrites shared branch state" "Human architect" ;;
    clean)
      has '(^|[[:space:]])-[a-z]*f|--force' "$all" && block "git-clean-force" "git clean -f" "permanently deletes untracked files, including uncommitted evidence" "Human architect" ;;
    remote)
      has '\bremote[[:space:]]+(add|remove|rm|set-url|rename|set-head|set-branches|prune)\b' "$all" && block "git-remote-change" "git remote modification" "the upstream and remote configuration is preserved (Phase 1 boundary)" "Human architect" ;;
    config)
      if has 'alias\.|remote\.[^[:space:]]*\.(push|mirror|url)|push\.|core\.hookspath|core\.sshcommand|credential\.' "$all"; then
        block "git-config-bypass" "git config of aliases, push/remote/credential/hook settings" "could create a force-push alias or redirect remotes/hooks" "Human architect"
      fi ;;
    checkout|restore)
      if has '(^|[[:space:]])(-f|--force)([[:space:]]|$)|(^|[[:space:]])--[[:space:]]+\.([[:space:]]|$)|(checkout|restore)[[:space:]]+\.([[:space:]]|$)' "$all"; then
        block "git-discard" "git checkout/restore that discards working-tree changes" "discarding uncommitted work is destructive" "Human architect"
      fi ;;
    stash)
      has 'stash[[:space:]]+(drop|clear)' "$all" && block "git-stash-drop" "git stash drop/clear" "destroys stashed work" "Human architect" ;;
    branch)
      has '(^|[[:space:]])(-d|-D|--delete|-f|--force|-m|-M)([[:space:]]|$)' "$W_RAW" && block "git-branch-delete" "git branch delete/force/rename" "rewrites shared branch state" "Human architect" ;;
    filter-branch|filter-repo|update-ref|reflog|replace|gc|prune)
      block "git-history-rewrite" "git $sub" "history rewriting and reference deletion are denied" "Human architect" ;;
  esac
  if [ "$1" = "1" ]; then
    case "$sub" in
      status|diff|log|show|blame|ls-files|ls-tree|rev-parse|grep|shortlog|describe|cat-file|merge-base|name-rev|rev-list|diff-tree|whatchanged|fetch|help|version|--version) ;;
      remote)
        # Decision 11: bare `git remote` (names only) is allowed; anything that
        # prints URLs (-v, --verbose, get-url, show) or changes remotes is not.
        if [ "$((sub_i+1))" -lt "$n" ]; then
          block "git-remote-url-exposure" "git remote ${W[*]:$((sub_i+1))} by $WHO" "subagents may list remote names with bare 'git remote' only; raw remote URLs can embed credentials and are never shown to agents (Phase 1 decision 11)" "Use '.claude/hooks/guard-dangerous.sh --sanitized-remotes' for credential-stripped URLs, or ask the human"
        fi ;;
      config)
        if has '(^|[[:space:]])(--list|-l|--get-regexp|--get-urlmatch|--show-origin|--show-scope|-e|--edit)([[:space:]]|$)' "$all" \
           || has '(^|[[:space:]])(remote\.|url\.|credential|http\.|https\.)' "$all"; then
          block "git-remote-url-exposure" "git config listing or remote/url/credential/http key read by $WHO" "config listings and remote.*.url, url.*, credential.* and http.* values can carry embedded credentials (Phase 1 decision 11)" "Use '.claude/hooks/guard-dangerous.sh --sanitized-remotes', or ask the human"
        fi
        has '(^|[[:space:]])(--get|--get-all)([[:space:]]|$)' "$all" || block "git-subagent-mutation" "git config write by $WHO" "subagents never change repository configuration" "Human architect" ;;
      branch)
        has '(^|[[:space:]])(--list|-a|-r|-v|-vv|--show-current|--contains|--merged)([[:space:]]|$)|^git[[:space:]]+branch[[:space:]]*$' "$all" || block "git-subagent-mutation" "git branch mutation by $WHO" "subagents do not create or move branches" "Human architect / orchestrator" ;;
      *)
        block "git-subagent-mutation" "git $sub by $WHO" "subagents never commit, push, merge, rebase, reset, checkout, restore, stash, tag, apply patches, or change refs; the human commits each ratified phase (control rule 9)" "Human architect commits after the phase gate" ;;
    esac
  fi
}

check_aws_readonly_segment() { # uses W; subagent-only read-only AWS CLI policy
  local n i svc verb src dst tok
  n=${#W[@]}
  [ "$n" -gt 0 ] || return 0
  [ "${W[0]##*/}" = "aws" ] || return 0
  i=1
  while [ "$i" -lt "$n" ]; do
    tok="${W[$i]}"
    case "$tok" in
      --debug|--no-verify-ssl|--no-paginate|--no-sign-request|--no-cli-pager|--no-cli-auto-prompt) i=$((i+1)) ;;
      --*=*) i=$((i+1)) ;;
      --*) i=$((i+2)) ;;
      *) break ;;
    esac
  done
  lcx svc "${W[$i]:-}"; lcx verb "${W[$((i+1))]:-}"
  [ -n "$svc" ] || return 0
  if [ "$svc" = "s3" ]; then
    case "$verb" in
      ls) return 0 ;;
      cp)
        # Round 6: option values (--sse AES256, --exclude x) are skipped, using
        # the same boolean-flag list as check_aws_local_targets.
        src=""; dst=""; i=$((i+2))
        while [ "$i" -lt "$n" ]; do
          tok="${W[$i]}"
          case "$tok" in
            --*=*) ;;
            --*) case "$AWS_S3_BOOL" in *" $tok "*) ;; *) i=$((i+1)) ;; esac ;;
            *) if [ -z "$src" ]; then src="$tok"; elif [ -z "$dst" ]; then dst="$tok"; fi ;;
          esac
          i=$((i+1))
        done
        case "$src" in s3://*) case "$dst" in s3://*|"") ;; *) return 0 ;; esac ;; esac ;;
    esac
  else
    case "$verb" in
      describe-*|list-*|get-*|head-*|batch-get-*|search-*|lookup-*|filter-log-events|scan|query|wait|help|tail|start-query|get-query-results|get-caller-identity|validate-*|simulate-*|estimate-*) return 0 ;;
    esac
  fi
  block "aws-subagent-readonly" "aws $svc $verb by $WHO" "subagents get read-only AWS inspection only (describe/list/get, s3 ls, s3 download); cloud writes go through reviewed Terraform plus approved scripts" "infra-engineer authors; deploy-engineer executes approved scripts in approved environments; human applies Terraform"
}

# Bash write-target ownership (best effort; Write/Edit are fenced by enforce-ownership.sh).
check_target() { # $1 raw target token, $2 op, [$3 base directory for a relative target]
  local t="$1" op="$2" base="${3:-$CWD}" tl owner
  lcx tl "$t"
  case "$tl" in
    ""|-|/dev/null|/dev/stdout|/dev/stderr|/dev/fd/*) return 0 ;;
    -*) return 0 ;;
  esac
  # Round 6 (finding 8): scratch paths are no longer allowed by spelling. They
  # go through enforce-ownership.sh --owner-of like every other path, so a
  # symlink in a scratch root that resolves into ~/.claude (or anywhere
  # outside the scratch roots) is caught. $TMPDIR / ${TMPDIR} are expanded
  # with this hook's TMPDIR; $TMP and every other variable stay unresolvable
  # (round 6 narrowing: $TMP could name any directory).
  case "$t" in
    "\$TMPDIR"|"\$TMPDIR/"*) t="${TMPDIR:-/tmp}/${t#\$TMPDIR}" ;;
    "\${TMPDIR}"|"\${TMPDIR}/"*) t="${TMPDIR:-/tmp}/${t#\$\{TMPDIR\}}" ;;
  esac
  case "$t" in
    *\$*|*\`*) block "unresolvable-write-target" "$op to '$t' by $WHO" "write targets containing unexpanded variables cannot be checked against the ownership map" "Use a literal path you own, or literal scratch space (/tmp, /private/tmp, /var/folders, \$TMPDIR)" ;;
  esac
  [ -x "$OWNERSHIP" ] || block "ownership-hook-missing" "$op to '$t'" "enforce-ownership.sh is missing or not executable; failing closed" "factory-engineer"
  owner="$(CLAUDE_PROJECT_DIR="$PROJ" "$OWNERSHIP" --owner-of "$t" "$base")"
  case "$owner" in
    SCRATCH) return 0 ;;
    NONASCII)
      block "non-ascii-path" "$op to '$t' by $WHO" "a write path with a non-ASCII byte is denied: on the case-insensitive APFS volume some non-ASCII spellings open ASCII files (docs/agent<LONG S>.md opens docs/agents.md), so the ownership map cannot be applied to them (round 7, fail closed)" "Use the plain ASCII path" ;;
    OUTSIDE|SENSITIVE|CLAUDE_CONFIG)
      block "outside-repo-write" "$op to '$t' (class: $owner) by $WHO" "writes outside the repository are default-deny except the disposable scratch roots /tmp, /private/tmp, /var/folders and \$TMPDIR; Claude and agent configuration (~/.claude/**, ~/.claude.json, any .claude directory) and credential or shell-startup files are never writable, even through a symlink from a scratch root (round 6, finding 8)" "Write scratch output under /tmp or \$TMPDIR; anything else needs human approval" ;;
    deploy-engineer)
      block "record-create-via-helper" "$op to release/deployment record path '$t' by $WHO" "records under reports/releases/** and reports/deployments/** are created only with the exclusive-create --create-record helper and are never overwritten; shell and AWS-download writes into them are denied (round 6, finding 7)" "deploy-engineer: download to scratch, then .claude/hooks/guard-dangerous.sh --create-record <reports/...> --from <scratch file>" ;;
    "$AGENT") [ -n "$AGENT" ] && return 0 ;;
    EVIDENCE) [ -z "$AGENT" ] && return 0 ;;
    GENERATED)
      case "$tl" in *last-test-run*) ;; *) case "$op" in rm|rmdir) return 0 ;; esac ;; esac ;;
  esac
  local route="$owner via the orchestrator (see docs/agents.md ownership map)"
  case "$owner" in
    UNOWNED) route="No owner: write scratch output under \$TMPDIR, or ask the orchestrator to route a factory-engineer ownership amendment" ;;
    GENERATED|NOWRITER|HUMAN|SENSITIVE|EVIDENCE|LEDGER) route="$owner path: see docs/agents.md section 2; no shell writes by $WHO" ;;
  esac
  block "bash-write-ownership" "$op to '$t' (owner: $owner) by $WHO" "one writer per artifact; shell writes are fenced like Write/Edit (the test marker .claude/.last-test-run is written only by sbt markTestRun)" "$route"
}

check_write_targets_segment() { # $1 raw segment; uses W
  local seg="$1" n i cmd tok targets="" last="" first_skipped=0 inplace=0
  # Redirection targets.
  local cleaned wt_nr
  xf_run wt_nr normalize_redirs "$seg"
  xf_run cleaned noquotes "$wt_nr"
  for tok in $(printf '%s\n' "$cleaned" | grep -Eo '>{1,2}[[:space:]]*[^[:space:]<>|;&]+' | sed -E 's/^>+[[:space:]]*//'); do
    check_target "$tok" "redirect"
  done
  n=${#W[@]}
  [ "$n" -gt 0 ] || return 0
  cmd="${W[0]##*/}"
  case "$cmd" in
    tee|rm|rmdir|touch|unlink|shred)
      i=1; while [ "$i" -lt "$n" ]; do check_target "${W[$i]}" "$cmd"; i=$((i+1)); done ;;
    chmod|chown|chgrp)
      i=1; while [ "$i" -lt "$n" ]; do
        tok="${W[$i]}"
        case "$tok" in -*) ;; *) if [ "$first_skipped" -eq 0 ]; then first_skipped=1; else check_target "$tok" "$cmd"; fi ;; esac
        i=$((i+1)); done ;;
    truncate)
      i=1; while [ "$i" -lt "$n" ]; do
        tok="${W[$i]}"
        case "$tok" in -s|-r) i=$((i+1)) ;; -*) ;; *) check_target "$tok" "$cmd" ;; esac
        i=$((i+1)); done ;;
    cp|mv|install|ln|rsync|ditto|scp)
      i=1; while [ "$i" -lt "$n" ]; do case "${W[$i]}" in -*) ;; *) last="${W[$i]}" ;; esac; i=$((i+1)); done
      [ -n "$last" ] && check_target "$last" "$cmd"
      if [ "$cmd" = "mv" ]; then
        i=1; while [ "$i" -lt "$n" ]; do case "${W[$i]}" in -*) ;; *) [ "${W[$i]}" != "$last" ] && check_target "${W[$i]}" "mv-source" ;; esac; i=$((i+1)); done
      fi ;;
    sed|gsed|perl)
      i=1; while [ "$i" -lt "$n" ]; do case "${W[$i]}" in -i*|--in-place*|-pi*|-*i) inplace=1 ;; esac; i=$((i+1)); done
      if [ "$inplace" -eq 1 ]; then
        i=1; while [ "$i" -lt "$n" ]; do
          tok="${W[$i]}"
          case "$tok" in
            -e|-f) i=$((i+1)); first_skipped=1 ;;
            -*) ;;
            *) if [ "$first_skipped" -eq 0 ]; then first_skipped=1; else check_target "$tok" "$cmd -i"; fi ;;
          esac
          i=$((i+1)); done
      fi ;;
    dd)
      i=1; while [ "$i" -lt "$n" ]; do case "${W[$i]}" in of=*) check_target "${W[$i]#of=}" "dd" ;; esac; i=$((i+1)); done ;;
    git) check_git_output_targets ;;
    aws) check_aws_local_targets ;;
  esac
}

# Round 6 (finding 6): git options that write files are writes, for every
# caller: --output=<file> (diff/log/show/format-patch/...) and every
# abbreviation git accepts (--o, --ou, --out, --outp, ... of --output and
# --output-directory), -o <dir|file> for format-patch and archive, and
# format-patch without -o/--stdout (writes NNNN-*.patch into the working
# directory). Targets are resolved against git -C <dir> when it is given and
# go through check_target (ownership, test marker, records, outside-repo).
GIT_OUT_RE='^--o(u(t(p(u(t(-(d(i(r(e(c(t(o(r(y)?)?)?)?)?)?)?)?)?)?)?)?)?)?)?$'
check_git_output_targets() { # uses W
  local n i tok k base="$CWD" sub="" sub_i stdout=0 outdir=0 next_lc
  n=${#W[@]}
  i=1
  while [ "$i" -lt "$n" ]; do
    case "${W[$i]}" in
      -C) base="${W[$((i+1))]:-}"; case "$base" in /*) ;; *) base="$CWD/$base" ;; esac; i=$((i+2)) ;;
      -c|--git-dir|--work-tree|--namespace|--exec-path) i=$((i+2)) ;;
      -*) i=$((i+1)) ;;
      *) lcx sub "${W[$i]}"; break ;;
    esac
  done
  [ -n "$sub" ] || return 0
  sub_i=$i
  i=$((sub_i+1))
  while [ "$i" -lt "$n" ]; do
    tok="${W[$i]}"
    case "$tok" in
      --) break ;;
      --stdout) stdout=1 ;;
      --*=*) k="${tok%%=*}"
             if printf '%s\n' "$k" | grep -Eq -- "$GIT_OUT_RE"; then outdir=1; check_target "${tok#*=}" "git $sub ${k}=" "$base"; fi ;;
      --*) if printf '%s\n' "$tok" | grep -Eq -- "$GIT_OUT_RE"; then outdir=1; check_target "${W[$((i+1))]:-}" "git $sub $tok" "$base"; i=$((i+1)); fi ;;
      -o) case "$sub" in format-patch|archive) outdir=1; check_target "${W[$((i+1))]:-}" "git $sub -o" "$base"; i=$((i+1)) ;; esac ;;
      -o?*) case "$sub" in format-patch|archive) outdir=1; check_target "${tok#-o}" "git $sub -o" "$base" ;; esac ;;
    esac
    i=$((i+1))
  done
  if [ "$sub" = "format-patch" ] && [ "$stdout" -eq 0 ] && [ "$outdir" -eq 0 ]; then
    check_target "$base/0001-format-patch-output.patch" "git format-patch (writes NNNN-*.patch into the working directory)" "$base"
  fi
  lcx next_lc "${W[$((sub_i+1))]:-}"
  if [ "$sub" = "bundle" ] && [ "$next_lc" = "create" ]; then
    check_target "${W[$((sub_i+2))]:-}" "git bundle create" "$base"
  fi
}

# Round 6 (finding 7): AWS CLI commands that write local files.
#   - aws s3 cp|mv|sync: exactly two operands are required (fail closed
#     otherwise); a destination that is not s3:// and not '-' is a local write;
#   - any other operation: AWS CLI positional arguments after the operation are
#     streaming output files (s3api get-object OUTFILE, lambda invoke OUTFILE,
#     ...), so a trailing word that is not an option value is a local write;
#     --outfile / --output-file / --output-template-file / --output-dir values
#     are local writes too.
# Every local write goes through check_target: ownership, outside-repo default
# deny, and the record rule (reports/releases/** and reports/deployments/**
# are never written this way, by anyone).
AWS_S3_BOOL=" --recursive --dryrun --quiet --only-show-errors --no-progress --follow-symlinks --no-follow-symlinks --no-guess-mime-type --force-glacier-transfer --ignore-glacier-warnings --exact-timestamps --size-only --delete --no-overwrite --debug --no-verify-ssl --no-paginate --no-sign-request --no-cli-pager --no-cli-auto-prompt --cli-auto-prompt "
check_aws_local_targets() { # uses W
  local n i svc verb tok ops=() last prev dst_lc
  n=${#W[@]}
  i=1
  while [ "$i" -lt "$n" ]; do
    tok="${W[$i]}"
    case "$tok" in
      --debug|--no-verify-ssl|--no-paginate|--no-sign-request|--no-cli-pager|--no-cli-auto-prompt|--cli-auto-prompt) i=$((i+1)) ;;
      --*=*) i=$((i+1)) ;;
      --*) i=$((i+2)) ;;
      *) break ;;
    esac
  done
  lcx svc "${W[$i]:-}"; lcx verb "${W[$((i+1))]:-}"
  [ -n "$svc" ] && [ -n "$verb" ] || return 0
  i=$((i+2))
  if [ "$svc" = "s3" ] && { [ "$verb" = "cp" ] || [ "$verb" = "mv" ] || [ "$verb" = "sync" ]; }; then
    while [ "$i" -lt "$n" ]; do
      tok="${W[$i]}"
      case "$tok" in
        --*=*) ;;
        --*) case "$AWS_S3_BOOL" in *" $tok "*) ;; *) i=$((i+1)) ;; esac ;;
        *) ops[${#ops[@]}]="$tok" ;;
      esac
      i=$((i+1))
    done
    if [ "${#ops[@]}" -ne 2 ]; then
      block "aws-unresolvable-destination" "aws s3 $verb with ${#ops[@]} operand(s) by $WHO" "the local destination of an S3 transfer must be identifiable (exactly a source and a destination); otherwise it could overwrite repository files or records (round 6, finding 7; fail closed)" "Spell the transfer plainly: aws s3 $verb <src> <dst>"
    fi
    lcx dst_lc "${ops[1]}"
    case "$dst_lc" in s3://*|-) ;; *) check_target "${ops[1]}" "aws s3 $verb (local destination)" ;; esac
    return 0
  fi
  [ "$svc" = "s3" ] && return 0              # ls, presign, mb, rb, website: no local file
  prev=""; last=""
  while [ "$i" -lt "$n" ]; do
    tok="${W[$i]}"
    case "$tok" in
      --outfile=*|--output-file=*|--output-template-file=*|--output-dir=*) check_target "${tok#*=}" "aws $svc $verb ${tok%%=*}" ;;
      --outfile|--output-file|--output-template-file|--output-dir) check_target "${W[$((i+1))]:-}" "aws $svc $verb $tok" ;;
    esac
    prev="$last"; last="$tok"
    i=$((i+1))
  done
  case "$last" in ""|--*|s3://*|-) return 0 ;; esac
  # A trailing multi-value option entry (--instance-ids i-1 i-2) is not a file;
  # only words that look like paths (/, ., ~) are treated as output files.
  case "$last" in */*|*.*|"~"*) ;; *) return 0 ;; esac
  case "$prev" in
    --no-*|--debug|--dry-run|--no-dry-run|--cli-auto-prompt) check_target "$last" "aws $svc $verb (output file)" ;;
    --*) ;;                                   # value of an option
    *) check_target "$last" "aws $svc $verb (output file)" ;;
  esac
}

# Record-overwrite scan (round 3; Phase 13 carry-forward). Scripts that touch
# reports/releases/** or reports/deployments/** must create records exclusively.
# Static, best-effort, per script file (comments already removed, lowercased):
#   "record lines" are lines that mention reports/(releases|deployments), or a
#   variable assigned (directly or through other such variables, 4 rounds) from
#   one, or a for-loop variable over one;
#   - a record line may not contain an overwrite-capable operation: >| (clobber
#     override), >> (append), tee, cp, mv, install, rsync, ditto, scp, ln, dd,
#     truncate, touch, rm, unlink, shred, chmod, sed -i/--in-place, perl,
#     python, node or ruby (aws s3 cp/sync whose record path is the source and
#     whose destination is s3:// is an upload, and is allowed);
#   - if a record line uses '>' (after dropping fd duplications and /dev/null),
#     the script must enable noclobber (set -C / set -o noclobber) and must never
#     disable it (set +C / set +o noclobber);
#   - a script that cd/pushd's into a record directory is held to both rules on
#     every line.
# Record creation through the --create-record helper is always acceptable. This
# cannot see writes made through function arguments, eval, sourced files or
# programs; Phase 13 code review remains the real control (docs/agents.md s.11).
REC_RE='reports/(releases|deployments)'
REC_OVERWRITE_RE='>\||>>|\btee\b|\bcp\b|\bmv\b|\binstall\b|\brsync\b|\bditto\b|\bscp\b|\bln\b|\bdd\b|\btruncate\b|\btouch\b|\brm\b|\bunlink\b|\bshred\b|\bchmod\b|\bg?sed\b[^|;&]*[[:space:]](-[a-z]*i|--in-place)|--in-place|\bperl\b|\bpython[0-9.]*\b|\bnode\b|\bruby\b'
check_record_writes() { # $1 lowercased script content without comment lines
  local c="$1" ref vars new round line l2 cdinto=0 needs_nc=0 rw_nr rw_nq
  has "$REC_RE" "$c" || return 0
  vars=""
  round=0
  while [ "$round" -lt 4 ]; do
    ref="$REC_RE"
    [ -n "$vars" ] && ref="$REC_RE|\\$\\{?($vars)([^a-z0-9_]|$)"
    new="$( { printf '%s\n' "$c" | grep -Eo -- "(^|[^a-z0-9_])[a-z_][a-z0-9_]*=(\"[^\"]*|'[^']*|[^[:space:];&|]*)($ref)" | sed -E 's/^[^a-z_]?([a-z_][a-z0-9_]*)=.*/\1/'
              printf '%s\n' "$c" | grep -Eo -- "\\bfor[[:space:]]+[a-z_][a-z0-9_]*[[:space:]]+in[[:space:]][^;]*($ref)" | sed -E 's/^for[[:space:]]+([a-z_][a-z0-9_]*).*/\1/'; } \
      | grep -Ev '^(if|then|else|fi|do|done|for|in|while|until|case|esac)?$' | sort -u | tr '\n' '|' | sed 's/|$//')"
    [ "$new" = "$vars" ] && break
    vars="$new"
    round=$((round+1))
  done
  ref="$REC_RE"
  [ -n "$vars" ] && ref="$REC_RE|\\$\\{?($vars)([^a-z0-9_]|$)"
  if has "(^|[;&|(\`[:space:]])(cd|pushd)[[:space:]]+[\"']?[^[:space:];&|]*($ref)" "$c"; then cdinto=1; fi
  while IFS= read -r line; do
    [ -n "$line" ] || continue
    if [ "$cdinto" -eq 0 ] && ! has "$ref" "$line"; then continue; fi
    xf_run rw_nr normalize_redirs "$line"
    xf_run l2 strip_devnull "$rw_nr"
    if has '\baws[[:space:]]+s3[[:space:]]+(cp|sync)\b' "$l2" && has "($ref)[^[:space:]]*[\"']?[[:space:]]+[\"']?s3://" "$l2"; then
      l2="$(printf '%s' "$l2" | sed -E 's/aws[[:space:]]+s3[[:space:]]+(cp|sync)([[:space:]])/aws s3 upload\2/')"
    fi
    if has "$REC_OVERWRITE_RE" "$l2"; then
      block "record-overwrite-risk" "overwrite-capable operation on a release/deployment record line: $(printf '%s' "$line" | cut -c1-160)" "records under reports/releases/** and reports/deployments/** are create-only; scripts create them with the --create-record helper or a '>' redirect under set -C (noclobber), never >|, >>, tee, cp, mv, install, rsync, ln, dd, truncate, touch, rm, chmod, sed -i or an interpreter" "infra-engineer fixes the script (Phase 13 carry-forward, docs/agents.md section 11); code-reviewer checks it"
    fi
    xf_run rw_nq noquotes "$l2"
    if has '>' "$rw_nq"; then needs_nc=1; fi
  done <<EOF
$c
EOF
  if has '(^|[;&|[:space:]])set[[:space:]]+(\+[a-z]*c|\+o[[:space:]]+noclobber)' "$c"; then
    block "record-overwrite-risk" "script disables noclobber (set +C / set +o noclobber) and touches release/deployment records" "noclobber is what makes a '>' record create exclusive" "infra-engineer fixes the script (Phase 13 carry-forward)"
  fi
  if [ "$needs_nc" -eq 1 ] && ! has '(^|[;&|[:space:]])set[[:space:]]+(-[a-z]*c[a-z]*|-o[[:space:]]+noclobber)([[:space:]]|$|;)' "$c"; then
    block "record-overwrite-risk" "script redirects '>' on a release/deployment record line without set -C (noclobber)" "without noclobber a '>' redirect truncates an existing record; with set -C bash refuses to open an existing file (exclusive create)" "infra-engineer fixes the script (Phase 13 carry-forward); or use .claude/hooks/guard-dangerous.sh --create-record"
  fi
}

# Script execution policy. Prints nothing; blocks on violation.
scan_script_content() { # $1 rel path, $2 file path, $3 depth
  local rel="$1" f="$2" depth="$3" content nested nf ss_segs raw_content
  [ -f "$f" ] || return 0
  case "$rel" in .claude/hooks/*) return 0 ;; esac
  case "$rel" in /*) case "$rel" in *.sh|*.bash) ;; *) return 0 ;; esac ;; esac
  # Round 7 (finding B): no grep -I. In a UTF-8 locale grep -I treated a script
  # holding invalid UTF-8 as binary and returned nothing, so the scan was
  # skipped. NUL bytes are dropped and every other byte is scanned (C locale).
  raw_content="$(tr -d '\000' < "$f" 2>/dev/null | grep -v '^[[:space:]]*#')"
  lcx content "$raw_content"
  CONTEXT="inside script $rel: "
  check_terraform "$content"
  check_aws_destructive "$content"
  check_db "$content"
  check_disk "$content"
  check_record_writes "$content"
  local line
  tok_run ss_segs segments "$content"
  while IFS= read -r line; do
    set_words "$line"; check_rm_segment
    W_RAW="$line"; check_git_segment 0
  done <<EOF
$ss_segs
EOF
  CONTEXT=""
  if [ "$depth" -lt 1 ]; then
    for nested in $(printf '%s\n' "$content" | grep -Eo 'scripts/[a-z0-9_.-]+\.(sh|bash)' | sort -u); do
      nf="$PROJ/$nested"
      scan_script_content "$nested" "$nf" $((depth+1))
    done
  fi
}

# env_arg_parse (environment configuration gate, 2026-11-27; replaces the
# round 9 env_arg_of). The environment of a script invocation, taken from the
# script's own arguments ($@), computed before scan_script_content (which
# overwrites W). Sets:
#   ENV_ARG      the value of the single explicit --env <env> / --env=<env>
#                (empty when there is none);
#   ENV_ERR      non-empty when the environment argument is ambiguous;
#   ENV_LOCALISH 1 when any environment selector word names local or emulator.
# Only the exact lowercase forms '--env <env>' and '--env=<env>' are accepted
# (human authorization: "Use --env <env> as the explicit environment
# argument"). Removed from the round 9 helper, because each could let a word
# that is not the environment satisfy APPROVED_ENVS once it is non-empty:
#   - the fallback to the first non-option word (a plan path, a URL, or a word
#     equal to 'local' would have been taken as the environment);
#   - '-e' and '--environment'. They are not the approved convention, and a
#     script could still honour them, so they are refused (ENV_ERR) rather than
#     ignored: '-e X', '-eX', '--environment X', and every prefix of
#     --environment that getopt_long could abbreviate (--e, --en, --envi, ...).
# ENV_ERR (fail closed) is also set for: more than one --env (even with the same
# value); --env with no value or an empty value; a value that is not
# [a-z][a-z0-9-]* (so $X, ${X}, backquotes, globs, braces, quotes left after
# de-quoting and upper case are refused); an --env spelled in another case
# (--ENV); an --env after a bare '--'; and another argument word, or the value
# of an --opt=value word, equal to an environment name (local, emulator,
# course, persistent) that differs from the --env value.
# Repair round (review finding 2): ENV_ERR is also set when ANY argument word
# contains '$', a backquote, '*', '?', '[', ']', '{' or '}'. The words are
# de-quoted, so the shell may still expand such a word after the guard has
# looked at it ({--env,persistent} becomes '--env persistent'; $X set earlier in
# the command; a glob matching a planted file named --env=persistent). Quoted
# literal forms are refused too (fail closed). When such a word is present and
# any argument mentions local, emulator or env, ENV_LOCALISH is set as well, so
# the local/emulator isolation check runs for every caller.
ENV_NAMES_KNOWN="local emulator course persistent"
env_err() { ENV_ERR="${ENV_ERR:+$ENV_ERR; }$1"; }
env_arg_parse() { # $@ = the script's arguments
  local tok tl key v="" vl nxt cnt=0 ddash=0 posnames="" expw=0 envish=0
  ENV_ARG=""; ENV_ERR=""; ENV_LOCALISH=0
  while [ "$#" -gt 0 ]; do
    tok="$1"; shift
    case "$tok" in
      *'$'*|*'`'*|*'*'*|*'?'*|*'['*|*']'*|*'{'*|*'}'*)
        expw=1
        env_err "argument word '$tok' contains an expansion, glob or brace character that the shell could turn into other arguments" ;;
    esac
    if [ "$tok" = "--" ]; then ddash=1; continue; fi
    lcx tl "$tok"
    case "$tl" in *local*|*emulator*|*env*) envish=1 ;; esac
    key="${tl%%=*}"
    case "$key" in
      --env)
        cnt=$((cnt+1))
        [ "$ddash" -eq 1 ] && env_err "--env after '--'"
        case "$tok" in
          --env=*) v="${tok#--env=}" ;;
          --env)
            if [ "$#" -gt 0 ]; then v="$1"; shift; else v=""; fi ;;
          *) v="${tok#*=}"; [ "$v" = "$tok" ] && v=""
             env_err "'$tok' is not spelled exactly --env" ;;
        esac
        lcx vl "$v"
        case " local emulator " in *" $vl "*) ENV_LOCALISH=1 ;; esac ;;
      --e|--en|--envi|--envir|--enviro|--environ|--environm|--environme|--environmen|--environment|-e|-e?*)
        env_err "environment selector '$tok' is not the approved form --env <env>"
        case "$tok" in
          *=*) nxt="${tl#*=}" ;;
          -e) nxt="${1:-}"; lcx nxt "$nxt" ;;
          -e?*) nxt="${tl#-e}" ;;
          *) nxt="${1:-}"; lcx nxt "$nxt" ;;
        esac
        case " local emulator " in *" $nxt "*) ENV_LOCALISH=1 ;; esac ;;
      *)
        case "$tl" in
          -*=*) vl="${tl#*=}" ;;
          -*) vl="" ;;
          *) vl="$tl" ;;
        esac
        if [ -n "$vl" ]; then
          case " $ENV_NAMES_KNOWN " in *" $vl "*) posnames="$posnames $vl" ;; esac
        fi ;;
    esac
  done
  if [ "$cnt" -gt 1 ]; then
    env_err "--env given $cnt times"
  elif [ "$cnt" -eq 1 ]; then
    if [ -z "$v" ]; then
      env_err "--env has an empty value"
    else
      # Shell patterns, not [[ =~ ]]: a pattern cannot fail to compile
      # (review finding 5).
      case "$v" in
        [a-z]*) case "$v" in *[!a-z0-9-]*) env_err "--env value '$v' is not a plain lowercase name (expansion, glob, brace, quote or upper case)" ;; esac ;;
        *) env_err "--env value '$v' is not a plain lowercase name (expansion, glob, brace, quote or upper case)" ;;
      esac
    fi
  fi
  for vl in $posnames; do
    [ "$vl" = "$v" ] && [ "$cnt" -eq 1 ] && continue
    env_err "argument word '$vl' names an environment other than the --env value"
    case "$vl" in local|emulator) ENV_LOCALISH=1 ;; esac
  done
  if [ "$expw" -eq 1 ] && [ "$envish" -eq 1 ]; then ENV_LOCALISH=1; fi
  if [ "$cnt" -eq 1 ] && [ -z "$ENV_ERR" ]; then ENV_ARG="$v"; fi
  return 0
}

# check_local_isolation (environment configuration gate, 2026-11-27; repaired
# after review findings 3-5): a script invocation whose environment selector
# names local or emulator must not be able to reach real AWS through anything
# the same Bash command sets or names. Applies to every caller (main session
# included). Denied (local-env-real-aws, fail closed):
#   Text checks, on the lowercased raw text and on the lowercased text with
#   quotes and backslashes removed (newlines read as spaces):
#   - any AWS_* variable name other than AWS_REGION, AWS_DEFAULT_REGION and
#     AWS_ENDPOINT_URL / AWS_ENDPOINT_URL_<SERVICE> (so AWS_PROFILE,
#     AWS_DEFAULT_PROFILE, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY,
#     AWS_SESSION_TOKEN, AWS_SHARED_CREDENTIALS_FILE, AWS_CONFIG_FILE,
#     AWS_ROLE_ARN, AWS_WEB_IDENTITY_TOKEN_FILE, AWS_CONTAINER_*,
#     AWS_IGNORE_CONFIGURED_ENDPOINT_URLS, SCHOLARCHAIN_AWS_READONLY_PROFILE,
#     ... are all refused);
#   - the substrings 'profile', 'credential', 'role-arn'/'role_arn'/'rolearn',
#     'sso' as a word or with '_'/'-', and a '.aws' path component, in any
#     spelling ({--profile,prod}, --pro''file and --pro\file all contain
#     'profile' once braces are refused and quotes removed; finding 3);
#   - an aws CLI invocation, also by path (/opt/homebrew/bin/aws; finding 4).
#   Word checks, on the de-quoted, lowercased words of the whole command
#   (finding 3):
#   - a word containing '$', a backquote, '*', '?', '[', ']', '{' or '}',
#     unless it is exactly a loopback URL (http://[::1]:4566);
#   - an 'endpoint' word: its value (after '=', or else the next word) must be
#     exactly http(s)://localhost, 127.d.d.d or [::1], an optional :port and an
#     optional /path of [a-z0-9._~/-] characters. Whitespace, '@', '?', '#',
#     another host, a missing value or anything else is refused;
#   - every other word containing '://' (or its value after '=') must be such
#     a loopback URL too.
# Every [[ =~ ]] goes through li_re: a regex that fails to compile returns 2,
# which denies (tokenizer-failure) instead of counting as "no match"
# (finding 5). The tokenizer runs through tok_run (fail closed).
# This is a static, best-effort layer over the command text. It cannot see the
# session's inherited environment, ~/.aws/config, or what the script itself
# does. The primary control is in the Phase 13 scripts (docs/agents.md
# section 11).
LI_AWSVAR_RE='aws_[a-z0-9_]+'
LI_SELECTOR_RE='(profile|credential|role[-_]?arn|(^|[^a-z0-9])sso([^a-z0-9]|$)|[_-]sso|sso[_-]|\.aws([^a-z0-9_-]|$))'
LI_AWSCLI_RE='(^|[;&|(`[:space:]/])aws([[:space:];&|)`]|$)'
LI_URL_RE='^https?://(localhost|127\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}|\[::1\])(:[0-9]{1,5})?(/[a-z0-9._~/-]*)?$'
li_re() { # $1 text, $2 regex; 0 = match, 1 = no match; a regex error denies
  local li_rc
  [[ "$1" =~ $2 ]]; li_rc=$?
  if [ "$li_rc" -gt 1 ]; then
    block "tokenizer-failure" "local/emulator isolation regex error (status $li_rc) by $WHO" "the regex could not be evaluated, so the check cannot decide (fail closed; review finding 5)" "factory-engineer (hook defect)"
  fi
  return "$li_rc"
}
li_url_ok() { # $1 word (lowercased); 0 = exactly a loopback URL
  li_re "$1" "$LI_URL_RE"
}
check_local_isolation() { # $1 script label
  local t rest m why="" li_toks w want=0 val pre
  # Repair 02 (review-02 item 1): words are read line by line, so a newline
  # could split an endpoint value ('http://localhost:4566<newline>@host') and
  # hide its second line. A local or emulator command must be one line.
  case "$CMD" in
    *$'\n'*|*$'\r'*) why="the command spans more than one line, so a value split across lines cannot be checked" ;;
  esac
  for t in "$CMD_LC" "$CMD_DEOB"; do
    [ -n "$why" ] && break
    t="${t//$'\n'/ }"
    rest="$t"
    while li_re "$rest" "$LI_AWSVAR_RE"; do
      m="${BASH_REMATCH[0]}"
      case "$m" in
        aws_region|aws_default_region|aws_endpoint_url|aws_endpoint_url_*) ;;
        *) why="it names the AWS variable '$m'"; break 2 ;;
      esac
      rest="${rest#*"$m"}"
    done
    if li_re "$t" "$LI_SELECTOR_RE"; then why="it names a profile, credential, role or SSO selector ('${BASH_REMATCH[1]}')"; break; fi
    if li_re "$t" "$LI_AWSCLI_RE"; then why="it also runs the aws CLI, which would use the session's real credentials and endpoint"; break; fi
  done
  if [ -z "$why" ]; then
    tok_run li_toks tokenize "$CMD"
    lcx li_toks "$li_toks"
    while IFS= read -r w; do
      if [ "$want" -eq 1 ]; then
        want=0
        if ! li_url_ok "$w"; then why="the endpoint value '$w' is not exactly a loopback URL (http(s)://localhost, 127.x.x.x or [::1], optional :port and /path)"; break; fi
        continue
      fi
      case "$w" in
        *endpoint*)
          case "$w" in
            *=*) val="${w#*=}"
                 if ! li_url_ok "$val"; then why="the endpoint value '$val' is not exactly a loopback URL (http(s)://localhost, 127.x.x.x or [::1], optional :port and /path)"; break; fi ;;
            *) want=1 ;;
          esac
          continue ;;
        *://*)
          pre="${w%%://*}"
          case "$pre" in *=*) val="${w#*=}" ;; *) val="$w" ;; esac
          if ! li_url_ok "$val"; then why="the URL '$val' is not a loopback URL"; break; fi
          continue ;;
      esac
      case "$w" in
        *'$'*|*'`'*|*'*'*|*'?'*|*'['*|*']'*|*'{'*|*'}'*)
          why="the word '$w' contains an expansion, glob or brace character, so the guard cannot tell what the shell will pass"; break ;;
      esac
    done <<EOF
$li_toks
EOF
    if [ -z "$why" ] && [ "$want" -eq 1 ]; then why="an endpoint option has no value"; fi
  fi
  if [ -n "$why" ]; then
    block "local-env-real-aws" "$1 with a local or emulator environment, by $WHO: $why" "local and emulator runs must not be able to target real AWS accounts or services by accident (human authorization 2026-11-27); a real profile, credential, role, non-loopback endpoint or URL, an expandable word, or an aws CLI call in the same command could do that, so it is denied (fail closed)" "Run local/emulator scripts with no AWS profile, credential or endpoint settings in the command (the Phase 13 script forces loopback and dummy credentials); real AWS work uses --env course through the approved gates"
  fi
}

# ------------------------------------------------------ shell invocations
# Round 9 (MEDIUM 1, LOW 2): bash, sh, zsh, dash and ksh invocations, for EVERY
# caller (main session and every agent), not only the strict fences. Observed
# with the real /bin/bash 3.2 and /bin/sh in scratch (round 9 canary suite):
#   - only "SHELL -n FILE..." is syntax-only. Option words after -n can turn
#     execution back on: "-n +n F", "-n +o noexec F" and "-n +n -c CMD" ran;
#   - "+c CMD" runs CMD like "-c CMD"; -o/+o and -O/+O take the next word;
#     --rcfile and --init-file take the next word; "--", "-" and "+" end options;
#     "+x F", "-o posix F", "-x F", "-- F" run F;
#   - "SHELL < F" and "SHELL <<< CMD" run the redirected text.
# Syntax-only form: SHELL -n followed only by literal operands. This is the
# round 8 strict-fence rule, now applied to every caller: no operand that
# begins with '-', '+' or '~', and no '$', backquote, '*', '?', '[', ']', '{'
# or '}', quoted or not (W is de-quoted, so both forms are refused). Any other
# word after "-n" is denied (syntax-check-operands).
# Every other form is treated as execution. The options are parsed as the
# shell parses them; a -c command string is checked like a top-level command
# (check_shell_payload); the script operand goes through the script scan and
# the operator and environment policy (script_policy). An option the parser
# does not know, a variable, glob or brace in an option word, option value or
# script operand, or a script read from a redirect is denied
# (shell-operand-ambiguous; fail closed).
SH_DEPTH=0
lit_operand_ok() { # $1 word; 0 = a literal path the shell cannot turn into an option
  case "$1" in
    -*|+*|"~"*) return 1 ;;
    *'$'*|*'`'*|*'*'*|*'?'*|*'['*|*']'*|*'{'*|*'}'*) return 1 ;;
  esac
  return 0
}
sh_word_unresolvable() { # $1 word; 0 = expansion could change it ($, backquote, glob, brace)
  case "$1" in *'$'*|*'`'*|*'*'*|*'?'*|*'['*|*']'*|*'{'*|*'}'*) return 0 ;; esac
  return 1
}
sh_ambiguous() { # $1 shell, $2 detail
  block "shell-operand-ambiguous" "$1 invocation by $WHO: $2" "the guard must know which script or command a shell runs before it can apply the script scan, the scripts/cleanup.sh human-only rule and the operator and environment policy; an option it cannot parse, a variable, glob or brace in an option word, option value or script operand, or a script read from a redirect or here-string fails closed (round 9, LOW 2)" "Spell the script path literally (for example: bash scripts/check.sh), or route the work to the script's designated operator through the orchestrator"
}
sh_parse_fail() { # $1 shell; after sh_parse set SH_ERR (round 10)
  if [ "${SH_RC:-0}" -eq 1 ]; then
    block "shell-startup-file" "$1 invocation by $WHO: $SH_ERR" "an interactive shell runs the file named by --rcfile or --init-file before anything else (real bash 3.2: 'bash --rcfile F -i' ran F), so the file would bypass the script scan, the scripts/cleanup.sh human-only rule and the operator and environment policy; these options are denied for every caller (round 10, finding 1; fail closed)" "Run the script directly (for example: bash scripts/check.sh), or route the work to the script's designated operator through the orchestrator"
  fi
  sh_ambiguous "$1" "$SH_ERR"
}
sh_expand_known() { # $1 word; prints it with a leading $CLAUDE_PROJECT_DIR, $HOME, $TMPDIR (plain or braced) or ~ replaced
  local w="$1" t="${TMPDIR:-}"
  t="${t%/}"
  case "$w" in
    '$CLAUDE_PROJECT_DIR'|'$CLAUDE_PROJECT_DIR/'*) w="$PROJ${w:19}" ;;
    '${CLAUDE_PROJECT_DIR}'|'${CLAUDE_PROJECT_DIR}/'*) w="$PROJ${w:21}" ;;
    '$HOME'|'$HOME/'*) w="$HOME${w:5}" ;;
    '${HOME}'|'${HOME}/'*) w="$HOME${w:7}" ;;
    '$TMPDIR'|'$TMPDIR/'*) [ -n "$t" ] && w="$t${w:7}" ;;
    '${TMPDIR}'|'${TMPDIR}/'*) [ -n "$t" ] && w="$t${w:9}" ;;
    "~") w="$HOME" ;;
    "~/"*) w="$HOME/${w:2}" ;;
  esac
  printf '%s' "$w"
}
# sh_strip_redirs: copy SW into SA without redirection words (and without the
# target word of a bare operator such as '<' or '>'). SH_STDIN=1 when standard
# input comes from a file or a here-string. A here-document's lines are
# separate segments of the command, which the caller checks one by one.
# Limit: W is de-quoted, so a quoted word that looks like an operator ('<')
# is treated as a redirection too.
sh_strip_redirs() {
  local j=0 n=${#SW[@]} w
  SA=(); SH_STDIN=0
  while [ "$j" -lt "$n" ]; do
    w="${SW[$j]}"
    case "$w" in
      '<<<'|[0-9]'<<<') SH_STDIN=1; j=$((j+2)); continue ;;
      '<<<'*|[0-9]'<<<'*) SH_STDIN=1 ;;
      '<<'|'<<-'|[0-9]'<<'|[0-9]'<<-') j=$((j+2)); continue ;;
      '<<'*|[0-9]'<<'*) ;;
      '<'|'<>'|[0-9]'<'|[0-9]'<>') SH_STDIN=1; j=$((j+2)); continue ;;
      '<'*|[0-9]'<'*) SH_STDIN=1 ;;
      '>'|'>>'|'>|'|[0-9]'>'|[0-9]'>>'|[0-9]'>|') j=$((j+2)); continue ;;
      '>'*|[0-9]'>'*) ;;
      *) SA[${#SA[@]}]="$w" ;;
    esac
    j=$((j+1))
  done
}
# sh_parse: the one shell-option parser (round 9), used by
# check_shell_invocation and resolve_segment. Input: SA (SA[0] is the shell,
# redirections already removed). Output: SH_I = index of the first operand
# (>= ${#SA[@]} when there is none), SH_C=1 for -c or +c, SH_S=1 for -s, and
# SH_ERR = the reason when the options cannot be parsed (empty otherwise).
# Short options may be combined and '+'-prefixed; each 'o' or 'O' letter
# takes the next word; "--", "-" and a lone "+" end the options (real bash
# 3.2: 'bash + F' ran F). Letters: the bash 3.2 invocation and set options.
# Round 10 (finding 1): --rcfile and --init-file (and their '=' spellings)
# are denied outright: with -i the shell runs the named file, which round 9
# skipped instead of passing to the script policy (real bash 3.2: 'bash
# --rcfile F -i' ran F). SH_RC=1 marks this case; SH_ERR is set too, so every
# caller of sh_parse fails closed.
sh_parse() {
  local n=${#SA[@]} i=1 k w ch nv x
  SH_C=0; SH_S=0; SH_ERR=""; SH_RC=0
  while [ "$i" -lt "$n" ]; do
    w="${SA[$i]}"
    case "$w" in
      --|-|+) i=$((i+1)); break ;;
      --rcfile|--init-file|--rcfile=*|--init-file=*)
        SH_RC=1; SH_ERR="startup-file option '$w'"; break ;;
      --debugger|--dump-po-strings|--dump-strings|--help|--login|--noediting|--noprofile|--norc|--posix|--protected|--restricted|--verbose|--version|--wordexp)
        i=$((i+1)) ;;
      --*) SH_ERR="unrecognised long option '$w'"; break ;;
      [-+]?*)
        if sh_word_unresolvable "$w"; then SH_ERR="option word '$w' could expand to other options"; break; fi
        k=1; nv=0
        while [ "$k" -lt "${#w}" ]; do
          ch="${w:$k:1}"
          case "$ch" in
            c) SH_C=1 ;;
            s) SH_S=1 ;;
            o|O) nv=$((nv+1)) ;;
            [abefhiklmnprtuvxBCDEHPT]) ;;
            *) SH_ERR="unrecognised option letter '$ch' in '$w'"; break ;;
          esac
          k=$((k+1))
        done
        [ -n "$SH_ERR" ] && break
        k=1
        while [ "$k" -le "$nv" ]; do
          x="${SA[$((i+k))]:-}"
          if sh_word_unresolvable "$x"; then SH_ERR="option value '$x' of '$w'"; break; fi
          k=$((k+1))
        done
        [ -n "$SH_ERR" ] && break
        i=$((i+1+nv)) ;;
      *) break ;;
    esac
  done
  SH_I=$i
}
check_shell_invocation() { # uses SW (the shell invocation words; SW[0] is the shell)
  local sh n i cflag=0 sflag=0 operand="" op_i=0 x
  local -a SA
  lcx sh "${SW[0]##*/}"
  sh_strip_redirs
  n=${#SA[@]}
  # 1. Syntax-only form (MEDIUM 1): SHELL -n, then literal operands only.
  if [ "${SA[1]:-}" = "-n" ]; then
    i=2
    while [ "$i" -lt "$n" ]; do
      if ! lit_operand_ok "${SA[$i]}"; then
        block "syntax-check-operands" "'${SA[*]}' by $WHO (word '${SA[$i]}')" "a syntax check (SHELL -n) is allowed only with literal file operands: a word beginning with '-', '+' or '~', or containing '\$', a backquote, '*', '?', '[', ']', '{' or '}' (quoted or not), could be or expand to an option that turns execution back on (real /bin/bash 3.2: 'bash -n +n FILE' and 'bash -n +o noexec FILE' run FILE). Round 8 rule for the strict fences, applied to every caller in round 9 (MEDIUM 1)" "Name each file literally, for example: bash -n path/to/file.sh"
      fi
      i=$((i+1))
    done
    return 0
  fi
  # 2. Execution (LOW 2): parse the options as the shell does.
  sh_parse
  [ -n "$SH_ERR" ] && sh_parse_fail "$sh"
  cflag=$SH_C; sflag=$SH_S; i=$SH_I
  if [ "$i" -lt "$n" ]; then operand="${SA[$i]}"; op_i=$i; fi
  # -c (or +c): the first operand is a command string; later words become $0, $1, ...
  if [ "$cflag" -eq 1 ]; then
    [ -n "$operand" ] || return 0
    if [ $((op_i+1)) -lt "$n" ] && has '\$\{?[0-9@*]' "$operand"; then
      sh_ambiguous "$sh" "command string uses positional parameters that later words set"
    fi
    if [ "$SH_STDIN" -eq 1 ] && has '/dev/(stdin|fd/)' "$operand"; then
      sh_ambiguous "$sh" "command string reads a script from a redirect"
    fi
    check_shell_payload "$operand"
    return 0
  fi
  # The script comes from standard input.
  if [ "$SH_STDIN" -eq 1 ]; then
    if [ -z "$operand" ] || [ "$sflag" -eq 1 ]; then sh_ambiguous "$sh" "script read from a redirect or here-string"; fi
    case "$operand" in /dev/stdin|/dev/fd/*|/proc/self/fd/*) sh_ambiguous "$sh" "script read from a redirect ($operand)" ;; esac
  fi
  [ -n "$operand" ] || return 0
  # With -s the operand is a positional parameter, not a script; as before
  # round 9 it is still checked as if it were one (conservative).
  x="$(sh_expand_known "$operand")"
  sh_word_unresolvable "$x" && sh_ambiguous "$sh" "script operand '$operand' contains a variable, substitution, glob or brace"
  script_policy "$x" "${SA[@]:$((op_i+1))}"
}
check_shell_payload() { # $1 command string run by a shell's -c; checked like a top-level command
  local s sp_segs
  local -a sp_w
  SH_DEPTH=$((SH_DEPTH+1))
  if [ "$SH_DEPTH" -gt 3 ]; then
    block "shell-operand-ambiguous" "more than 3 nested shell -c levels by $WHO" "deeply nested shell command strings cannot be classified (round 9; fail closed)" "Spell the command plainly"
  fi
  sp_w=("${W[@]}")
  tok_run sp_segs segments "$1"
  while IFS= read -r s; do
    case "$s" in *[![:space:]]*) ;; *) continue ;; esac
    lcx W_RAW "$s"
    set_words "$s"
    # Repair (finding 6): a segment with a shell invocation is never skipped.
    [ "${#W[@]}" -gt 0 ] || [ "${#W_SH[@]}" -gt 0 ] || continue
    check_rm_segment
    check_git_segment "$IS_SUB"
    if [ "$IS_SUB" -eq 1 ]; then check_aws_readonly_segment; fi
    check_write_targets_segment "$s"
    check_script_segment
  done <<EOF
$sp_segs
EOF
  W=("${sp_w[@]}")
  SH_DEPTH=$((SH_DEPTH-1))
}

# script_policy: the script scan and the operator and environment policy for
# one script invocation. $1 = the script word (de-quoted), $2... = its
# arguments. Round 9: the script is classified by its written path (as before)
# AND by its resolved physical path, so x/../scripts/cleanup.sh, a leading
# $CLAUDE_PROJECT_DIR, and cleanup.sh run with the hook's cwd in scripts/ are
# recognised. A symlink as the last path component is not followed (limit).
script_policy() {
  local script rel rel2="" f abs abs_lc envarg enverr envlocal name ok cand
  script="$(sh_expand_known "$1")"
  shift
  # Parsed in this shell (not a command substitution), so a failed lowercase
  # blocks; copied to locals before the script scan runs.
  env_arg_parse "$@"
  envarg="$ENV_ARG"; enverr="$ENV_ERR"; envlocal="$ENV_LOCALISH"
  # Repair (finding 2): segments() splits a command at '`', '$(' and '(', so a
  # substitution used as a script argument never reaches $@ here. For the
  # environment policy the whole command is therefore checked: any command or
  # process substitution makes the environment argument ambiguous.
  case "$CMD" in
    *'`'*|*'$('*|*'<('*|*'>('*)
      enverr="${enverr:+$enverr; }the command contains a command or process substitution, which can add arguments the guard does not see" ;;
  esac
  # Repair 02 (review-02 items 1 and 2). The segmenter and the tokenizer work
  # line by line, so a newline (including a backslash-newline continuation or a
  # newline inside quotes) can carry script arguments into a line the guard
  # checks separately; and xargs adds arguments from stdin. Either makes the
  # environment argument ambiguous. The xargs test uses the flag set by
  # set_words and, as a backstop, the word in the de-quoted text.
  case "$CMD" in
    *$'\n'*|*$'\r'*)
      enverr="${enverr:+$enverr; }the command spans more than one line (a newline or backslash-newline can join arguments the guard checks separately)" ;;
  esac
  if [ "${XARGS_SEEN:-0}" -eq 1 ]; then
    enverr="${enverr:+$enverr; }the script is run through xargs, which adds arguments from standard input that the guard does not see"
  else
    case "$CMD_DEOB" in
      *xargs*) enverr="${enverr:+$enverr; }the command uses xargs, which adds arguments from standard input that the guard does not see" ;;
    esac
  fi
  lcx rel "$script"
  rel="${rel#./}"
  case "$rel" in "$PROJ_LC"/*) rel="${rel#"$PROJ_LC"/}" ;; esac
  case "$script" in /*) f="$script" ;; *) if [ -f "$CWD/$script" ]; then f="$CWD/$script"; else f="$PROJ/$script"; fi ;; esac
  abs="$(resolve_path "$f" /)"
  if [ -n "$abs" ]; then
    lcx abs_lc "$abs"
    case "$abs_lc" in "$PROJ_LC"/*) rel2="${abs_lc#"$PROJ_LC"/}" ;; esac
  fi
  scan_script_content "${rel2:-$rel}" "$f" 0
  for cand in "$rel" "$rel2"; do
    case "$cand" in scripts/*) ;; *) continue ;; esac
    name="${cand#scripts/}"
    if [ "$name" = "cleanup.sh" ]; then
      block "cleanup-human-only" "scripts/cleanup.sh by $WHO" "cleanup deletes cloud resources and requires explicit human invocation after listing affected resources" "Human architect runs cleanup manually (cleanup gate)"
    fi
    ok=0
    case "$AGENT" in
      "") ok=1 ;;
      deploy-engineer) case "$name" in deploy.sh|rollback.sh|smoke-test.sh|run-bounded-pipeline.sh|archive-evidence.sh|check.sh) ok=2 ;; esac ;;
      experiment-engineer) case "$name" in run-experiment.sh) ok=2 ;; check.sh) ok=1 ;; esac ;;
      infra-engineer) case "$name" in plan.sh|check.sh|package.sh) ok=1 ;; esac ;;
      *) case "$name" in check.sh) ok=1 ;; esac ;;
    esac
    if [ "$ok" -eq 0 ]; then
      block "script-not-approved-for-agent" "scripts/$name by $WHO" "approved scripts are executed only by their designated operator (deploy-engineer: deploy/rollback/smoke-test/run-bounded-pipeline/archive-evidence; experiment-engineer: run-experiment; infra-engineer: plan/check/package; anyone: check)" "Orchestrator routes execution to the designated operator"
    fi
    if [ "$ok" -eq 2 ] && [ "$name" != "check.sh" ]; then
      if [ -z "$APPROVED_ENVS" ]; then
        block "environment-not-approved" "scripts/$name by $WHO (environment '${envarg:-none}')" "no deployment environment has been ratified; APPROVED_ENVS in guard-dangerous.sh is empty" "factory-engineer amendment, ratified by the human architect"
      fi
      if [ -n "$enverr" ]; then
        block "environment-argument-ambiguous" "scripts/$name by $WHO: $enverr" "the environment is taken only from one explicit '--env <env>' or '--env=<env>' (human authorization 2026-11-27); anything else could let a word that is not the environment satisfy the approved list, so it is denied (fail closed)" "Pass exactly one --env <env>, with <env> one of: $APPROVED_ENVS"
      fi
      if [ -z "$envarg" ]; then
        block "environment-not-approved" "scripts/$name by $WHO (no --env argument)" "the environment must be given explicitly as --env <env>; approved environments: $APPROVED_ENVS" "Human architect approves environments"
      fi
      case " $APPROVED_ENVS " in
        *" $envarg "*) ;;
        *) block "environment-not-approved" "scripts/$name in environment '$envarg' by $WHO" "approved environments: $APPROVED_ENVS ('persistent' and every other name are not approved); approving a name does not authorize deployment, AWS writes, infrastructure changes or spending" "Human architect approves environments" ;;
      esac
    fi
    # Environment configuration gate (2026-11-27): for every caller that may run
    # the script, a local or emulator selector must not be combined with real
    # AWS profile, credential or endpoint settings in the same command.
    if [ "$envlocal" -eq 1 ]; then check_local_isolation "scripts/$name"; fi
  done
}

check_script_segment() { # uses W and W_SH (set_words)
  local n i script="" b f
  local -a SW
  n=${#W[@]}
  [ "$n" -gt 0 ] || return 0
  # Round 9: every shell invocation goes through check_shell_invocation.
  # Until round 8 a "bash -n" segment returned here unchecked, and the first
  # word without a leading '-' was taken as the script ('bash +x F' and
  # 'bash -o posix F' skipped the scan and the policy).
  if [ "${#W_SH[@]}" -gt 0 ]; then
    SW=("${W_SH[@]}")
  else
    lcx b "${W[0]##*/}"
    case "$b" in bash|sh|zsh|dash|ksh) SW=("${W[@]}") ;; esac
  fi
  if [ "${#SW[@]}" -gt 0 ]; then
    check_shell_invocation
    return 0
  fi
  case "${W[0]##*/}" in
    source|.)
      i=1
      while [ "$i" -lt "$n" ]; do case "${W[$i]}" in -*) ;; *) script="${W[$i]}"; break ;; esac; i=$((i+1)); done
      [ -n "$script" ] || return 0
      script_policy "$script" "${W[@]:$((i+1))}" ;;
    make|gmake)
      if [ -f "$PROJ/Makefile" ]; then
        scan_script_content "Makefile" "$PROJ/Makefile" 0
      fi
      return 0 ;;
    *)
      case "${W[0]}" in
        *.sh|*.bash) script_policy "${W[0]}" "${W[@]:1}" ;;
        */*)
          # A path word is a script invocation only if it could execute: a
          # non-executable file (e.g. a quoted "docs/agents.md" mis-split from
          # a string) cannot run by path, so it is not scanned as a script.
          case "${W[0]}" in /*) f="${W[0]}" ;; *) f="$CWD/${W[0]}" ;; esac
          if [ -f "$f" ] && [ ! -x "$f" ]; then return 0; fi
          script_policy "${W[0]}" "${W[@]:1}" ;;
        *) return 0 ;;
      esac ;;
  esac
}

# ------------------------------------------------ strict read-only Bash fence
# Phase 1 decision 9 (code-reviewer) and the read-only part of deploy-engineer.
# FAIL CLOSED: a command is allowed only when
#   - it contains no command or process substitution ($( , backticks, <( , >( ),
#     anywhere, including inside double quotes;
#   - it is a single line with balanced quotes;
#   - outside quotes it has no redirection (< > >> 2> &> here-docs), no
#     background '&', and no subshell parentheses;
#   - EVERY segment (split on unquoted | || && ;) begins with an allowlisted
#     command and passes that command's option checks.
# Segments are NOT unwrapped: VAR=value prefixes, env, exec, eval, source, '.',
# xargs, nohup, time, privilege escalation, interpreters (bash/sh/zsh/python/
# python3/node/perl/ruby), ./script execution, build tools (sbt, mill, make,
# gradle, mvn: they run repository build code), package managers (pip, pip3,
# npm, brew, uv, uvx, cs), curl, wget, terraform, aws and docker are simply not
# on the list.
#
# Mode "reviewer": the shared read-only set below, plus exactly
#                  .claude/hooks/validate-agent-files.sh --all,
#                  .claude/hooks/guard-dangerous.sh --sanitized-remotes and
#                  .claude/hooks/guard-dangerous.sh --safe-git [-C dir] <sub> ...
#                  No sbt: the reviewer reads the test output the owning agent
#                  reports and the test-marker state; it never runs builds.
# Mode "deploy":   the shared read-only set below, plus exactly
#                  .claude/hooks/guard-dangerous.sh --sanitized-remotes,
#                  .claude/hooks/guard-dangerous.sh --safe-git [-C dir] <sub> ...,
#                  .claude/hooks/guard-dangerous.sh --create-record
#                    <reports/releases|deployments/...> --from <absolute path>,
#                  read-only `aws` (then checked by the subagent AWS policy),
#                  and approved scripts/ (then checked by the operator and
#                  environment policy in check_script_segment: an explicit
#                  --env local|emulator|course is required, 2026-11-27 gate).
#                  No terraform (show can print state; fmt/validate/version are
#                  authoring checks owned by infra-engineer), no python (use
#                  `jq empty FILE` for JSON), no sbt, no validator.
# Both modes (round 3): NO raw `git`; every git read goes through --safe-git.
#
# Why the validator is allowlisted for the reviewer: validate-agent-files.sh
# --all runs only jq, awk, grep, sed, sort, uniq, comm, tr, cut, head,
# basename, dirname, git rev-parse --show-toplevel (only when
# CLAUDE_PROJECT_DIR is unset), bash -n and (if installed) shellcheck. It
# invokes no interpreter, sources nothing and executes no repository file
# (bash -n only parses). It writes nothing. It is a
# constitutional file (factory-engineer writes it, the human ratifies it), so
# the reviewer runs a fixed, reviewed program, not arbitrary code. The same
# holds for guard-dangerous.sh --sanitized-remotes (decision 11). The only raw
# git these two fixed tools run is `git rev-parse --show-toplevel`, `git remote`
# and `git config --get-all remote.<name>.url|pushurl`, which read config and
# refs only: no pager, no index refresh, no diff driver, filter, fsmonitor, gpg
# or hook is reached.
is_fixed_tool() { # $1 word, $2 expected script basename; relative forms only from the project root
  local w="$1" b="$2"
  case "$w" in
    "$PROJ/.claude/hooks/$b"|"\$CLAUDE_PROJECT_DIR/.claude/hooks/$b"|"\${CLAUDE_PROJECT_DIR}/.claude/hooks/$b") return 0 ;;
    ".claude/hooks/$b"|"./.claude/hooks/$b")
      [ "$( (cd "$CWD" 2>/dev/null && pwd -P) )" = "$PROJ" ] && return 0 ;;
  esac
  return 1
}

# Round 6 (findings 2 and 5): exact option allowlists for sort and rg in the
# strict fence. opts_ok <short-noarg> <short-value> <long-specs> args...
#   short flags may be grouped; a value-taking short flag consumes the rest of
#   the word or, if nothing is attached, the next word; long specs as in
#   sg_spec ("--x", "--x=", "--x?"), matched exactly (no abbreviations);
#   after "--" every word is an operand; "-" (stdin) is an operand.
opts_ok() {
  local s0="$1" s1="$2" L="$3" a k rest c want=0 dd=0
  shift 3
  for a in "$@"; do
    if [ "$want" -eq 1 ]; then want=0; continue; fi
    [ "$dd" -eq 1 ] && continue
    case "$a" in
      --) dd=1 ;;
      -) ;;
      --*=*) k="${a%%=*}"; case " $L " in *" $k= "*|*" $k? "*) ;; *) return 1 ;; esac ;;
      --*) case " $L " in *" $a "*|*" $a? "*) ;; *" $a= "*) want=1 ;; *) return 1 ;; esac ;;
      -?*) rest="${a#-}"
           while [ -n "$rest" ]; do
             c="${rest%"${rest#?}"}"; rest="${rest#?}"
             case "$c" in [A-Za-z0-9.]) ;; *) return 1 ;; esac
             case "$s0" in *"$c"*) continue ;; esac
             case "$s1" in *"$c"*) [ -z "$rest" ] && want=1; rest=""; break ;; esac
             return 1
           done ;;
      *) ;;
    esac
  done
  [ "$want" -eq 0 ]
}
# sort: no -o/--output (writes a file), -T/--temporary-directory,
# --compress-program (runs a program), --files0-from, --random-source; Apple
# sort 2.3 accepts --out=, --outp=, --temp=, --compress-prog= and -uo FILE
# (round 6 real-binary check), so only exact listed options pass.
SORT_S0="bdfghiMnRrVcCmsuz"; SORT_S1="ktS"
SORT_L="--ignore-leading-blanks --dictionary-order --ignore-case --general-numeric-sort --ignore-nonprinting --month-sort --human-numeric-sort --numeric-sort --random-sort --reverse --version-sort --check? --merge --stable --unique --zero-terminated --key= --field-separator= --buffer-size= --debug"
# rg: no --pre/--pre-glob (run a preprocessor), -z/--search-zip (runs
# decompressors), --hostname-bin (runs a program; the round 6 canary ran),
# --hyperlink-format, -f/--file and --ignore-file (read arbitrary files).
# ripgrep 14.1.1 rejects abbreviated long flags (round 6 real-binary check).
RG_S0="isSwxvlcnNHIFUoqauL0pb."; RG_S1="egtTABCmMjdEr"
RG_L="--ignore-case --smart-case --case-sensitive --word-regexp --line-regexp --invert-match --files-with-matches --files-without-match --count --count-matches --line-number --no-line-number --with-filename --no-filename --no-heading --heading --fixed-strings --multiline --multiline-dotall --only-matching --quiet --text --hidden --no-ignore --no-ignore-vcs --no-ignore-dot --no-ignore-parent --follow --files --type-list --column --vimgrep --json --null --stats --trim --byte-offset --pretty --no-messages --crlf --passthru --unrestricted --no-config --sort-files --regexp= --glob= --iglob= --type= --type-not= --max-count= --max-depth= --max-filesize= --context= --after-context= --before-context= --threads= --sort= --sortr= --color= --colors= --encoding= --replace= --context-separator= --field-match-separator= --path-separator= --engine= --max-columns="

strict_segment_ok() { # $1 mode; uses R (words, no wrapper stripping); 0 = allowed
  local mode="$1" n cmd joined all i tok
  n=${#R[@]}
  [ "$n" -gt 0 ] || return 1
  cmd="${R[0]}"
  joined="${R[*]}"
  lcx all "$joined"
  case "$cmd" in
    ls|cat|head|tail|wc|grep|egrep|fgrep|stat|diff|cmp|du|pwd|echo|printf|true|false|test|"["|basename|dirname|realpath|cut|nl|comm|shasum|sha256sum|md5|md5sum|cksum|od|hexdump|strings|column|which|shellcheck)
      return 0 ;;
    sort)
      opts_ok "$SORT_S0" "$SORT_S1" "$SORT_L" "${R[@]:1}"
      return ;;
    rg)
      opts_ok "$RG_S0" "$RG_S1" "$RG_L" "${R[@]:1}"
      return ;;
    find)
      has '(^|[[:space:]])-(exec|execdir|ok|okdir|delete|fprint|fprint0|fprintf|fls)([[:space:]]|$)' "$all" && return 1
      return 0 ;;
    jq)
      has '(^|[^a-z0-9_])\$?env([^a-z0-9_]|$)|\$__loc__' "$all" && return 1
      return 0 ;;
    bash)
      if [ "$mode" = "deploy" ]; then case "${R[1]:-}" in scripts/*|./scripts/*) return 0 ;; esac; fi
      [ "${R[1]:-}" = "-n" ] && [ "$n" -ge 3 ] || return 1
      # Round 8 (LOW 1): every operand must be a literal path that bash cannot
      # turn into an option. Refused: a leading '-' or '+' ('+n' turns noexec
      # back off, so 'bash -n +n FILE' runs FILE: real /bin/bash 3.2, round 8
      # scratch canary), a leading '~', and any '$', backquote, glob or brace
      # character, quoted or not (R is de-quoted, so both forms are refused):
      # a glob such as '*' could expand to a planted file named '-i' or '+n'.
      for tok in "${R[@]:2}"; do
        case "$tok" in
          -*|+*|"~"*) return 1 ;;
          *'$'*|*'`'*|*'*'*|*'?'*|*'['*|*']'*|*'{'*|*'}'*) return 1 ;;
        esac
      done
      return 0 ;;
    git)
      # Round 3: raw git is denied in both strict modes. A repository's own
      # config can make read-only git run programs (pager, external diff,
      # textconv, filters, fsmonitor, gpg); use the --safe-git wrapper.
      return 1 ;;
  esac
  if [ "$mode" = "reviewer" ] && is_fixed_tool "$cmd" validate-agent-files.sh && [ "$n" -eq 2 ] && [ "${R[1]}" = "--all" ]; then return 0; fi
  if is_fixed_tool "$cmd" guard-dangerous.sh && [ "$n" -eq 2 ] && [ "${R[1]}" = "--sanitized-remotes" ]; then return 0; fi
  if is_fixed_tool "$cmd" guard-dangerous.sh && [ "${R[1]:-}" = "--safe-git" ]; then
    i=2
    [ "${R[2]:-}" = "-C" ] && i=4
    [ "$i" -lt "$n" ] || return 1
    case " $SAFE_GIT_SUBS " in *" ${R[$i]} "*) ;; *) return 1 ;; esac
    # Round 6 (finding 1): the same exact per-subcommand allowlist the wrapper
    # applies at run time.
    safe_git_args_ok "${R[$i]}" "${R[@]:$((i+1))}"
    return
  fi
  if [ "$mode" = "deploy" ] && is_fixed_tool "$cmd" guard-dangerous.sh && [ "${R[1]:-}" = "--create-record" ]; then
    [ "$n" -eq 5 ] && [ "${R[3]}" = "--from" ] || return 1
    case "${R[2]}" in *..*|*[!A-Za-z0-9._/-]*) return 1 ;; reports/releases/?*|reports/deployments/?*) ;; *) return 1 ;; esac
    case "${R[4]}" in /*) return 0 ;; esac
    return 1
  fi
  if [ "$mode" = "deploy" ]; then
    case "$cmd" in
      aws) return 0 ;;
      scripts/*|./scripts/*) return 0 ;;
      bash|sh) case "${R[1]:-}" in scripts/*|./scripts/*) return 0 ;; esac ;;
    esac
  fi
  return 1
}

check_strict_bash() { # $1 raw command; $2 mode (reviewer | deploy)
  local raw="$1" mode="$2" uq seg l why gate extra
  why="$WHO has a strict, fail-closed read-only Bash allowlist (Phase 1 decision 9): approved inspection and validation commands only; no redirection, substitution, script, interpreter or build-tool execution, writes, git mutations, installs, privilege escalation or infrastructure commands"
  if [ "$mode" = "deploy" ]; then
    gate="Use only the read-only inspection set or an approved script in an approved environment; otherwise report STATUS: BLOCKED-ON (human architect)"
    extra="read-only aws (describe/list/get, s3 ls, s3 download), approved scripts/ in approved environments (APPROVED_ENVS), .claude/hooks/guard-dangerous.sh --sanitized-remotes, .claude/hooks/guard-dangerous.sh --create-record <reports/releases|deployments/...> --from <absolute scratch file>"
  else
    gate="Report the defect to the owning agent through the orchestrator; reviewers never fix and never run builds (read the owning agent's reported test output and the test-marker state)"
    extra=".claude/hooks/validate-agent-files.sh --all, .claude/hooks/guard-dangerous.sh --sanitized-remotes"
  fi
  if has '\$\(|`|<\(|>\(' "$raw"; then
    block "readonly-bash-fence" 'command or process substitution ($(...), backticks, <(...), >(...))' "$why" "$gate"
  fi
  if [ "$(printf '%s\n' "$raw" | wc -l | tr -d ' ')" -gt 1 ]; then
    block "readonly-bash-fence" "multi-line command or here-document" "$why" "$gate"
  fi
  local sb_segs sb_toks sb_glob
  tok_run uq unquoted "$raw"
  if has 'UNTERMINATED_QUOTE' "$uq"; then
    block "readonly-bash-fence" "unbalanced quoting" "$why" "$gate"
  fi
  # Round 7 (finding A, tokenization must equal bash's argv): the fence's
  # tokenizer does not perform ANSI-C/locale quoting ($'...', $"...") or brace
  # expansion, so a word it reads as an operand could reach the program as an
  # option ({-o,/x} becomes -o /x; find . {-delete,-print} becomes -delete).
  # Both are refused in the strict modes.
  if has '\$Q' "$uq"; then
    block "readonly-bash-fence" "ANSI-C or locale quoting (\$'...' or \$\"...\")" "$why" "$gate"
  fi
  if has '[{}]' "${uq//\$\{CLAUDE_PROJECT_DIR\}/}"; then   # ${CLAUDE_PROJECT_DIR} is a parameter, not a brace expansion
    block "readonly-bash-fence" "unquoted brace expansion ({ or }); quote the text, for example '{a,b}'" "$why" "$gate"
  fi
  if has '[<>]' "$uq"; then
    block "readonly-bash-fence" "shell redirection or here-document (<, >, >>, 2>, &>, <<, <<<)" "$why" "$gate"
  fi
  if has '(^|[^&])&([^&]|$)' "$uq"; then
    block "readonly-bash-fence" "background execution or &-redirection" "$why" "$gate"
  fi
  if has '[()]' "$uq"; then
    block "readonly-bash-fence" "subshell or grouping parentheses" "$why" "$gate"
  fi
  tok_run sb_segs split_unquoted "$raw"
  while IFS= read -r seg; do
    R=()
    tok_run sb_toks tokenize "$seg"
    while IFS= read -r l; do
      [ -n "$l" ] && R[${#R[@]}]="$l"
    done <<EOF
$sb_toks
EOF
    if [ "${#R[@]}" -eq 0 ]; then continue; fi
    # Round 7: an unquoted glob word is expanded by bash into file names the
    # fence never sees; for the commands with dangerous options (sort, rg,
    # find) a matching file named like an option would become one. Quote it.
    # Round 8 (LOW 1 survey): aws (deploy mode) added: a planted file named
    # like a global option (--no-verify-ssl, --endpoint-url=...) would turn
    # off TLS verification or redirect signed requests. bash -n operands are
    # checked in strict_segment_ok (literal paths only).
    case "${R[0]}" in
      sort|rg|find|aws)
        tok_run sb_glob glob_words "$seg" allow-empty
        if [ -n "$sb_glob" ]; then
          block "readonly-bash-fence" "unquoted glob in '${R[*]}' by $WHO" "$why; for sort, rg, find (round 7) and aws (round 8) a glob could expand to a file named like an option. Quote the pattern, for example find . -name '*.md'" "$gate"
        fi ;;
    esac
    strict_segment_ok "$mode" && continue
    block "readonly-bash-fence" "'${R[*]}' by $WHO is not on the read-only allowlist" "$why. Allowed: ls cat head tail wc grep egrep fgrep rg stat diff cmp du pwd echo printf true false test basename dirname realpath cut nl comm sort shasum sha256sum md5 md5sum cksum od hexdump strings column which shellcheck jq (no env), find (no -exec/-delete/-fprint), bash -n FILE, git ONLY via .claude/hooks/guard-dangerous.sh --safe-git [-C dir] status|diff|log|show|blame|ls-files|ls-tree|rev-parse|grep|shortlog|describe|cat-file|merge-base|name-rev|rev-list|diff-tree|remote (bare) (raw git is denied: repository config can run programs), $extra (mode: $mode)" "$gate"
  done <<EOF
$sb_segs
EOF
}

# ================================================================== dispatch
case "$TOOL" in
  Read|Grep|Glob)
    paths="$(printf '%s' "$INPUT" | jq -r '[.tool_input.file_path, .tool_input.path, .tool_input.pattern, .tool_input.glob] | map(select(. != null)) | .[]' 2>/dev/null)"
    # Grep "pattern" is a regex over contents, not a path; only check it for Glob.
    if [ "$TOOL" = "Grep" ]; then
      paths="$(printf '%s' "$INPUT" | jq -r '[.tool_input.path, .tool_input.glob] | map(select(. != null)) | .[]' 2>/dev/null)"
    fi
    lcx PATHS_LC "$paths"
    if has "$SECRET_PATH_RE" "$PATHS_LC"; then
      block "secret-read" "$TOOL of '$paths' by $WHO" "secret files (.env*, keys, ~/.aws, ~/.ssh, secrets/, *.tfstate, credentials) are never read by agents; test deny rules only with harmless fixtures" "Human"
    fi
    # Round 6 (finding 4): Read and Grep open file contents, so a glob in their
    # path or glob field that could match a secret name is denied as well.
    if [ "$TOOL" != "Glob" ]; then
      while IFS= read -r gp; do
        [ -n "$gp" ] || continue
        case "$gp" in *[\*\?\[]*) glob_secret_static "$gp" && block "secret-read" "$TOOL with glob '$gp' that could match a secret location by $WHO" "secret files are never read by agents; a glob such as .en? or *.pem reads what it matches (round 6, finding 4)" "Human" ;; esac
      done <<EOF
$paths
EOF
    fi
    # Decision 11: .git/config and FETCH_HEAD hold raw remote URLs; subagents never read them.
    if [ -n "$AGENT" ] && has '(^|/)\.git(/(config|fetch_head))?/?$|(^|/)\.git/(config|fetch_head)' "$PATHS_LC"; then
      block "git-remote-url-exposure" "$TOOL of '$paths' by $WHO" "repository git config and FETCH_HEAD can contain credential-bearing remote URLs (Phase 1 decision 11)" "Use '.claude/hooks/guard-dangerous.sh --sanitized-remotes', or ask the human"
    fi
    exit 0 ;;
  Bash)
    CMD="$(printf '%s' "$INPUT" | jq -r '.tool_input.command // empty' 2>/dev/null)" ;;
  mcp__*)
    CMD="$(printf '%s' "$INPUT" | jq -r '.tool_input.cli_command // .tool_input.command // (.tool_input | tostring)' 2>/dev/null)"
    lcx MCP_LC "$CMD"
    case "$MCP_LC" in aws\ *|*\ aws\ *) ;; *) CMD="aws $CMD" ;; esac ;;
  *)
    exit 0 ;;
esac

[ -n "$CMD" ] || exit 0
xf_run CMD_LC lc "$CMD"
IS_SUB=0; [ -n "$AGENT" ] && IS_SUB=1

# 1. Whole-text rules (catch quoted, echoed, sh -c, and wrapper forms).
check_secrets "$CMD_LC"
check_terraform "$CMD_LC"
check_aws_destructive "$CMD_LC"
check_emr_scaling "$CMD_LC"
check_db "$CMD_LC"
check_disk "$CMD_LC"
check_git_whole "$CMD_LC"
# 1b. Round 6 (findings 3 and 4): the same rules on the text with quotes and
#     backslashes removed (t'erraform' apply, \terraform apply, cat .e''nv,
#     cat .\env), unresolvable expansions before apply/destroy anywhere in
#     the text, globs that could expand to secrets, and the command-aware,
#     fail-closed per-segment classification.
xf_run CMD_DEOB deob "$CMD_LC"
# Round 7 (finding A backstop): a --safe-git invocation never takes a git
# output-file option. The check runs on the de-quoted, de-escaped text, so
# '--output=F', "--output=F", \--output=F and --out'put'=F are all seen, as are
# brace and ANSI-C spellings ({--output=F,x}, $'--output=F') and every
# abbreviation git accepts (--o ... --output, --output-directory) followed by
# '=', a glob character, a space or the end. A single arity mistake in
# safe_git_args_ok therefore cannot open a file; the wrapper re-checks argv at
# run time as well. Applies to every caller, including the main session.
SG_OUT_RE='(^|[[:space:]${,])--o(u(t(p(u(t(-(d(i(r(e(c(t(o(r(y)?)?)?)?)?)?)?)?)?)?)?)?)?)?)?([=*?[[:space:],}]|$)'
if has 'guard-dangerous\.sh[^|;&]*--safe-git' "$CMD_DEOB" && has "$SG_OUT_RE" "$CMD_DEOB"; then
  block "safe-git-output" "--safe-git invocation with a git output-file option (--output and its abbreviations, in any quoting) by $WHO" "the read-only git wrapper never writes files; an output option smuggled after a value-taking option could create or truncate any file, including the test marker or constitutional files (round 7, finding A)" "Drop the option; read the output on stdout"
fi
if [ "$CMD_DEOB" != "$CMD_LC" ]; then
  CONTEXT="(quotes and backslashes removed) "
  if has "$SECRET_PATH_RE" "$CMD_DEOB"; then
    block "secret-read" "command or path referencing a secret location once quotes and backslashes are removed (.env*, keys, ~/.aws, ~/.ssh, secrets/, *.tfstate, credential files)" "quoting or escaping does not change which file the shell opens; secrets are never read by agents" "Human; security changes escalate to the human architect"
  fi
  check_terraform "$CMD_DEOB"
  check_aws_destructive "$CMD_DEOB"
  check_emr_scaling "$CMD_DEOB"
  check_db "$CMD_DEOB"
  check_disk_wipe "$CMD_DEOB"
  check_git_whole "$CMD_DEOB"
  CONTEXT=""
fi
# Variable references spliced into a word (cat .e${X}nv, terra${X}form apply):
# the same rules on the de-quoted text with every $NAME / ${...} removed.
novar() { printf '%s' "$1" | sed -E 's/\$\{[^}]*\}//g; s/\$[a-z_][a-z0-9_]*//g; s/\$[0-9@*#?$!-]//g'; }
xf_run CMD_NOVAR novar "$CMD_DEOB"
if [ "$CMD_NOVAR" != "$CMD_DEOB" ]; then
  CONTEXT="(variable references removed) "
  if has "$SECRET_PATH_RE" "$CMD_NOVAR"; then
    block "secret-read" "path that spells a secret location once variable references are removed (for example .e\${X}nv)" "a variable spliced into a path can expand to nothing; secrets are never read by agents (round 6, finding 4)" "Human; name the exact non-secret file"
  fi
  check_terraform "$CMD_NOVAR"
  check_aws_destructive "$CMD_NOVAR"
  check_db "$CMD_NOVAR"
  check_disk_wipe "$CMD_NOVAR"
  CONTEXT=""
fi
# ANSI-C quoting with numeric or control escapes ($'\x74erraform', $'\056env')
# can spell any command or path and is not decoded here: fail closed.
if has "\\\$'[^']*\\\\([xuUc]|[0-7])" "$CMD"; then
  block "obfuscated-exec" "ANSI-C quoting with hex, octal, unicode or control escapes (\$'\\x..') by $WHO" "such escapes can spell any command or secret path and are not decoded by the guard (round 6, fail closed)" "Spell the command and its paths plainly"
fi
if has '(\$|`)[^[:space:]]*([[:space:]]+[^[:space:]]+)*[[:space:]]+(apply|destroy|-auto-approve[^[:space:]]*)([[:space:]]|$)' "$CMD_DEOB" \
   || has '(\$|`)[^[:space:]]*[[:space:]]+s3[[:space:]]+(rb|rm|mv)([[:space:]]|$)|(\$|`)[^[:space:]]*[[:space:]]+[a-z0-9-]+[[:space:]]+(batch-)?(delete|terminate|purge|detach|deregister)-' "$CMD_DEOB"; then
  block "unresolvable-command" "an expansion (\$VAR, \$(...), backticks) followed later by apply/destroy/-auto-approve or a destructive AWS verb, by $WHO" "the guard cannot tell which program the expansion names, so this fails closed (round 6, finding 3)" "Human architect; spell the command plainly"
fi
check_glob_secrets "$CMD"
# Phase 13 permission amendment (proposal, pending ratification): forced ask
# for sbt and docker. settings.json allows exactly the forms in FA_ALLOW and
# no longer has a blanket sbt or docker ask entry. In auto mode a command that
# matches no permission rule goes to the classifier and may run without a
# prompt, so this hook asks (permissionDecision "ask") for every other Bash
# command that runs, or may run, sbt or docker. FA_ALLOW is the single source
# of truth: validate-agent-files.sh checks that the sbt and docker entries in
# permissions.allow are exactly these lines, each wrapped in Bash(...).
# A line ending in " *" allows that prefix followed by one or more characters
# from a fixed set with no shell operator, expansion, glob or redirection.
# forced-ask:begin
FA_ALLOW='sbt check
sbt -batch check
sbt test
sbt Test/compile
sbt packageAll
sbt -batch packageAll
sbt packageJobs
sbt packageManifest
sbt dockerLocal
sbt checkBaseImagePlatform
docker version
docker buildx version
docker image inspect *
docker buildx imagetools inspect *'
# forced-ask:end
FA_HIT=""; FA_UNRES=0
check_command_resolution "$CMD" 0
if [ "$IS_SUB" -eq 1 ] && has '\.git/(config|fetch_head)' "$CMD_LC"; then
  block "git-remote-url-exposure" "shell access to .git/config or .git/FETCH_HEAD by $WHO" "these files can contain credential-bearing remote URLs; raw URLs are never shown to agents (Phase 1 decision 11)" "Use '.claude/hooks/guard-dangerous.sh --sanitized-remotes', or ask the human"
fi

# 2. Generated test marker and personal settings: nobody forges them.
#    Write-operation detection (round 3):
#    - fd duplications (2>&1, >&2, 1>&-) and redirections to /dev/null,
#      /dev/stdout, /dev/stderr, /dev/fd/N are not file writes;
#    - sed counts as a write only with -i/--in-place, a script file (-f/--file),
#      or a w/W/e command or s///w flag in its script (sed -n '5,145p' is a read);
#    - awk counts as a write when its program redirects (>), pipes (| getline,
#      print | "cmd") or calls system() (added in round 3);
#    - inside nested shells (sh/bash -c, eval, xargs, ssh, su -c, script -c,
#      watch, parallel) quoted payloads are scanned too (added in round 3).
WRITEISH='(>|\btee\b|\bcp\b|\bmv\b|\brm\b|\bperl\b|\btruncate\b|\btouch\b|\bln\b|\binstall\b|\bdd\b|\bchmod\b|\brsync\b|\bunlink\b|python3?[[:space:]]+-c|python3?[[:space:]]+-[[:space:]]|node[[:space:]]+-e|ruby[[:space:]]+-e|--in-place|\bgit\b([[:space:]]+(-c[[:space:]]+[^[:space:]]+|--?[a-z][^[:space:]]*))*[[:space:]]+(checkout|restore|apply|am|mv|rm|stash|reset|clean|update-index)\b|\bgit\b[^|;&]*[[:space:]]--o(u(t(p(u(t(-(d(i(r(e(c(t(o(r(y)?)?)?)?)?)?)?)?)?)?)?)?)?)?)?(=|[[:space:]]|$)|\bgit\b[^|;&]*[[:space:]](format-patch|archive|bundle)\b|\bget-object\b)'
SED_INPLACE_RE='\bg?sed\b[^|;&]*[[:space:]](-[a-z]*i|-[a-z]*f|--in-place|--file)'
SED_WCMD_RE='(^|[[:space:];{}!$0-9/"'"'"']|/[gpim0-9]*)[we]([[:space:];}"'"'"']|$)'
AWK_WRITE_RE='\bprint[f]?\b[^;}]*>|\bsystem[[:space:]]*\(|\|[[:space:]]*getline|\bprint[f]?\b[^;}]*\|'
NESTED_SHELL_RE='(^|[^a-z0-9_.-])((ba|z|da|k)?sh[[:space:]]+(-[a-z]+[[:space:]]+)*-[a-z]*c|eval|xargs|watch|parallel|ssh|su[[:space:]][^|;&]*-c|script[[:space:]][^|;&]*-c)([[:space:]]|$)'
write_op_in() { # $1 text with quoted spans removed, $2 full text (quotes kept); 0 = write op present
  has "$WRITEISH" "$1" && return 0
  if has '\bg?sed\b' "$1"; then
    has "$SED_INPLACE_RE" "$1" && return 0
    has "$SED_WCMD_RE" "$2" && return 0
  fi
  # Round 6: only the text after the awk word is searched, and '>' counts only
  # after print/printf (awk 'NR>=5' FILE is a comparison, not a write).
  if has '\b[gmn]?awk\b' "$1" && has "$AWK_WRITE_RE" "${2#*awk}"; then return 0; fi
  return 1
}
xf_run CMD_NR normalize_redirs "$CMD_LC"
xf_run CMD_STRIPPED strip_devnull "$CMD_NR"
# Write operators are detected outside quoted strings (a '>' inside a jq filter
# is not a redirect); path mentions are detected in the full text.
xf_run CMD_W noquotes "$CMD_STRIPPED"
HAS_WRITE=0
if write_op_in "$CMD_W" "$CMD_STRIPPED"; then HAS_WRITE=1
elif has "$NESTED_SHELL_RE" "$CMD_STRIPPED"; then
  CMD_Q="$(printf '%s' "$CMD_STRIPPED" | tr -d "\"'")"
  write_op_in "$CMD_Q" "$CMD_STRIPPED" && HAS_WRITE=1
fi
if has 'last-test-run' "$CMD_STRIPPED" && [ "$HAS_WRITE" -eq 1 ]; then
  block "test-marker-forgery" "shell write to .claude/.last-test-run by $WHO" "the marker is generated state written only by sbt markTestRun after tests pass (Phase 2); forging it defeats the Stop/SubagentStop test gate" "build-engineer owns the generator; run sbt check (Phase 2+)"
fi
if has 'settings\.local\.json' "$CMD_STRIPPED" && [ "$HAS_WRITE" -eq 1 ]; then
  block "personal-settings" "shell write to .claude/settings.local.json by $WHO" "personal, uncommitted settings have no agent writer" "Human only"
fi

# Constitutional-path test (round 3). A mention counts only when it can resolve
# into THIS repository's constitutional set: CLAUDE.md, docs/agents.md,
# docs/agent-runs/README.md, .mcp.json, .claude and .claude/** (a path such as
# ~/.claude/projects/... outside the repository is not constitutional).
#   - Words come from the quote-aware tokenizer, are split again on shell
#     operators, and words with spaces are also tried word by word (any match
#     counts), so "sh -c 'tee .claude/x'" and paths with spaces are covered.
#   - Clean absolute and ~ paths are resolved exactly (".." and symlinked
#     ancestors resolved by enforce-ownership.sh --resolve).
#   - Clean relative paths are resolved against the hook cwd and against every
#     cd/pushd/-C/--directory/--git-dir/--work-tree target in the command.
#   - FAIL CLOSED (text match counts) for words with variables, globs, quotes,
#     command text or other non-path characters, for ~user forms, and for
#     relative words when a directory change cannot be resolved (cd -, popd,
#     cd $X, multi-line commands with cd).
CONST_LOOSE_RE='claude\.md|\.claude|\.mcp\.json|agents\.md|agent-runs/readme\.md'
CONST_TEXT_RE='(^|[^a-z0-9_-])(claude\.md|\.claude($|[^a-z0-9_.-])|\.mcp\.json|docs/agents\.md|agent-runs/readme\.md)'
UNCLEAN_RE='[][$`*?{}(),=;&|<>"'"'"'\]'
is_const_abs() { # $1 absolute path
  local a; lcx a "$1"
  case "$a" in
    "$PROJ_LC/claude.md"|"$PROJ_LC/.mcp.json"|"$PROJ_LC/docs/agents.md"|"$PROJ_LC/docs/agent-runs/readme.md"|"$PROJ_LC/.claude"|"$PROJ_LC/.claude/"*) return 0 ;;
  esac
  return 1
}
resolve_path() { CLAUDE_PROJECT_DIR="$PROJ" "$OWNERSHIP" --resolve "$1" "$2" 2>/dev/null; }
# const_split: $1 = tokenize output (one word per line) -> one candidate per
# line, "@@SEP@@" between operator-split pieces. Round 7: run through tok_run
# (end marker), after tokenize has itself been run through tok_run.
const_split() {
  printf '%s\n' "$1" | awk '{ n = split($0, ch, /[;&|()<>`]+/)
    for (i = 1; i <= n; i++) {
      c = ch[i]; gsub(/^[ \t]+|[ \t]+$/, "", c)
      if (c != "") { print c; if (c ~ /[ \t]/) { m = split(c, w, /[ \t]+/); for (j = 1; j <= m; j++) if (w[j] != "") print w[j] } }
      if (i < n) print "@@SEP@@"
    } }
  END { print "@@TOK_END_R7@@" }'
}
add_base() { # $1 directory word; appends to BASES; 1 when it cannot be resolved
  local d="$1" k nb r
  has "$UNCLEAN_RE" "$d" && return 1
  case "$d" in
    -|"") return 1 ;;
    "~"|"~/"*|/*) r="$(resolve_path "$d" "$CWD")"; [ -n "$r" ] && BASES[${#BASES[@]}]="$r"; return 0 ;;
    "~"*) return 1 ;;
  esac
  nb=${#BASES[@]}; k=0
  while [ "$k" -lt "$nb" ]; do
    r="$(resolve_path "$d" "${BASES[$k]}")"; [ -n "$r" ] && BASES[${#BASES[@]}]="$r"
    k=$((k+1))
  done
  return 0
}
mentions_constitution() { # $1 raw command; 0 = some mention may resolve into the constitutional set
  local raw="$1" cands el v want=0 cons=0 k nb mc_toks x_lc
  lcx x_lc "$raw"
  has "$CONST_LOOSE_RE" "$x_lc" || return 1
  [ -x "$OWNERSHIP" ] || return 0
  tok_run mc_toks tokenize "$raw"
  tok_run cands const_split "$mc_toks" allow-empty
  BASES=("$CWD")
  case "$raw" in *$'\n'*) has '(^|[^a-z0-9_-])(cd|pushd|popd)([[:space:]]|$)' "$raw" && cons=1 ;; esac
  while IFS= read -r el; do
    if [ "$want" -eq 1 ]; then
      want=0
      if [ "$el" = "@@SEP@@" ]; then BASES[${#BASES[@]}]="$HOME"; else add_base "$el" || cons=1; fi
      continue
    fi
    case "$el" in
      cd|pushd|-C|--directory|--git-dir|--work-tree|--chdir) want=1 ;;
      --directory=*|--git-dir=*|--work-tree=*|--chdir=*|-chdir=*) add_base "${el#*=}" || cons=1 ;;
      popd) cons=1 ;;
    esac
  done <<EOF
$cands
EOF
  [ "$want" -eq 1 ] && BASES[${#BASES[@]}]="$HOME"
  while IFS= read -r el; do
    [ "$el" = "@@SEP@@" ] && continue
    lcx x_lc "$el"
    has "$CONST_LOOSE_RE" "$x_lc" || continue
    # VAR=path and --opt=path: the path is the value. -Xpath: try both forms.
    set -- "$el"
    case "$el" in
      [A-Za-z_]*=*) case "${el%%=*}" in *[!A-Za-z0-9_]*) ;; *) set -- "${el#*=}" ;; esac ;;
      --*=*|-[A-Za-z]*=*) set -- "${el#*=}" ;;
      -[A-Za-z]?*) set -- "$el" "${el#-?}" ;;
    esac
    for v in "$@"; do
      lcx x_lc "$v"
      has "$CONST_LOOSE_RE" "$x_lc" || continue
      if has "$UNCLEAN_RE" "$v"; then
        has "$CONST_TEXT_RE" "$x_lc" && return 0
        continue
      fi
      case "$v" in
        "~"|"~/"*|/*) is_const_abs "$(resolve_path "$v" "$CWD")" && return 0 ;;
        "~"*) has "$CONST_TEXT_RE" "$x_lc" && return 0 ;;
        *)
          if [ "$cons" -eq 1 ]; then has "$CONST_TEXT_RE" "$x_lc" && return 0; continue; fi
          nb=${#BASES[@]}; k=0
          while [ "$k" -lt "$nb" ]; do
            is_const_abs "$(resolve_path "$v" "${BASES[$k]}")" && return 0
            k=$((k+1))
          done ;;
      esac
    done
  done <<EOF
$cands
EOF
  return 1
}
# Interpreter one-liners cannot be target-checked: deny them against constitutional files.
if [ "$AGENT" != "factory-engineer" ] && [ "$HAS_WRITE" -eq 1 ] && mentions_constitution "$CMD"; then
  block "constitution-write" "shell command that mentions a constitutional file (resolving into this repository) together with a write operation, by $WHO" "CLAUDE.md, docs/agents.md, .claude/**, .mcp.json are constitutional: factory-engineer proposes, the human ratifies (control rule 8)" "factory-engineer via the orchestrator; human ratification"
fi
if has '\.git/(hooks|config|info)' "$CMD_STRIPPED" && [ "$HAS_WRITE" -eq 1 ]; then
  block "git-internals-write" "shell write into .git/hooks, .git/config or .git/info" "could install unreviewed hooks or redirect remotes" "Human architect"
fi
# Round 3: the exclusive-create record helper is operated by deploy-engineer only.
if [ "$AGENT" != "deploy-engineer" ] && has 'guard-dangerous\.sh[^|;&]*--create-record' "$CMD_LC"; then
  block "record-helper-operator" "--create-record by $WHO" "only deploy-engineer creates release and deployment records (decision 6); the main session writes only docs/agent-runs/** evidence" "deploy-engineer via the orchestrator"
fi

# 3. Agent-specific allowlists (reviewer, deploy operator) run before the
#    generic per-segment checks so the block message names the specific fence.
case "$AGENT" in
  code-reviewer) [ "$TOOL" = "Bash" ] && check_strict_bash "$CMD" reviewer ;;
  deploy-engineer) [ "$TOOL" = "Bash" ] && check_strict_bash "$CMD" deploy ;;
esac

# 3b. Round 10 (finding 1): shell startup files named by the environment.
#     A non-interactive bash runs the file in BASH_ENV, and an interactive
#     sh runs the file in ENV, before the command or script it was given
#     (real bash 3.2 and /bin/sh: 'BASH_ENV=F bash -c true', 'env BASH_ENV=F
#     bash -c true', 'export BASH_ENV=F; bash -c true' and 'ENV=F sh -i' ran
#     F). That file would bypass the script scan, the scripts/cleanup.sh
#     human-only rule and the operator and environment policy, so setting
#     either variable anywhere in a Bash command is denied for every caller,
#     whatever follows (fail closed). Case-sensitive (the shell's variable
#     names are), checked on the raw text and on the text with quotes and
#     backslashes removed, newlines read as spaces. Denied:
#       - an assignment: NAME=, NAME+=, NAME[..]=, and ${NAME=..}/${NAME:=..},
#         including after env, export, declare and inside -c, eval and env -S
#         strings (also glued to -S, as in env -SBASH_ENV=F);
#       - the bare name after a builtin that sets or exports a variable
#         without '=' (export, declare, typeset, readonly, local, read,
#         mapfile, readarray, getopts, printf, for, select);
#       - a variable name the guard cannot read: export, declare, typeset,
#         readonly, local or env with an '=' right after $NAME, ${..}, $(..)
#         or a backquote, or a set-or-export builtin whose first operand
#         after its options is an expansion.
#     Not covered: a startup variable set inside a script or sourced file, or
#     set by a program (docs/agents.md section 8, known limits).
SE_ASSIGN_RE='(^|[^A-Za-z0-9_]|S)(BASH_ENV|ENV)(\[[^]]*\])?[+:]?='
SE_NAME_RE='(^|[^A-Za-z0-9_])(export|declare|typeset|readonly|local|read|mapfile|readarray|getopts|printf|for|select)[[:space:]]([^;&|]*[^A-Za-z0-9_$])?(BASH_ENV|ENV)([^A-Za-z0-9_]|$)'
SE_SETTER_RE='(^|[^A-Za-z0-9_])(export|declare|typeset|readonly|local|env)([[:space:]]|$)'
SE_INDIRECT_RE='(\$[A-Za-z_][A-Za-z0-9_]*|[)}`])(\[[^]]*\])?[+:]?='
SE_FIRSTOP_RE='(^|[^A-Za-z0-9_])(export|declare|typeset|readonly|local|read|mapfile|readarray|getopts|for|select)[[:space:]]+(-[A-Za-z]+[[:space:]]+)*[$`]|(^|[^A-Za-z0-9_])printf[[:space:]]+(-[A-Za-z]+[[:space:]]+)*-v[[:space:]]*[$`]'
check_startup_env() { # $1 command text (case preserved)
  local t
  t="${1//$'\n'/ }"
  if has "$SE_ASSIGN_RE" "$t" || has "$SE_NAME_RE" "$t"; then
    block "shell-startup-env" "a command that sets BASH_ENV or ENV, by $WHO" "bash runs the file named by BASH_ENV (and an interactive sh the file named by ENV) before its command or script, so the file would bypass the script scan, the scripts/cleanup.sh human-only rule and the operator and environment policy (real bash 3.2: 'BASH_ENV=F bash -c true' ran F); setting either variable in a Bash command is denied for every caller (round 10, finding 1; fail closed)" "Run the script directly (for example: bash scripts/check.sh), or route the work to the script's designated operator through the orchestrator"
  fi
  if { has "$SE_SETTER_RE" "$t" && has "$SE_INDIRECT_RE" "$t"; } || has "$SE_FIRSTOP_RE" "$t"; then
    block "shell-startup-env" "a command that sets or exports a variable whose name the guard cannot read, by $WHO" "the name could be BASH_ENV or ENV, whose file a shell runs before its command or script (round 10, finding 1; fail closed)" "Spell the variable name literally"
  fi
}
if [ "$TOOL" = "Bash" ]; then
  check_startup_env "$CMD"
  xf_run CMD_DEOB_CS deob "$CMD"
  check_startup_env "$CMD_DEOB_CS"
fi

# 4. Per-segment rules.
tok_run MAIN_SEGS segments "$CMD"
while IFS= read -r SEG; do
  lcx W_RAW "$SEG"
  set_words "$SEG"
  # Repair (finding 6): a segment with a shell invocation is never skipped.
  [ "${#W[@]}" -gt 0 ] || [ "${#W_SH[@]}" -gt 0 ] || continue
  check_rm_segment
  check_git_segment "$IS_SUB"
  if [ "$IS_SUB" -eq 1 ]; then check_aws_readonly_segment; fi
  check_write_targets_segment "$SEG"
  check_script_segment
done <<EOF
$MAIN_SEGS
EOF

# 5. Phase 13 forced ask for sbt and docker (FA_ALLOW above). This runs last,
#    after every block rule, so it never turns a block into an ask: block()
#    has already exited 2. It never allows anything: it either passes the
#    command on to the permission rules unchanged (exactly an FA_ALLOW form, or
#    no sign of sbt or docker) or forces a prompt. Triggers, any one of:
#    - a segment resolved by resolve_segment (VAR= prefixes, env, command,
#      exec, nohup, time, nice, timeout, stdbuf, xargs, if/while/until,
#      caffeinate, sh -c, eval, env -S, absolute paths) names sbt, sbtn,
#      docker or docker-compose;
#    - a segment's command name cannot be resolved ($VAR, $(...), backquote,
#      glob, brace), so it could be one of them;
#    - the word sbt, sbtn, docker or docker-compose appears anywhere in the
#      lowercased, de-quoted or variable-stripped text (substitutions,
#      find -exec, heredocs). This also asks for commands that only mention
#      the word, for example 'grep -n docker F' (accepted false positive).
#    A regex error asks (fail closed); a failure to print the decision denies.
FA_NAME_RE='(^|[^a-z0-9_.-])(sbtn?|docker(-compose)?)([^a-z0-9_.-]|$)'
fa_re() { # $1 text; 0 = match, 1 = no match, 2 = regex error
  local rc=0
  printf '%s\n' "$1" | grep -Eq -- "$FA_NAME_RE" || rc=$?
  [ "$rc" -le 1 ] || rc=2
  return "$rc"
}
fa_exact() { # $1 raw command; 0 = exactly one FA_ALLOW form
  local f p rest
  while IFS= read -r f; do
    [ -n "$f" ] || continue
    case "$f" in
      *" *")
        p="${f% \*} "
        case "$1" in
          "$p"?*)
            rest="${1#"$p"}"
            case "$rest" in *[!A-Za-z0-9\ ._:/@=,+\{\}\'\"-]*) ;; *) return 0 ;; esac ;;
        esac ;;
      *) [ "$1" = "$f" ] && return 0 ;;
    esac
  done <<EOF
$FA_ALLOW
EOF
  return 1
}
fa_ask() { # $1 reason
  jq -nc --arg r "$1" '{hookSpecificOutput: {hookEventName: "PreToolUse", permissionDecision: "ask", permissionDecisionReason: $r}}' \
    || block "forced-ask-failure" "sbt or docker command by $WHO" "the guard could not print its ask decision (fail closed)" "factory-engineer (hook defect)"
  exit 0
}
if [ "$TOOL" = "Bash" ]; then
  FA_WHY=""
  [ -n "$FA_HIT" ] && FA_WHY="runs $FA_HIT"
  [ "$FA_UNRES" -eq 1 ] && FA_WHY="${FA_WHY:+$FA_WHY; }has a command name the guard cannot resolve"
  for FA_T in "$CMD_LC" "$CMD_DEOB" "$CMD_NOVAR"; do
    FA_RC=0; fa_re "$FA_T" || FA_RC=$?
    case "$FA_RC" in
      0) FA_WHY="${FA_WHY:-mentions sbt or docker}"; break ;;
      2) FA_WHY="${FA_WHY:+$FA_WHY; }sbt/docker pattern check failed"; break ;;
    esac
  done
  if [ -n "$FA_WHY" ] && ! fa_exact "$CMD"; then
    fa_ask "guard-dangerous.sh [forced-ask-sbt-docker]: this command $FA_WHY and is not exactly one of the allowed sbt/docker forms (sbt check, sbt -batch check, sbt test, sbt Test/compile, sbt packageAll, sbt -batch packageAll, sbt packageJobs, sbt packageManifest, sbt dockerLocal, sbt checkBaseImagePlatform, docker version, docker buildx version, docker image inspect ..., docker buildx imagetools inspect ...). Human approval required (Phase 13 permission amendment)."
  fi
fi

exit 0
