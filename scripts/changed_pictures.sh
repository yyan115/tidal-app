#!/usr/bin/env bash
# Lists the pictures that differ between the base and the head of a pull request, and draws the screens of those pictures a second time, each side
# with its own code. A picture that the head does not draw the same twice fails the run, so that it is found in the pull request that draws it.
# The second drawing takes about a minute, and most pull requests change no picture, so nothing is drawn again for them.
# A picture that changed, was added or was removed fails the run as well, unless .github/picture-changes.json names its screen for the branch BRANCH.
# PART names the pull requests of a stack whose pictures are compared together, and it is empty when nothing is known of a stack.
# Usage: BRANCH=NAME [PART=NUMBERS] scripts/changed_pictures.sh BASE_CHECKOUT TEST_CLASS HEAD_PICTURES CHANGED_FOLDER
# BASE_CHECKOUT is the folder that scripts/base_pictures.sh drew the base in, with the pictures beside it in BASE_CHECKOUT-pictures. The list goes to
# the output and everything else to the error output, so that the summary of the job holds the list alone.
set -uo pipefail
base="$1"; class="$2"; head_pictures="$3"; changed="$4"; scripts="$PWD/scripts"
# A pull request that changes more screens than this, such as one of a theme, draws the ones with the fewest changed pictures again. The nightly run
# draws all of them several times.
most=10
head_again="$PWD/app/build/picture-tests/again"
base_again="$base/app/build/picture-tests/again"
screens="$(python3 "$scripts/compare_pictures.py" "$base-pictures" "$head_pictures" --screens-to-draw-again "$most")" || exit 2
draw_again() {
  echo "Drawing again in $1: $screens" >&2
  # The first drawing of the head was held to the rules. Only the pictures are wanted from this one.
  (cd "$1" && "$scripts/gradle_with_retry.sh" --daemon :app:pictureTests "-PpicturesFilter=$class" "-PpicturesScreens=$screens" \
    -PpicturesFolder=again -PpicturesRules=off) >&2 || echo "The second drawing in $1 reported problems." >&2
}
if [ -n "$screens" ]; then
  draw_again "$PWD"
  if [ ! -d "$head_again" ]; then echo "::error::The second drawing of the head left no picture." >&2; exit 1; fi
  # A base from before the switches of this script would draw every screen.
  if grep -q picturesScreens "$base/app/build.gradle.kts" 2> /dev/null; then draw_again "$base"; fi
fi
python3 "$scripts/compare_pictures.py" "$base-pictures" "$head_pictures" --base-again "$base_again" --head-again "$head_again" --changed "$changed" \
  --named .github/picture-changes.json --branch "${BRANCH:?}" --part "${PART:-}"
