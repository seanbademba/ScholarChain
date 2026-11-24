#!/bin/bash
# Round 7 finding A, real binary (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
# Scratch repository only; every target file is under <scratch>/r7/rbw/out/.
# For EVERY value-taking option of every allowlisted --safe-git subcommand (specs
# read from the round 7 guard), with the next argv word "--output=<scratch file>":
#   raw  : installed git, clean env (shows what git itself does)
#   r6   : the round 6 wrapper  (<baseline-r7>/guard-dangerous.sh --safe-git -C repo ...)
#   r7   : the round 7 wrapper  (<r7 guard> --safe-git -C repo ...)
# and records the exit status and whether the file was created. Quoting cannot
# be expressed at argv level ('--output=F', "--output=F", \--output=F and
# --output=F are the same argv word); the hook-level cases cover the spellings.
# Usage: bash realbin-wrapper-r7.sh <scratch> <round6-guard> <round7-guard>
set +u
S="$1"; G6="$2"; G7="$3"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing: not the scratchpad"; exit 1 ;; esac
D="$S/r7/rbw"; rm -rf "$D"; mkdir -p "$D/out"
R="$D/repo"; mkdir -p "$R"; cd "$R" || exit 1
GIT="$(command -v git)"
gx() { env -i PATH=/usr/bin:/bin HOME=/dev/null GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null LC_ALL=C GIT_PAGER=cat "$GIT" --no-pager "$@" </dev/null; }
gx init -q . && printf 'needle\nline2\n' > a.txt && gx add a.txt && gx -c user.email=x@y -c user.name=x commit -qm init
printf 'needle\nline3\n' > a.txt && gx -c user.email=x@y -c user.name=x commit -qam second
echo "git: $(gx --version)   repo: $R"
SPECS="$D/specs.sh"
sed -n '/^SG_DIFF_L=/,/^safe_git_args_ok() /p' "$G7" | sed '$d' > "$SPECS"
# shellcheck disable=SC1090
. "$SPECS"
n=0; raw_yes=0; r6_yes=0; r7_yes=0; r7_ok=0
run() { # $1 label, $2 file, then command...
  local lbl="$1" f="$2"; shift 2
  rm -f "$f"; "$@" >/dev/null 2>&1 </dev/null; local rc=$?
  if [ -e "$f" ]; then printf '%s=rc%s:CREATED ' "$lbl" "$rc"; return 10; else printf '%s=rc%s:none ' "$lbl" "$rc"; return 0; fi
}
for sub in status diff log show blame ls-files ls-tree rev-parse grep shortlog describe cat-file merge-base name-rev rev-list diff-tree; do
  sg_spec "$sub" || continue
  tail_args=()
  case "$sub" in blame) tail_args=(a.txt) ;; grep) tail_args=(needle) ;; ls-tree|diff-tree|rev-list|shortlog|show) tail_args=(HEAD) ;; esac
  opts=""
  for o in $SG_L; do case "$o" in *[=?:]) opts="$opts ${o%[=?:]}" ;; esac; done
  c="$SG_S1$SG_S2"; while [ -n "$c" ]; do opts="$opts -${c%"${c#?}"}"; c="${c#?}"; done
  for o in $opts; do
    n=$((n+1)); F="$D/out/w$n.txt"
    line="$(printf '%-9s %-22s ' "$sub" "$o")"
    r="$(run raw "$F" gx "$sub" "$o" "--output=$F" "${tail_args[@]}")"; [ $? -eq 10 ] && raw_yes=$((raw_yes+1)); line="$line$r"
    r="$(run r6 "$F" bash "$G6" --safe-git -C "$R" "$sub" "$o" "--output=$F" "${tail_args[@]}")"; [ $? -eq 10 ] && r6_yes=$((r6_yes+1)); line="$line$r"
    r="$(run r7 "$F" bash "$G7" --safe-git -C "$R" "$sub" "$o" "--output=$F" "${tail_args[@]}")"; rc7=$?
    [ "$rc7" -eq 10 ] && r7_yes=$((r7_yes+1)); line="$line$r"
    case "$r" in r7=rc64:none*) r7_ok=$((r7_ok+1)) ;; esac
    echo "$line"
  done
