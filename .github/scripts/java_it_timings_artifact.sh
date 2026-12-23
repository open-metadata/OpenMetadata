#!/usr/bin/env bash
# The refreshed Java IT timings travel as the java-it-timings artifact of main's nightly
# (ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings).
#
#   java_it_timings_artifact.sh latest          prints the newest artifact's id, or nothing
#   java_it_timings_artifact.sh fetch ID FILE   writes that artifact's it-timings.json to FILE
#
# Needs GH_TOKEN with actions: read and GITHUB_REPOSITORY.
set -euo pipefail

ARTIFACT=java-it-timings

latest() {
  # Only runs of main's own code count: a pull request, or a fork's branch that is also named
  # main, could upload an artifact of the same name. The API lists the newest first.
  gh api "repos/$GITHUB_REPOSITORY/actions/artifacts?name=$ARTIFACT&per_page=100" --jq '
    [.artifacts[] | select((.expired | not)
      and .workflow_run.head_branch == "main"
      and .workflow_run.head_repository_id == .workflow_run.repository_id)][0].id // empty'
}

fetch() {
  local id="$1" file="$2" zip
  zip="$(mktemp)"
  gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$id/zip" > "$zip"
  unzip -p "$zip" it-timings.json > "$file"
  rm -f "$zip"
}

case "${1:-}" in
  latest) latest ;;
  fetch) fetch "$2" "$3" ;;
  *) echo "usage: $0 latest | fetch ID FILE" >&2; exit 2 ;;
esac
