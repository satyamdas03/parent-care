#!/usr/bin/env bash
# Keeps HOME_REPO.md in step with the repo.
#   refresh            rewrite the file map from the files git tracks
#   check BASE HEAD    fail if BASE..HEAD changes the project but not the written part of the page
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
PAGE=HOME_REPO.md

# The page without its generated file map. Prints nothing if the page is missing.
written_part() {
  git show "$1:$PAGE" 2>/dev/null | sed '/<!-- AUTO:START -->/,/<!-- AUTO:END -->/d' || true
}

case "${1:-}" in
  refresh)
    grep -q '<!-- AUTO:START -->' "$PAGE" && grep -q '<!-- AUTO:END -->' "$PAGE" ||
      { echo "$PAGE has lost its AUTO markers; restore them." >&2; exit 1; }
    tmp=$(mktemp)
    {
      sed '/<!-- AUTO:START -->/q' "$PAGE"
      echo '```text'
      git ls-files
      echo '```'
      sed -n '/<!-- AUTO:END -->/,$p' "$PAGE"
    } > "$tmp"
    cat "$tmp" > "$PAGE"
    rm -f "$tmp"
    ;;
  check)
    head=$3
    base=$(git merge-base "$2" "$head" 2>/dev/null) || base=$2   # ignore newer work on the target branch
    changed=$(git diff --name-only "$base" "$head" -- . ":(exclude)$PAGE")
    [ -n "$changed" ] || exit 0
    if [ "$(written_part "$base")" = "$(written_part "$head")" ]; then
      echo "$PAGE was not updated for these changes:" >&2
      echo "$changed" | sed 's/^/  /' >&2
      echo "Add a line to its Daily log, correct anything now untrue, commit, and push again." >&2
      exit 1
    fi
    ;;
  *) echo "usage: $0 refresh | check BASE HEAD" >&2; exit 2 ;;
esac
