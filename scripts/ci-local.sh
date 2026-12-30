#!/usr/bin/env bash
# Run what .github/workflows/ci.yml runs, so a clean local run means a clean CI job. Keep the two in step.
# Usage: scripts/ci-local.sh        the pull request job: selected tests, style and Error Prone
#        scripts/ci-local.sh full   the push-to-main job: whole suite and the 95% coverage gate
# The selection compares commits with origin/main (fetch first); an unclean worktree runs everything.
# MVN_SLOT, if set, is a wrapper put before Maven (the fast-loop mvnslot.sh).
# Not reproduced here: CI's JDK distribution and its test merge of the branch into main.
set -euo pipefail
cd "$(dirname "$0")/.."
case ${1:-pr} in
  pr | full) want=${1:-pr} ;;
  *) echo "usage: ci-local.sh [full]" >&2; exit 64 ;;
esac
# The samples must use their scripted placeholders, as in CI.
unset LLM_BACKEND
mvn() { ${MVN_SLOT:+"$MVN_SLOT"} ./mvnw -B -ntp "$@"; }

python3 -I .github/scripts/test_select_tests.py
mode=full tests=''
if [ "$want" = pr ]; then
  status=$(git status --porcelain)
  if [ -n "$status" ]; then
    echo "ci-local.sh: uncommitted changes, running the whole suite"
  else
    base=$(git merge-base origin/main HEAD)
    selection=$(python3 -I .github/scripts/select_tests.py "$base" HEAD)
    echo "$selection"
    mode=$(sed -n 's/^mode=//p' <<<"$selection")
    tests=$(sed -n 's/^tests=//p' <<<"$selection")
  fi
fi
case $mode in
  selected) mvn verify -Djacoco.skip=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest="$tests" ;;
  none) mvn verify -Djacoco.skip=true -DskipTests ;;
  *) mvn verify ;;
esac
