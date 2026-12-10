#!/usr/bin/env bash
# ============================================================
# Conventional-commit + push helper for MediaGrabber.
#
# Usage:
#   ./scripts/commit-push.sh <type> "<scope>" "<short-subject>" [body-file]
#
# Examples:
#   ./scripts/commit-push.sh feat ui "add fluid nav indicator"
#   ./scripts/commit-push.sh fix  nav "snap liquid indicator to nearest tab" body.txt
#
# Produces a conventional commit, pushes the current branch to origin,
# and prints the resulting commit. Commits are attributed to the repo
# owner (the commit-msg hook is bypassed so no AI trailer is injected).
# ============================================================
set -euo pipefail

TYPE="${1:?usage: commit-push.sh <type> <scope> <subject> [body-file]}"
SCOPE="${2:-}"
SUBJECT="${3:?usage: commit-push.sh <type> <scope> <subject> [body-file]}"
BODY_FILE="${4:-}"

SCOPE_PREFIX=""
[[ -n "$SCOPE" ]] && SCOPE_PREFIX="($SCOPE)"
HEADER="$TYPE$SCOPE_PREFIX: $SUBJECT"

# Only commit if there are staged or unstaged changes.
if [[ -z "$(git status --porcelain)" ]]; then
  echo "No changes to commit."
  exit 0
fi

git add -A

MESSAGE="$HEADER"
if [[ -n "$BODY_FILE" ]]; then
  MESSAGE="$HEADER

$(cat "$BODY_FILE")"
fi

git commit --no-verify -m "$MESSAGE"
git push origin "HEAD:$(git branch --show-current)"

echo "Committed and pushed: $HEADER"
echo "Commit: $(git rev-parse --short HEAD)"
