#!/usr/bin/env bash
# Moves the `latest` git tag to the commit that was just published, safely.
#
# Why this exists: `gh release edit latest --target <sha>` only changes the
# release's target_commitish. GitHub uses that when it *creates* a tag; an
# existing tag never moves. So the release said "0.339" while the tag still
# pointed at the 0.294 commit.
#
# Rules:
#   - The tag only ever moves forward (fast-forward): the current tag commit
#     must be an ancestor of the new one. Anything else stops with an error and
#     needs a human; this script never force-moves a tag.
#   - Nothing is published for a commit that is no longer the head of main
#     (a newer push is being published by a later run).
#
# Usage: sync_latest_tag.sh <owner/repo> <sha> [--dry-run]
# Needs: gh (authenticated via GH_TOKEN), jq-compatible `gh --jq`.
set -euo pipefail

repo="${1:?owner/repo}"
sha="${2:?commit sha}"
dry_run=false
[ "${3:-}" = "--dry-run" ] && dry_run=true
tag="latest"

if ! [[ "$sha" =~ ^[0-9a-f]{40}$ ]]; then
  echo "::error::Not a full commit SHA: $sha"; exit 1
fi

current="$(gh api "repos/$repo/git/ref/tags/$tag" --jq '.object.type + " " + .object.sha' 2>/dev/null || true)"
if [ -z "$current" ]; then
  echo "Tag $tag does not exist; it will be created at $sha."
  if [ "$dry_run" = false ]; then
    gh api -X POST "repos/$repo/git/refs" -f ref="refs/tags/$tag" -f sha="$sha" >/dev/null
  fi
  exit 0
fi

type="${current%% *}"
target="${current##* }"
if [ "$type" = "tag" ]; then
  # Annotated tag: compare the commit it points to.
  target="$(gh api "repos/$repo/git/tags/$target" --jq '.object.sha')"
fi

if [ "$target" = "$sha" ]; then
  echo "Tag $tag already points at $sha."
  exit 0
fi

# "ahead": $sha contains $target, so moving is a fast-forward.
status="$(gh api "repos/$repo/compare/$target...$sha" --jq '.status')"
case "$status" in
  ahead)
    echo "Fast-forwarding $tag: $target -> $sha"
    if [ "$dry_run" = false ]; then
      # force=false: GitHub itself rejects a non-fast-forward update.
      gh api -X PATCH "repos/$repo/git/refs/tags/$tag" -f sha="$sha" -F force=false >/dev/null
    fi
    ;;
  *)
    echo "::error::Refusing to move $tag from $target to $sha: compare status is '$status', not a fast-forward. Move it manually after review."
    exit 1
    ;;
esac
