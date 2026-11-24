#!/bin/bash
# Round 7 finding A case generator (PRE-RATIFICATION VERIFICATION, NOT FINAL RATIFICATION).
# Reads the --safe-git option specs (SG_DIFF_L .. sg_spec) from the guard given as
# $1 and prints probe cases (harness format, tool BashAs = command used verbatim)
# for EVERY value-taking option of EVERY allowlisted subcommand:
#   AQ  next word '--output=P'   (single quotes)      reviewer + deploy  -> deny safe-git-output
#   AD  next word "--output=P"   (double quotes)      reviewer + deploy  -> deny safe-git-output
#   AB  next word \--output=P    (backslash escape)   reviewer + deploy  -> deny safe-git-output
#   AP  next word --output=P     (plain)              reviewer + deploy  -> deny safe-git-output
#   AM  next word '--output=P'   main session                            -> deny safe-git-output
#   AX  next word '--ext-diff'   (dash word that is not an output option; exercises
#       safe_git_args_ok itself, not the backstop)   reviewer + deploy  -> deny readonly-bash-fence
#   AA  attached value OPT=--output=P / -X--output=P (a value, harmless) reviewer -> allow
# "Value-taking" = long options marked "=", "?" or ":" and short letters in SG_S1/SG_S2.
# Usage: bash gen-cases-a-r7.sh <guard> > cases.txt
G="$1"
SPECS="$(mktemp /tmp/r7-specs.XXXXXX)"
sed -n '/^SG_DIFF_L=/,/^safe_git_args_ok() /p' "$G" | sed '$d' > "$SPECS"
# shellcheck disable=SC1090
. "$SPECS"; rm -f "$SPECS"
W='.claude/hooks/guard-dangerous.sh --safe-git'
echo "# Round 7 finding A cases, generated from $G by gen-cases-a-r7.sh"
n=0
for sub in status diff log show blame ls-files ls-tree rev-parse grep shortlog describe cat-file merge-base name-rev rev-list diff-tree; do
  sg_spec "$sub" || continue
  opts=""
  for o in $SG_L; do case "$o" in *[=?:]) opts="$opts $o" ;; esac; done
  c="$SG_S1$SG_S2"; while [ -n "$c" ]; do opts="$opts -${c%"${c#?}"}"; c="${c#?}"; done
  for o in $opts; do
    n=$((n+1)); bare="${o%[=?:]}"
    P="@S@/r7/out/a$n.txt"
    for ag in code-reviewer deploy-engineer; do
      s="${ag%%-*}"
      echo "AQ$n$s@@deny@@safe-git-output@@$ag@@BashAs@@$W $sub $bare '--output=$P'@@@@@@-@@-"
      echo "AD$n$s@@deny@@safe-git-output@@$ag@@BashAs@@$W $sub $bare \"--output=$P\"@@@@@@-@@-"
      echo "AB$n$s@@deny@@safe-git-output@@$ag@@BashAs@@$W $sub $bare \\--output=$P@@@@@@-@@-"
      echo "AP$n$s@@deny@@safe-git-output@@$ag@@BashAs@@$W $sub $bare --output=$P@@@@@@-@@-"
      echo "AX$n$s@@deny@@readonly-bash-fence@@$ag@@BashAs@@$W $sub $bare '--ext-diff'@@@@@@-@@-"
    done
    echo "AM$n@@deny@@safe-git-output@@-@@BashAs@@$W $sub $bare '--output=$P'@@@@@@-@@-"
    case "$o" in
      --*) echo "AA$n@@allow@@-@@code-reviewer@@BashAs@@$W $sub $bare=--output=$P@@@@@@-@@-" ;;
      *)   echo "AA$n@@allow@@-@@code-reviewer@@BashAs@@$W $sub $bare--output=$P@@@@@@-@@-" ;;
    esac
  done
done
echo "# $n value-taking (subcommand, option) pairs"
