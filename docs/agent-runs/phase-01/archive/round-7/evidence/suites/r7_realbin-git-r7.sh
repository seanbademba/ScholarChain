#!/bin/bash
# Round 7 real-binary arity survey for the --safe-git option allowlist (finding A).
# Scratch repository only; every output path is under <scratch>/r7/realbin-git/.
# For every option in the allowlist spec of the guard under test, runs RAW git
# (installed binary, clean env, no user/system config) as
#     git <sub> <opt> --zz-unknown-probe        (arity: is the next word parsed as an option?)
#     git <sub> <opt> --output=<scratch file>   (does raw git create the file?)
# and prints one line per option. Nothing outside the scratch fixture is written.
# Usage: bash realbin-git-r7.sh <scratch-dir> <guard-to-read-specs-from>
set +u
S="$1"; GSRC="$2"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing: not the scratchpad"; exit 1 ;; esac
F="$S/r7/realbin-git"
rm -rf "$F"; mkdir -p "$F/out"
R="$F/repo"; mkdir -p "$R"; cd "$R" || exit 1
G="$(command -v git)"
gx() { env -i PATH=/usr/bin:/bin HOME=/dev/null GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null LC_ALL=C GIT_PAGER=cat "$G" --no-pager "$@"; }
gx init -q . && printf 'needle\nline2\n' > a.txt && gx add a.txt && gx -c user.email=x@y -c user.name=x commit -qm init
printf 'needle\nline3\n' > a.txt && gx -c user.email=x@y -c user.name=x commit -qam second
echo "git: $(gx --version)"
# Load ONLY the spec definitions (variables and sg_spec) from the guard under test.
SPECS="$F/specs.sh"
sed -n '/^SG_DIFF_L=/,/^safe_git_args_ok() /p' "$GSRC" | sed '$d' > "$SPECS"
# shellcheck disable=SC1090
. "$SPECS"
n=0
for sub in status diff log show blame ls-files ls-tree rev-parse grep shortlog describe cat-file merge-base name-rev rev-list diff-tree; do
  sg_spec "$sub" || { echo "no spec for $sub"; continue; }
  tail_args=()
  case "$sub" in blame) tail_args=(a.txt) ;; grep) tail_args=(needle) ;; cat-file) tail_args=(HEAD) ;; ls-tree) tail_args=(HEAD) ;; esac
  opts=""
  for o in $SG_L; do opts="$opts ${o%[=?:]}"; done
  c="$SG_S1$SG_S2"
  while [ -n "$c" ]; do opts="$opts -${c%"${c#?}"}"; c="${c#?}"; done
  for o in $opts; do
    n=$((n+1))
    out="$F/out/$sub$(printf '%s' "$o" | tr -c 'A-Za-z0-9' '_').txt"
    e1="$(gx "$sub" "$o" --zz-unknown-probe "${tail_args[@]}" 2>&1 >/dev/null | head -n 1)"; r1=$?
    case "$e1" in *zz-unknown-probe*) ar="next-word-parsed-as-option" ;; *) ar="next-word-consumed-or-ignored" ;; esac
    gx "$sub" "$o" "--output=$out" "${tail_args[@]}" >/dev/null 2>&1; r2=$?
    cr=no; [ -e "$out" ] && cr=YES
    printf '%-10s %-24s arity:%-31s raw-git --output created:%-3s rc=%s | %s\n' "$sub" "$o" "$ar" "$cr" "$r2" "$(printf '%s' "$e1" | cut -c1-90)"
  done
done
echo "SUMMARY: $n options surveyed; YES rows show raw git creating the file when the option is followed by a separate --output=<file> word"
