#!/usr/bin/env bash
# Draws the screens of the base commit of a pull request with the picture tests of that commit.
# Usage: scripts/base_pictures.sh BASE_SHA FOLDER TEST_CLASS
# The base is checked out into FOLDER and built there, so that the pictures of the base and of the head come from the code of each side. A base
# that has no picture tests yet, as the base of the pull request that adds them, has nothing to draw: the run says so and ends well. Only the pictures
# are wanted from the base, so it is not held to the rules, and a problem of it does not stop the run. The pictures are copied to FOLDER-pictures.
# The daemon of Gradle that drew the head serves this run as well, so that the base is compiled by a compiler that is warm.
set -u
base="$1"; folder="$2"; class="$3"; scripts="$PWD/scripts"
# The checkout of the job is shallow, and a fetch of the base keeps it so. A full clone is fetched whole.
depth=""; if [ "$(git rev-parse --is-shallow-repository)" = true ]; then depth="--depth=1"; fi
git fetch --no-tags $depth origin "$base"
git worktree add --detach "$folder" "$base"
if ! grep -q 'picture.output' "$folder/app/build.gradle.kts"; then
  echo "The base has no picture tests, so there is nothing to draw."
  exit 0
fi
(cd "$folder" && "$scripts/gradle_with_retry.sh" --daemon :app:pictureTests "-PpicturesFilter=$class" -PpicturesRules=off) || echo "The picture tests of the base reported problems. The pictures are used all the same."
mkdir -p "$folder-pictures"
if [ -d "$folder/app/build/picture-tests/pictures" ]; then cp -r "$folder/app/build/picture-tests/pictures/." "$folder-pictures/"; fi
