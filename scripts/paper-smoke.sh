#!/usr/bin/env bash
# Resolve specific Paper builds from the official downloads service.
set -Eeuo pipefail

if (( $# == 0 )); then
  echo "Usage: bash scripts/paper-smoke.sh <paper-version> [<paper-version> ...]" >&2
  exit 2
fi

for version in "$@"; do
  case "$version" in
    26.2) build=135 ;;
    26.3) build=277 ;;
    26.4) build=71 ;; # Alpha for Minecraft 26.4. Never silently substitute 26.4.1.
    *) echo "Unsupported Paper test version $version" >&2; exit 2 ;;
  esac
  root="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/cloverchat-paper-$version.XXXXXX")"
  echo "=== Paper $version build $build ==="
  fetch=(curl -fsSL --retry 4 --connect-timeout 20 --max-time 180
    -A "CloverChat-CI/1.12.0 (slyphmp4@users.noreply.github.com)")
  meta="$("${fetch[@]}" "https://fill.papermc.io/v3/projects/paper/versions/$version/builds/$build")"
  url="$(jq -er '.downloads["server:default"].url' <<< "$meta")"
  sha="$(jq -er '.downloads["server:default"].checksums.sha256' <<< "$meta")"
  "${fetch[@]}" "$url" -o "$root/server.jar"
  printf '%s  %s\n' "$sha" "$root/server.jar" | sha256sum --check --strict
  bash scripts/server-smoke.sh "$root" "$version" paper
done
