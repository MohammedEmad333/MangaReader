#!/usr/bin/env bash
# Refuses to publish unless the app version is a new release.
#
#   check_release_version.sh <owner/repo> [<tag>]
#
# Checks, in order:
#   1. versionName can be read from app/build.gradle.kts;
#   2. docs/releases/v<version>.md exists and is not empty;
#   3. the version currently published on <tag> (default: latest) can be
#      determined from its title "Yomu v<version>" - if the release exists
#      but its version cannot be read, publishing stops;
#   4. the new version is strictly newer than the published one (the same
#      version is never published twice).
# A missing release (first publish) is allowed. Prints version=<v> for
# $GITHUB_OUTPUT. Needs an authenticated gh.
set -euo pipefail

repo="${1:?owner/repo}"
tag="${2:-latest}"

version="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n1)"
if ! [[ "$version" =~ ^[0-9]+(\.[0-9]+)*$ ]]; then
  echo "::error::Could not read a numeric versionName from app/build.gradle.kts (got '${version}')."
  exit 1
fi

notes="docs/releases/v${version}.md"
[ -s "$notes" ] || { echo "::error::Missing release notes: $notes"; exit 1; }

if ! view="$(gh release view "$tag" --repo "$repo" --json name --jq .name 2>&1)"; then
  if grep -qi "release not found" <<< "$view"; then
    echo "No release '$tag' exists yet; $version will be the first."
    echo "version=$version"
    exit 0
  fi
  echo "::error::Could not read the current '$tag' release: $view"
  exit 1
fi

published="$(sed -n 's/^Yomu v\([0-9][0-9.]*\)$/\1/p' <<< "$view")"
if [ -z "$published" ]; then
  echo "::error::Cannot determine the published version from release title '$view'; refusing to publish."
  exit 1
fi

if [ "$version" = "$published" ]; then
  echo "::error::Version $version is already published. Bump versionCode/versionName first."
  exit 1
fi
newest="$(printf '%s\n%s\n' "$version" "$published" | sort -V | tail -n1)"
if [ "$newest" != "$version" ]; then
  echo "::error::Version $version is older than the published $published; refusing to publish."
  exit 1
fi

echo "Publishing $version (currently published: $published)."
echo "version=$version"
