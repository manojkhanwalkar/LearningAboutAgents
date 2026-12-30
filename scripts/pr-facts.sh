#!/usr/bin/env bash
# Template: measured facts for a PR's findings table, so the lead never copies numbers from a hand-back.
# Usage: scripts/pr-facts.sh <pr-number> [worktree] [test-dir]
# Prints changed lines, the @Test count under test-dir (default src/test/java) and the CI check summary.
set -euo pipefail
pr=${1:?pr number}; wt=${2:-.}; td=${3:-src/test/java}
gh pr view "$pr" --json additions,deletions,mergeStateStatus,headRefOid \
  -q '"changed lines: \(.additions + .deletions) (+\(.additions) -\(.deletions)); state: \(.mergeStateStatus); head: \(.headRefOid[0:7])"'
echo "@Test methods: $(grep -rEh '^\s*@(Test|ParameterizedTest|RepeatedTest|TestFactory)' "$wt/$td" | wc -l)"
gh pr checks "$pr" --json name,bucket -q '.[] | "\(.bucket)\t\(.name)"' | sort | uniq -c
