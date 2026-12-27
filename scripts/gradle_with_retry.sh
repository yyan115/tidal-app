#!/usr/bin/env bash
# Runs Gradle, and starts it again when a download failed.
# Maven Central refuses a download now and then, with the status 429, when many runs of the CI ask at the same time. Gradle shows a refused plugin
# download as a plugin that was not found, without the status, and a download that fails on the network as "Could not GET". The download of Gradle itself
# can fail as well, before Gradle starts. All of that happens before anything is built or tested, so Gradle is started again, up to four times, with a wait that grows. Any
# other failure, such as a failed test, ends the run at once and is never tried again.
# A library, a plugin or a version that is not in the lists of the locked libraries (see build.gradle.kts) ends the run at once as well, and the last
# line says how to bring the lists up to date.
# Usage: scripts/gradle_with_retry.sh ARGUMENTS_OF_GRADLE
set -u
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
# A runner compiles each module once, and the process of the Kotlin compiler ends with the build. The second compiler of Java then takes longer to optimise the code
# of the Kotlin compiler than that saves: without it, Kotlin takes less than half of the processor time. The process on a PC lives on, and there it pays off.
# Without the second compiler, Java makes room for 48 MB of compiled code only, which a large program fills, so the room is named as well.
if [ -n "${GITHUB_ACTIONS:-}" ]; then
  set -- "-Pkotlin.daemon.jvmargs=-Xmx2g -XX:+UseParallelGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=512m" "$@"
fi
for attempt in 1 2 3 4; do
  ./gradlew "$@" 2>&1 | tee "$log"
  code=${PIPESTATUS[0]}
  if [ "$code" -eq 0 ]; then exit 0; fi
  if grep -qF "This can indicate that a dependency has been compromised" "$log"; then
    echo "::error::The file of a library is not the one that gradle/verification-metadata.xml records for its version. Find out why the file changed, and do not record it before. The failure above names the file."
    exit "$code"
  fi
  if grep -qE "Dependency verification failed|dependency lock state|Locking strict mode|enforced by Dependency Locking" "$log"; then
    echo "::error::A library, a plugin or a version is not in the lists of the locked libraries. Run scripts/update_locked_libraries.sh, review the changes of the lists and commit them. The failure above names the library."
    exit "$code"
  fi
  if [ "$attempt" -eq 4 ] || ! grep -qE "status code 429|was not found in any of the following sources|Could not GET 'https?://|IOException: Downloading from https?://.* failed" "$log"; then exit "$code"; fi
  echo "A download was refused (attempt $attempt of 4). Waiting before the next attempt."
  sleep $(( ${RETRY_SECONDS:-60} * attempt ))
done
