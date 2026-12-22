#!/usr/bin/env bash
# Writes the lists of the locked libraries again, after a change of a library, a plugin, a version or a Gradle setting that brings a library.
# The lists are the lock files (gradle.lockfile and buildscript-gradle.lockfile of the root and of each module, settings-gradle.lockfile) and the
# checksums in gradle/verification-metadata.xml. Gradle checks every build against them, so a pull request that changes a library fails until
# this script has run and its result is committed. Review what the lists gained and lost before the commit.
#
# Gradle runs twice.
# 1. The first run takes the tasks of every call of Gradle in the workflows (scripts/gradle_calls.py), so that every library that a job needs is
#    resolved, and resolveAndLockAll, which resolves the rest. It writes the lock files and the checksums.
# 2. The second run adds the checksums of the libraries that the lock files do not hold: those of the version of Kotlin that the CodeQL job builds
#    with, JaCoCo for the coverage report of the device tests, and the tools of the Android build for the other operating systems.
# The tasks that run tests or need a device read their libraries and do not run (scripts/update_locked_libraries.init.gradle). The tasks run
# without the build cache, because a task that Gradle takes from the cache resolves nothing. The libraries are asked for again, because Gradle
# writes the checksum of a file only when it reads the file, and it reads none that its cache holds already.
#
# The lists are written from nothing, so that a library that is no longer used leaves them. A version that is in the old and in the new list must
# have the same checksum. A file that changed under the same version is refused, and the old lists stay.
# Usage: scripts/update_locked_libraries.sh
# The variable GRADLE names another command than ./gradlew, such as a script that waits for its turn.
set -euo pipefail
cd "$(dirname "$0")/.."
metadata=gradle/verification-metadata.xml
catalog=gradle/libs.versions.toml
tasks="$(python3 scripts/gradle_calls.py)"
kotlin_tasks="$(python3 scripts/gradle_calls.py --other-kotlin)"
[ -n "$tasks" ] || { echo "The workflows have no call of Gradle." >&2; exit 1; }

lock_files() { find . -name '*gradle.lockfile' -not -path './.git/*' -not -path '*/build/*' -print0; }
old="$(mktemp -d)"
[ ! -f "$metadata" ] || cp "$metadata" "$old/metadata.xml"
cp "$catalog" "$old/catalog.toml"
lock_files | tar --null --files-from=- --create --file="$old/locks.tar"
finished=no
restore() {
  # The second run builds with another version of Kotlin, so the catalog comes back in every case.
  cp "$old/catalog.toml" "$catalog"
  if [ "$finished" = no ]; then
    lock_files | xargs -0 -r rm -f
    tar --extract --file="$old/locks.tar"
    rm -f "$metadata"
    [ ! -f "$old/metadata.xml" ] || cp "$old/metadata.xml" "$metadata"
    echo "The lists are as they were." >&2
  fi
  rm -rf "$old"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

lock_files | xargs -0 -r rm -f
# The lists start empty. A development environment also fetches the sources and the documentation of the libraries, which no build reads. Without this
# exception it could not open the project.
cat > "$metadata" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<verification-metadata xmlns="https://schema.gradle.org/dependency-verification">
   <configuration>
      <verify-metadata>true</verify-metadata>
      <verify-signatures>false</verify-signatures>
      <trusted-artifacts>
         <trust file=".*-(sources|javadoc)[.]jar" regex="true" reason="Read by a development environment only, and never part of a build"/>
      </trusted-artifacts>
   </configuration>
   <components/>
</verification-metadata>
XML
read -r -a gradle <<< "${GRADLE:-./gradlew}"
gradle+=(--no-daemon --no-build-cache --rerun-tasks --refresh-dependencies --init-script scripts/update_locked_libraries.init.gradle)
gradle+=(--write-verification-metadata sha256)
# shellcheck disable=SC2086
"${gradle[@]}" --write-locks $tasks resolveAndLockAll
aapt2="$(sed -n 's/.*<component group="com.android.tools.build" name="aapt2" version="\([^"]*\)".*/\1/p' "$metadata")"
[ -z "$kotlin_tasks" ] || scripts/kotlin_for_codeql.sh
# shellcheck disable=SC2086
"${gradle[@]}" -PlibraryLocks=off -Pcoverage "-Paapt2Version=$aapt2" $kotlin_tasks :app:assembleDebug fetchToolsOfOtherSystems

python3 - "$old/metadata.xml" "$metadata" <<'PYTHON'
import pathlib
import sys
import xml.etree.ElementTree as ET

NAMESPACE = "{https://schema.gradle.org/dependency-verification}"


def checksums(path):
    """The SHA-256 values of each file, by group, name, version and file name. A file with two contents has a second value below the first."""
    found = {}
    if not pathlib.Path(path).is_file():
        return found
    for component in ET.parse(path).getroot().iter(NAMESPACE + "component"):
        for artifact in component.iter(NAMESPACE + "artifact"):
            key = (component.get("group"), component.get("name"), component.get("version"), artifact.get("name"))
            found[key] = {value.get("value") for value in artifact.iter() if value.get("value")}
    return found


before, after = checksums(sys.argv[1]), checksums(sys.argv[2])
changed = sorted(key for key in after if len(after[key]) != 1 or before.get(key, after[key]) != after[key])
for group, name, version, file in changed:
    print(f"The checksum of {file} ({group}:{name}:{version}) is not the one of the list, so the file changed under the same version. "
          "Find out why before you trust it.", file=sys.stderr)
if changed:
    sys.exit(1)
for title, more, less in (("Added", after, before), ("Removed", before, after)):
    for library in sorted({key[:3] for key in more} - {key[:3] for key in less}):
        print(f"{title} {':'.join(library)}")
print(f"{len(after.keys() - before.keys())} files added to the checksums, {len(before.keys() - after.keys())} removed, {len(after)} in all.")
PYTHON
finished=yes
echo "Review the changes of the lists and commit them with the change of the library."
