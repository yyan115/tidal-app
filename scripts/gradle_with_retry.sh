#!/usr/bin/env bash
# Runs Gradle, and starts it again when a download failed.
# Maven Central refuses a download now and then, with the status 429, when many runs of the CI ask at the same time. Gradle shows a refused plugin
# download as a plugin that was not found, without the status, and a download that fails on the network as "Could not GET". The download of Gradle itself
# can fail as well, before Gradle starts. All of that happens before anything is built or tested, so Gradle is started again, up to four times, with a wait that grows. Any
# other failure, such as a failed test, ends the run at once and is never tried again.
# Usage: scripts/gradle_with_retry.sh ARGUMENTS_OF_GRADLE
set -u
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3 4; do
  ./gradlew "$@" 2>&1 | tee "$log"
  code=${PIPESTATUS[0]}
  if [ "$code" -eq 0 ]; then exit 0; fi
  if [ "$attempt" -eq 4 ] || ! grep -qE "status code 429|was not found in any of the following sources|Could not GET 'https?://|IOException: Downloading from https?://.* failed" "$log"; then exit "$code"; fi
  echo "A download was refused (attempt $attempt of 4). Waiting before the next attempt."
  sleep $(( ${RETRY_SECONDS:-60} * attempt ))
done
