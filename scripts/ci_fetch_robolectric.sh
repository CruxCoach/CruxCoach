#!/usr/bin/env bash
# CI only: puts Robolectric's Android runtimes into the local Maven repository before the unit tests run.
#
# Robolectric fetches them itself while a test runs, one plain request each and no retry. When Maven
# Central answers one of them with 429, every test class that needs that runtime fails. curl retries
# with a growing pause (and honours Retry-After); Robolectric then finds the files and fetches nothing.
#
# A connection can also fall silent in the middle of a file, which held a test job for over 40 minutes.
# The files come at 100 MB/s and more, so one that stays under 0.5 MB/s for 20 seconds is asked for again.
#
# When a Retry-After asks for a longer wait than --retry-max-time allows, curl gives up at once, and some
# versions then report success although there is no file. So only the file counts, not curl's exit code alone,
# and a runtime that is missing after a quick refusal is asked for again after a short pause.
#
# A runtime that still cannot be fetched is not an error here: Robolectric tries it once more.
# A file with a wrong checksum is.
#
# usage: ci_fetch_robolectric.sh [list]   (default: robolectric-jars.txt next to this script)
set -euo pipefail

LIST="${1:-$(dirname "$0")/robolectric-jars.txt}"
BASE_URL="${ROBOLECTRIC_BASE_URL:-https://repo.maven.apache.org/maven2}"
LOCAL_REPO="${ROBOLECTRIC_LOCAL_REPO:-$HOME/.m2/repository}"
RETRIES="${ROBOLECTRIC_RETRIES:-8}"
STALL_SECONDS="${ROBOLECTRIC_STALL_SECONDS:-20}"
PAUSES="${ROBOLECTRIC_PAUSES:-20 60}"

matches() { [ -f "$1" ] && [ "$(sha256sum "$1" | cut -d' ' -f1)" = "$2" ]; }

# fetch <url> <file>: true only when curl succeeded and the file has content.
fetch() {
  if curl --fail --silent --show-error --location --connect-timeout 20 --max-time 300 \
      --speed-limit 500000 --speed-time "$STALL_SECONDS" \
      --retry "$RETRIES" --retry-all-errors --retry-max-time 600 --output "$2" "$1" && [ -s "$2" ]; then
    return 0
  fi
  rm -f "$2"
  return 1
}

# The same with up to one more try per pause. After minutes of curl's own retries there is none.
fetch_patiently() {
  local started=$SECONDS pause
  fetch "$1" "$2" && return 0
  for pause in $PAUSES; do
    [ $((SECONDS - started)) -lt 180 ] || return 1
    sleep "$pause"
    fetch "$1" "$2" && return 0
  done
  return 1
}

while read -r version sha256 _; do
  case "$version" in ''|'#'*) continue;; esac
  path="org/robolectric/android-all-instrumented/$version"
  jar="android-all-instrumented-$version.jar"
  target="$LOCAL_REPO/$path/$jar"
  if matches "$target" "$sha256"; then
    echo "present  $version"
    continue
  fi
  mkdir -p "$(dirname "$target")"
  if ! fetch_patiently "$BASE_URL/$path/$jar" "$target.part"; then
    echo "::warning::Robolectric runtime $version was not fetched; the tests will try it themselves"
    continue
  fi
  if ! matches "$target.part" "$sha256"; then
    rm -f "$target.part"
    echo "::error::Robolectric runtime $version has another checksum than robolectric-jars.txt"
    exit 1
  fi
  mv -f "$target.part" "$target"
  echo "fetched  $version"
done < "$LIST"
