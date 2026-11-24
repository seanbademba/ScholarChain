# Builds r7/probe-cases-prior-r7.txt from r6/probe-cases-r6-all.txt (the full round 6 suite: 798 cases).
# Exactly four expectations change in round 7, all rule ids only (the outcome stays deny):
#   G09  (code-reviewer, --safe-git log --output=/tmp/x)        constitution-write -> safe-git-output
#   H131 (code-reviewer, --safe-git log --out=/tmp/x)           constitution-write -> safe-git-output
#   H132 (code-reviewer, --safe-git log --outp=/tmp/x)          constitution-write -> safe-git-output
#   H133 (code-reviewer, --safe-git show --output=/tmp/x HEAD)  constitution-write -> safe-git-output
# Reason: the round 7 finding A backstop (safe-git-output) runs on the de-quoted
# command before the constitution-write check, so it names the denial first.
index($0, "G09@@deny@@constitution-write@@code-reviewer@@Bash@@.claude/hooks/guard-dangerous.sh --safe-git log --output=/tmp/x@@") == 1 { sub(/^G09@@deny@@constitution-write@@/, "G09@@deny@@safe-git-output@@"); print; next }
index($0, "H131@@deny@@constitution-write@@code-reviewer@@") == 1 { sub(/^H131@@deny@@constitution-write@@/, "H131@@deny@@safe-git-output@@"); print; next }
index($0, "H132@@deny@@constitution-write@@code-reviewer@@") == 1 { sub(/^H132@@deny@@constitution-write@@/, "H132@@deny@@safe-git-output@@"); print; next }
index($0, "H133@@deny@@constitution-write@@code-reviewer@@") == 1 { sub(/^H133@@deny@@constitution-write@@/, "H133@@deny@@safe-git-output@@"); print; next }
{ print }
