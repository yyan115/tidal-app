#!/usr/bin/env bash
# Sets the version of Kotlin in gradle/libs.versions.toml to the newest one that CodeQL can read (see .github/workflows/codeql.yml).
# The checkout of the CodeQL job is changed with it before the build, and scripts/update_locked_libraries.sh records the files of this version with it.
# Start Gradle with -PlibraryLocks=off afterwards, because the lock files name the version of the app. With them Gradle would take that version
# again and say nothing.
# Usage: scripts/kotlin_for_codeql.sh
set -euo pipefail
cd "$(dirname "$0")/.."
version=2.4.21
sed -i "s/^kotlin = .*/kotlin = \"$version\"/" gradle/libs.versions.toml
grep -q "^kotlin = \"$version\"$" gradle/libs.versions.toml