done
echo "---- named scenarios (review-report 5.1)"
for spec in "shortlog --format" "log --format" "show --format" "diff-tree --format" "diff --unified" "log --unified" "show --unified"; do
  n=$((n+1)); F="$D/out/named$n.txt"; set -- $spec
  tail_args=(); case "$1" in show|diff-tree|shortlog) tail_args=(HEAD) ;; esac
  line="$(printf '%-9s %-22s ' "$1" "$2")"
  r="$(run raw "$F" gx "$1" "$2" "--output=$F" "${tail_args[@]}")"; [ $? -eq 10 ] && raw_yes=$((raw_yes+1)); line="$line$r"
  r="$(run r6 "$F" bash "$G6" --safe-git -C "$R" "$1" "$2" "--output=$F" "${tail_args[@]}")"; [ $? -eq 10 ] && r6_yes=$((r6_yes+1)); line="$line$r"
  r="$(run r7 "$F" bash "$G7" --safe-git -C "$R" "$1" "$2" "--output=$F" "${tail_args[@]}")"; [ $? -eq 10 ] && r7_yes=$((r7_yes+1)); line="$line$r"
  case "$r" in r7=rc64:none*) r7_ok=$((r7_ok+1)) ;; esac
  echo "$line"
done
echo "---- '--' then --output, and -o forms (r7 must refuse with 64 and create nothing)"
for spec in "log -- --output=@F" "grep -e needle -- --output=@F" "ls-files -o@F" "log -o @F" "diff -o@F"; do
  n=$((n+1)); F="$D/out/misc$n.txt"; args=()
  for w in $spec; do args[${#args[@]}]="${w//@F/$F}"; done
  line="$(printf '%-40s ' "$spec")"
  r="$(run raw "$F" gx "${args[@]}")"; [ $? -eq 10 ] && raw_yes=$((raw_yes+1)); line="$line$r"
  r="$(run r6 "$F" bash "$G6" --safe-git -C "$R" "${args[@]}")"; [ $? -eq 10 ] && r6_yes=$((r6_yes+1)); line="$line$r"
  r="$(run r7 "$F" bash "$G7" --safe-git -C "$R" "${args[@]}")"; [ $? -eq 10 ] && r7_yes=$((r7_yes+1)); line="$line$r"
  case "$r" in r7=rc64:none*) r7_ok=$((r7_ok+1)) ;; esac
  echo "$line"
done
echo "---- legitimate forms through the r7 wrapper (must run, rc 0)"
legit_ok=0; legit_n=0
for spec in "log --format=%h -2" "log --oneline -n 2" "diff --unified=1 HEAD~1" "diff -U1 HEAD~1" "log --grep needle --author x" "grep -e needle" "grep -e-x" "shortlog --format=%an -s HEAD" "ls-files --format %(path)" "log --oneline -- a.txt" "diff --stat HEAD~1"; do
  legit_n=$((legit_n+1)); set -- $spec
  out="$(bash "$G7" --safe-git -C "$R" "$@" 2>&1 </dev/null)"; rc=$?
  case "$spec" in "grep -e-x"|"log --grep needle --author x") want="0|1" ;; *) want=0 ;; esac
  case "|$want|" in *"|$rc|"*) legit_ok=$((legit_ok+1)); st=PASS ;; *) st=FAIL ;; esac
  printf '%s r7 %-34s rc=%s %s\n' "$st" "$spec" "$rc" "$(printf '%s' "$out" | head -n 1 | cut -c1-60)"
done
leftover="$(find "$D/out" -type f | wc -l | tr -d ' ')"
echo "SUMMARY realbin-wrapper r7: $n probes; raw git created the file in $raw_yes; round 6 wrapper created it in $r6_yes; round 7 wrapper created it in $r7_yes and refused (rc 64, nothing created) $r7_ok/$n; legitimate forms $legit_ok/$legit_n; files left in out/: $leftover (removed per probe)"
