import collections
import json
import math
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import changed_tests  # noqa: E402
import check_job_times  # noqa: E402
import kotlin_tests  # noqa: E402

ROOT = FOLDER.parent
ENVIRONMENT = {**os.environ, "HOME": "/nonexistent", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null", "GIT_AUTHOR_NAME": "Test",
               "GIT_AUTHOR_EMAIL": "test@example.org", "GIT_COMMITTER_NAME": "Test", "GIT_COMMITTER_EMAIL": "test@example.org"}
CORE = "core/src/test/kotlin/io/github/yyan115/opentune/core/"
APP = "app/src/test/kotlin/io/github/yyan115/opentune/"
DEVICE = "app/src/androidTest/kotlin/io/github/yyan115/opentune/"
LINT = "lint-rules/src/test/kotlin/io/github/yyan115/opentune/lint/"
BROKEN = "core/src/brokenInput/kotlin/io/github/yyan115/opentune/core/"
PREFIX = "io.github.yyan115.opentune.core."


# The 133 tests of the module core that the plan of the pull request 509 put into one part (run 51985811975, unit tests part 38 of 46). It counted each as
# 1 second for fifty runs, and the job ended at its limit of 20 minutes after 30 of them.
PART_38 = {
    "AccountChangeTest": "aRequestOfTheNextAccountIsAnswered",
    "BrokenAddressesTest": "aLinkIsReadOrRefused aLinkOfAnotherSiteIsNeverRead aSignInCallbackIsReadOrRefused",
    "BrokenAnswersTest": ("aDashManifestThatNestsTooDeeply aListOfDeepArrays aListOfDeepObjects aManifestOfDeepArrays aManifestOfDeepObjects aRenewedSignIn "
               "aRenewedSignInOfDeepArrays aRenewedSignInOfDeepObjects aTokenCheckOfAScrobblingServer aTokenCheckOfDeepArrays aTokenCheckOfDeepObjects "
               "albumsAndArtists anAnswerOfDeepArrays anAnswerOfDeepObjects lyricsAndCredits manifestsOfDashWithOtherTexts manifestsWithOtherTexts "
               "manifestsWithOtherValues oneSongOrRelease pages playlistFolders savedTracks search songsOfAlbumsMixesAndPlaylists streams streamsOfDash "
               "theListOfReleases"),
    "BrokenSongFilesTest": "downloadedSegments downloadedSongs flacHeaders theUndamagedFilesAreRead wavHeaders",
    "DeepNestingTest": ("aDashManifestThatNestsTooDeeplyIsRefused aListOfReleasesThatNestsTooDeeplyIsRefused aStreamManifestThatNestsTooDeeplyIsRefused "
               "aTokenCheckThatNestsTooDeeplyIsRefused anAnswerOfTidalThatNestsTooDeeplyIsRefused"),
    "FlacMp4Test": "refusesAnEmptyOrOversizedCover rejectsTruncationEncryptedEntriesAndNonFlacPayloads supportsExtendedAndEndOfStreamMediaBoxes",
    "LimitsClientTest": ("aCallToTheScrobblingServerMayTakeAMinuteInAll aCallToTidalMayTakeAMinuteInAll aDownloadMayHoldUpToItsLimitInBytes "
               "aServerThatRejectsAListenAnswersByTheStatus anAnswerOfTheServiceIsGoodFromTwoHundredToTwoHundredNinetyNine"),
    "LimitsFormatTest": ("aBoxNeedsItsHeaderAndTheInitializationMayHoldTwoMebibytes aCoverHasOneByteToEightMebibytesAndANameOfOneToSixtyFourSigns "
               "aFileHasUpToSixtyFourTagsAndEachTextHasUpToTwoHundredFiftySixKibibytes aManifestOfTwoMillionSignsIsReadAndOneMoreIsRefused "
               "aMediaBoxHasAHeaderOfEightBytesAndAtLeastTwoBytesOfAudio aSegmentHasUpToTwoHundredFiftySixMebibytes allTagsTogetherHaveUpToTwoMebibytes "
               "theBoxesOfTheInitializationNeedTheirOwnMinimumSizes theStreamInfoBlockHasThirtyFourBytesAndNoPartOfABlockMayFollow"),
    "LimitsRulesTest": ("anAnalysisGivesThirtyTwoBandsFromFortyToSixteenThousandHertz anAnalysisReadsFourThousandNinetySixSamples "
               "everyWaitOfTheRetryIsUsedOnceAndTheNextOneIsRefused"),
    "ListenBrainzTest": "aCheckAnsweredWithAnythingButAJsonObjectIsAFailedCheck aMissingTokenIsReportedBeforeAnyRequest anInvalidServerAddressIsReported",
    "LostAnswerTest": ("aChangeThatRunsOutOfTimeIsALostAnswer aChangeThatTidalConfirmedIsMadeAlsoWhenTheAnswerBreaksOff aChangeThatWasNeverSentIsNoLostAnswer "
               "aNewPlaylistWhoseAnswerBreaksOffIsALostAnswer aStatusFromFiveHundredLeavesAChangeOpenAndALowerOneRefusesIt"),
    "OutsideJsonTest": ("aByteOrderMarkAndAnyWhitespaceOfJsonPass aTextAtTheLimitPassesAndOneDeeperIsRefused aTextCannotHideBracketsFromTheCheck "
               "aTextOfFiveMegabytesIsCheckedFast aTextThatHasNoEndIsLeftToTheParser anEscapedBackslashBeforeAQuoteDoesEndTheString "
               "anEscapedQuoteDoesNotEndTheString bracketsInsideStringsDoNotCount closingBracketsLowerTheDepth everyFixtureOfTheLiveAnswersPasses "
               "onlyTheEscapesOfJsonPass theParsedValuesAreThoseOfTheParser"),
    "OutsideXmlTest": "aTextOfFiveMegabytesIsCheckedFast",
    "RangedDownloadPageTest": "aPageThatAnswersInPlaceOfTheSongIsNotSavedAsTheSongInAFirstTry aPageThatAnswersInPlaceOfTheSongLeavesTheEarlierPartAsItWas",
    "RangedDownloadTest": "anInterruptedFileGoesOnWhereItStopped",
    "ReaderFaultsTest": "aReleaseOfAnUnknownTypeIsUnreadableData",
    "RepeatRunnerTest": "noRunIsLeftInTheProperty",
    "RetryAfterTest": ("aDateIsAWaitFromTheDateOfTheAnswer aFailureKeepsTheWaitThatTheServerNamed aNumberIsAWaitInSeconds aPauseLastsAsLongAsTheServerAsked "
               "aRefusedUploadKeepsTheEndOfTheLimitThatListenBrainzNames aValueThatIsNeitherNamesNoWait theWaitIsFoundBehindOtherFailures"),
    "RetryBackoffTest": ("aResetStartsAgainWithTheShortestWait aWaitIsBetweenHalfOfItsTimeAndOneAndAHalfTimesOfIt aWaitThatTheServerNamedTakesTheTryThatItBelongsTo "
               "eachTryWaitsAtLeastAsLongAsTheOneBeforeAndThenTheTriesEnd noTryComesBeforeTheWaitThatTheServerNamed "
               "phonesThatFailTogetherComeBackSpreadOverTheWait repeatedFailuresDoNotStartTheScheduleAgain"),
    "ScrobbleServerTest": "aRestoreUsesTheCheckOfTheClientThatSendsTheListens",
    "SpectrumAnalysisTest": "theAnalyzerGivesTheSameLevelsAsTheFunctionAndFillsTheArrayItIsGiven",
    "StallStatesTest": "everyRowHolds randomRunsKeepTheRules",
    "StreamManifestTest": "doesNotTreatPreviewAsFullTrack rejectsDashProtectionAndExternalEntities rejectsProtectedBts",
    "TidalClientMoreRequestsTest": "morePageItemsAreAskedForByOffsetAndLimitThroughThePathOfTheModule",
    "TidalClientRequestsTest": ("aVideoOrAFolderHasNoListOfTracks radioAndMixAndArtistTracksAskForOneHundred theNextPageOfTheSavedTracksIsAskedForByOffsetNewestFirst "
               "theNextPagesOfAlbumsAndPlaylistsAreAskedForByOffset theTracksOfEachKindOfReleaseComeFromItsOwnAddress"),
    "TidalClientTest": ("aHiResAnswerToAHiResRequestAsksNothingElse aPreviewIsNotAFullSongAndTellsItsOwnProblem aReadAndAFailedWriteReportNothing "
               "aRefusedAppDuringRenewalIsReportedAsSuchAndKeepsTheSession aRefusedPlaybackRequestIsAPlainRefusalWhateverTheAnswerSays "
               "aRemovedTrackIsNotReportedAsAnExpiredSession anExpiredRefreshTokenStillMeansSignInAgain doesNotExposeServerErrorBody "
               "losslessRequestRejectsAacInsteadOfSilentlyDowngrading pagesAskForTheLanguageOfTheDevice preservesRefreshTokenWhenServerDoesNotRotateIt "
               "renewsOnceAfter401AndKeepsRotatedRefreshToken videoManifestsYieldAnHttpsAddressAndRejectProtectedOnes"),
    "UpdateCheckTest": "anAnswerThatIsNoListThrowsSoThatTheCheckWritesIt",
    "WholeSignsTest": "aNegativeCountFromTheEndIsRefused aNegativeCountIsRefused",
    "faults.AccountAnswerCutTest": "anAccountAnswerThatTheConnectionCutIsALostConnectionWhereverItIsCut",
    "faults.CutBodiesTest": "aDownloadThatIsCutAtAnyLengthLeavesTheStartOfTheSong everyRequestOfTheScrobblingServerEndsTheSameWayAtEveryLength",
}
# What fifty runs of each of its slow tests take on the runner, from the 30 runs that the part made. The other tests took 34 seconds together.
PART_38_SECONDS = {
    "BrokenAnswersTest#manifestsOfDashWithOtherTexts": 359,
    "BrokenAnswersTest#manifestsWithOtherTexts": 335,
    "BrokenAnswersTest#albumsAndArtists": 178,
    "BrokenAnswersTest#songsOfAlbumsMixesAndPlaylists": 176,
    "BrokenAnswersTest#savedTracks": 143,
    "BrokenAnswersTest#pages": 95,
    "BrokenAnswersTest#oneSongOrRelease": 95,
    "BrokenAnswersTest#search": 68,
    "BrokenAnswersTest#manifestsWithOtherValues": 51,
    "BrokenAnswersTest#streamsOfDash": 49,
    "BrokenAnswersTest#streams": 36,
    "BrokenAnswersTest#lyricsAndCredits": 32,
    "BrokenAnswersTest#aRenewedSignIn": 28,
    "BrokenAnswersTest#playlistFolders": 27,
    "LostAnswerTest#aChangeThatRunsOutOfTimeIsALostAnswer": 16,
    "BrokenSongFilesTest#downloadedSegments": 12,
    "OutsideXmlTest#aTextOfFiveMegabytesIsCheckedFast": 9,
    "BrokenAddressesTest#aLinkIsReadOrRefused": 9,
    "BrokenAddressesTest#aSignInCallbackIsReadOrRefused": 8,
    "BrokenAnswersTest#aTokenCheckOfAScrobblingServer": 7,
    "BrokenSongFilesTest#downloadedSongs": 6,
    "OutsideJsonTest#aTextOfFiveMegabytesIsCheckedFast": 6,
}
PART_38_OTHERS = 34
# The six device tests of part 90 of the same run, with the seconds that ten runs take now. Its runs were cut at 1,200 seconds, after 7 or 8 runs of each,
# when the five tests of PreviewReadabilityTest took more than twice as long.
PART_90 = {"PreviewReadabilityTest#library": 100, "PreviewReadabilityTest#player": 190, "PreviewReadabilityTest#playerWithLyrics": 190,
           "PreviewReadabilityTest#search": 100, "PreviewReadabilityTest#settings": 100, "PseudoLocaleTest#everyScreenOfASignedInListenerComesFromResources": 194}
# The longest time that a job needed around its tests, in the runs of 2026-12-26: 99 of 100 unit test parts, and every device part.
AROUND_UNIT_TESTS = 253
AROUND_DEVICE_TESTS = 145


def source(name: str, body: str, header: str = "", package: str = "io.github.yyan115.opentune.core") -> str:
    """A test class with the members of body."""
    return f"package {package}\n\nimport org.junit.Test\n\n{header}class {name} {{\n{body}}}\n"


def helper(name: str, body: str) -> str:
    return f"package io.github.yyan115.opentune.core\n\nobject {name} {{\n{body}}}\n"


class Repository:
    """A repository in a folder of its own, with the base commit and the head commit of a made-up pull request."""

    def __init__(self, test: unittest.TestCase):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        test.addCleanup(shutil.rmtree, self.folder, True)
        previous = os.getcwd()
        os.chdir(self.folder)
        test.addCleanup(os.chdir, previous)
        self.git("init", "-q")

    def git(self, *arguments: str) -> str:
        return subprocess.run(["git", *arguments], cwd=self.folder, env=ENVIRONMENT, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, files: dict[str, str | None]) -> str:
        for path, text in files.items():
            target = self.folder / path
            if text is None:
                target.unlink()
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text, encoding="utf-8")
        self.git("add", "-A")
        self.git("commit", "-q", "--allow-empty", "-m", "change")
        return self.git("rev-parse", "HEAD")


class ChangedTests(unittest.TestCase):
    def found(self, before: dict[str, str], after: dict[str, str | None]) -> changed_tests.Found:
        repository = Repository(self)
        base = repository.commit(before)
        return changed_tests.find(base, repository.commit(after))

    def listed(self, before: dict[str, str], after: dict[str, str | None], module: str = "core") -> dict[str, str]:
        return {name.removeprefix(PREFIX): reason for name, reason in self.found(before, after).listed[module].items()}

    def test_a_test_that_is_added_is_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        self.assertEqual({"FooTest#b": "new test"}, self.listed(before, after))

    def test_a_test_that_changes_is_listed_and_the_one_next_to_it_is_not(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { three() }\n")}
        self.assertEqual({"FooTest#b": "changed test"}, self.listed(before, after))

    def test_a_new_layout_and_a_new_comment_change_no_test(self):
        before = {CORE + "FooTest.kt": source("FooTest", '    @Test fun a() {\n        one(1, "x")\n    }\n')}
        after = {CORE + "FooTest.kt": source("FooTest", '    // What it checks.\n    @Test\n    fun a() {\n        one(\n            1,\n            "x",\n        )\n    }\n')}
        found = self.found(before, after)
        self.assertEqual({"core": {}, "app": {}, "lint-rules": {}, "device": {}}, found.listed)

    def test_a_test_with_a_new_name_and_the_same_text_is_not_listed_and_is_named_as_renamed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun b() { one() }\n")}
        found = self.found(before, after)
        self.assertEqual({}, found.listed["core"])
        self.assertEqual([f"{PREFIX}FooTest#a is now {PREFIX}FooTest#b"], found.renamed)
        self.assertEqual([], found.deleted)

    def test_a_class_that_moves_to_a_new_name_and_file_is_not_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        after = {CORE + "FooTest.kt": None, CORE + "BarTest.kt": source("BarTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        found = self.found(before, after)
        self.assertEqual({}, found.listed["core"])
        self.assertEqual(2, len(found.renamed))

    def test_a_test_with_a_new_name_and_a_new_text_is_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun b() { two() }\n")}
        found = self.found(before, after)
        self.assertEqual({f"{PREFIX}FooTest#b": "new test"}, found.listed["core"])
        self.assertEqual([f"{PREFIX}FooTest#a"], found.deleted)

    def test_a_test_that_is_deleted_is_not_listed_and_is_named(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        found = self.found(before, after)
        self.assertEqual({}, found.listed["core"])
        self.assertEqual([f"{PREFIX}FooTest#b"], found.deleted)

    def test_a_change_of_the_setup_lists_every_test_of_the_class(self):
        body = "    @Before fun before() { one() }\n    @Test fun a() { x() }\n    @Test fun b() { y() }\n"
        before = {CORE + "FooTest.kt": source("FooTest", body), CORE + "BarTest.kt": source("BarTest", "    @Test fun c() { z() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", body.replace("one()", "two()"))}
        listed = self.listed(before, after)
        self.assertEqual({"FooTest#a", "FooTest#b"}, set(listed))
        self.assertIn("sets up every test", listed["FooTest#a"])

    def test_a_change_of_the_header_of_a_class_lists_every_test_of_it(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { x() }\n    @Test fun b() { y() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { x() }\n    @Test fun b() { y() }\n", header="@RunWith(Other::class)\n")}
        self.assertEqual({"FooTest#a", "FooTest#b"}, set(self.listed(before, after)))

    def test_a_private_helper_that_changes_lists_the_tests_that_use_it_directly_or_through_another_helper(self):
        body = ("    private fun low() = 1\n    private fun high() = low() + 1\n    @Test fun a() { check(low()) }\n    @Test fun b() { check(high()) }\n"
                "    @Test fun c() { check(7) }\n")
        before = {CORE + "FooTest.kt": source("FooTest", body)}
        after = {CORE + "FooTest.kt": source("FooTest", body.replace("fun low() = 1", "fun low() = 2"))}
        listed = self.listed(before, after)
        self.assertEqual({"FooTest#a", "FooTest#b"}, set(listed))
        self.assertIn("low", listed["FooTest#a"])

    def test_a_helper_that_changes_lists_every_class_that_uses_it_and_all_of_their_tests(self):
        files = {CORE + "Fake.kt": helper("Fake", "    fun make() = 1\n"),
                 CORE + "AUsesTest.kt": source("AUsesTest", "    @Test fun a() { Fake.make() }\n    @Test fun b() { other() }\n"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun c() { other() }\n")}
        after = {CORE + "Fake.kt": helper("Fake", "    fun make() = 2\n")}
        listed = self.listed(files, after)
        self.assertEqual({"AUsesTest#a", "AUsesTest#b"}, set(listed))
        self.assertEqual("uses the changed Fake", listed["AUsesTest#b"])

    def test_a_helper_that_uses_a_changed_helper_lists_the_classes_that_use_it(self):
        files = {CORE + "Fake.kt": helper("Fake", "    fun make() = 1\n"), CORE + "Wrapper.kt": helper("Wrapper", "    fun wrap() = Fake.make()\n"),
                 CORE + "AUsesTest.kt": source("AUsesTest", "    @Test fun a() { Wrapper.wrap() }\n"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun c() { other() }\n")}
        self.assertEqual({"AUsesTest#a"}, set(self.listed(files, {CORE + "Fake.kt": helper("Fake", "    fun make() = 2\n")})))

    def test_a_top_level_function_that_changes_counts_and_a_private_one_counts_in_its_file_only(self):
        shared = "package io.github.yyan115.opentune.core\n\nfun build() = 1\n"
        private = "package io.github.yyan115.opentune.core\n\nprivate fun build() = 1\n"
        files = {CORE + "Build.kt": shared, CORE + "ATest.kt": source("ATest", "    @Test fun a() { build() }\n"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun b() { build() }\n")}
        self.assertEqual({"ATest#a", "BTest#b"}, set(self.listed(files, {CORE + "Build.kt": shared.replace("= 1", "= 2")})))
        files = {CORE + "ATest.kt": source("ATest", "    @Test fun a() { build() }\n") + private.split("\n\n", 1)[1],
                 CORE + "BTest.kt": source("BTest", "    @Test fun b() { build() }\n") + private.split("\n\n", 1)[1]}
        after = {CORE + "ATest.kt": files[CORE + "ATest.kt"].replace("= 1", "= 2")}
        self.assertEqual({"ATest#a"}, set(self.listed(files, after)))

    def test_a_change_of_a_helper_of_the_app_does_not_list_a_class_of_the_core_module(self):
        files = {APP + "Fake.kt": helper("Fake", "    fun make() = 1\n").replace("opentune.core", "opentune"),
                 APP + "AppTest.kt": source("AppTest", "    @Test fun a() { Fake.make() }\n", package="io.github.yyan115.opentune"),
                 CORE + "CoreTest.kt": source("CoreTest", "    @Test fun b() { Fake.make() }\n")}
        found = self.found(files, {APP + "Fake.kt": files[APP + "Fake.kt"].replace("= 1", "= 2")})
        self.assertEqual({"io.github.yyan115.opentune.AppTest#a": "uses the changed Fake"}, found.listed["app"])
        self.assertEqual({}, found.listed["core"])

    def test_a_parameterized_test_is_listed_once_and_a_change_of_its_parameters_lists_every_test(self):
        body = ("    companion object {\n        @JvmStatic @Parameterized.Parameters fun sizes() = listOf(1, 2)\n    }\n    @Test fun a() { check(size) }\n"
                "    @Test fun b() { check(0) }\n")
        header = "@RunWith(Parameterized::class)\n"
        before = {CORE + "SizeTest.kt": source("SizeTest", body, header)}
        changed = {CORE + "SizeTest.kt": source("SizeTest", body.replace("check(size)", "check(size + 1)"), header)}
        self.assertEqual({"SizeTest#a": "changed test"}, self.listed(before, changed))
        parameters = {CORE + "SizeTest.kt": source("SizeTest", body.replace("listOf(1, 2)", "listOf(1, 2, 3)"), header)}
        self.assertEqual({"SizeTest#a", "SizeTest#b"}, set(self.listed(before, parameters)))

    def test_a_test_of_a_base_class_that_changes_is_listed_in_each_class_that_extends_it(self):
        base = "package io.github.yyan115.opentune.core\n\nabstract class BaseTest {\n    @Test fun shared() { one() }\n}\n"
        files = {CORE + "BaseTest.kt": base, CORE + "ATest.kt": source("ATest", "    @Test fun own() { x() }\n").replace("class ATest", "class ATest : BaseTest()"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun other() { y() }\n").replace("class BTest", "class BTest : BaseTest()")}
        listed = self.listed(files, {CORE + "BaseTest.kt": base.replace("one()", "two()")})
        self.assertEqual({"ATest#shared": "changed test", "BTest#shared": "changed test"}, listed)

    def test_a_new_class_that_extends_a_base_class_lists_the_tests_that_it_inherits(self):
        base = "package io.github.yyan115.opentune.core\n\nabstract class BaseTest {\n    @Test fun shared() { one() }\n}\n"
        new = source("NewTest", "    @Test fun own() { x() }\n").replace("class NewTest", "class NewTest : BaseTest()")
        self.assertEqual({"NewTest#own": "new test", "NewTest#shared": "new test"}, self.listed({CORE + "BaseTest.kt": base}, {CORE + "NewTest.kt": new}))

    def test_a_test_with_the_annotation_ignore_is_not_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Ignore @Test fun b() { two() }\n")}
        self.assertEqual({}, self.listed(before, after))

    def test_a_class_that_extends_a_base_with_robolectric_counts_as_heavy_and_another_does_not(self):
        base = "package io.github.yyan115.opentune\n\n@RunWith(RobolectricTestRunner::class)\nabstract class PlayerBase {\n    fun play() { one() }\n}\n"
        files = {APP + "PlayerBase.kt": base, APP + "PlayerTest.kt": source("PlayerTest", "    @Test fun a() { play() }\n", package="io.github.yyan115.opentune")
                 .replace("class PlayerTest", "class PlayerTest : PlayerBase()"),
                 APP + "PlainTest.kt": source("PlainTest", "    @Test fun b() { two() }\n", package="io.github.yyan115.opentune")}
        found = self.found(files, {APP + "PlayerTest.kt": files[APP + "PlayerTest.kt"].replace("play()", "play(); more()"),
                                   APP + "PlainTest.kt": files[APP + "PlainTest.kt"].replace("two()", "three()")})
        self.assertEqual({"io.github.yyan115.opentune.PlayerTest#a"}, found.heavy)
        self.assertEqual({"io.github.yyan115.opentune.PlayerTest#a", "io.github.yyan115.opentune.PlainTest#b"}, set(found.listed["app"]))

    def test_a_check_of_the_threads_is_named_and_does_not_run_in_the_process_of_the_repeated_tests(self):
        package = "io.github.yyan115.opentune.threads"
        found = self.found({}, {APP + "threads/LogThreadsTest.kt": source("LogThreadsTest", "    @Test fun stress() { one() }\n", package=package)})
        self.assertEqual({}, found.listed["app"])
        self.assertEqual([f"{package}.LogThreadsTest#stress"], found.threads)
        plan = changed_tests.plan(found, 0)
        self.assertEqual(0, plan["unit"]["count"])
        text = changed_tests.report(found, plan)
        self.assertIn("No other test was added or changed", text)
        self.assertIn(f"Checks of the threads, which the job Thread checks runs:\n- {package}.LogThreadsTest#stress", text)
        self.assertTrue((ROOT / APP / "threads").is_dir())

    def test_a_picture_test_is_named_and_not_repeated(self):
        package = changed_tests.PICTURE_TESTS[:-1]
        text = source("SmallScreenPicturesTest", "    @Test fun drawn() { one() }\n", package=package)
        found = self.found({}, {APP + "pictures/SmallScreenPicturesTest.kt": text})
        self.assertEqual(({}, [f"{package}.SmallScreenPicturesTest#drawn"]), (found.listed["app"], found.pictures))
        report = changed_tests.report(found, changed_tests.plan(found, 0))
        self.assertIn("No other test was added or changed", report)
        self.assertIn(f"Picture tests, which the job Picture tests runs:\n- {package}.SmallScreenPicturesTest#drawn", report)
        self.assertTrue((ROOT / APP / "pictures").is_dir())

    def test_the_test_of_every_screen_is_repeated_on_a_screen_of_the_nightly_run(self):
        name = next(iter(changed_tests.SHARED_DEVICE_TESTS))
        class_name, method = name.split("#")
        text = source(class_name.rsplit(".", 1)[1], f"    @Test fun {method}() {{ one() }}\n", package=class_name.rsplit(".", 1)[0])
        found = self.found({}, {DEVICE + "ScreenMatrixTest.kt": text})
        self.assertEqual({name: "new test"}, found.listed["device"])
        device = changed_tests.plan(found, 2)["device"]
        self.assertEqual((1, 10, changed_tests.SCREENS[2]), (device["count"], device["runs"], device["screen"]))
        self.assertEqual(changed_tests.SHARED_DEVICE_TESTS[name], len(device["parts"]))

    def test_a_test_of_junit_3_in_the_lint_rules_is_listed_by_its_name(self):
        text = "package io.github.yyan115.opentune.lint\n\nclass RulesTest : LintDetectorTest() {\n    fun testOne() { a() }\n    fun other() { b() }\n}\n"
        found = self.found({LINT + "RulesTest.kt": text}, {LINT + "RulesTest.kt": text.replace("a()", "c()").replace("b()", "d()")})
        self.assertEqual({"io.github.yyan115.opentune.lint.RulesTest#testOne": "changed test"}, found.listed["lint-rules"])

    def test_a_test_of_the_folder_that_both_the_core_module_and_the_device_tests_use_is_listed_in_both(self):
        before = {BROKEN + "BrokenTest.kt": source("BrokenTest", "    @Test fun a() { one() }\n")}
        after = {BROKEN + "BrokenTest.kt": source("BrokenTest", "    @Test fun a() { two() }\n")}
        found = self.found(before, after)
        self.assertEqual({f"{PREFIX}BrokenTest#a": "changed test"}, found.listed["core"])
        self.assertEqual({f"{PREFIX}BrokenTest#a": "changed test"}, found.listed["device"])
        self.assertEqual({}, found.listed["app"])

    def test_a_device_test_comes_with_the_android_versions_that_run_it(self):
        usb = source("UsbTest", "    @Test fun a() { one() }\n    @SdkSuppress(maxSdkVersion = 30) @Test fun b() { two() }\n", "@SdkSuppress(minSdkVersion = 34)\n")
        names = source("NameTest", "    @Test fun c() { one() }\n", "@SdkSuppress(\n    minSdkVersion = Build.VERSION_CODES.TIRAMISU,\n    maxSdkVersion = 35\n)\n")
        plain = source("PlainTest", "    @Test fun d() { one() }\n")
        found = self.found({"README.md": "text"}, {DEVICE + "UsbTest.kt": usb, DEVICE + "NameTest.kt": names, DEVICE + "PlainTest.kt": plain})
        self.assertEqual(4, len(found.listed["device"]))
        # The runner reads the annotation of the class only for a test that has none.
        self.assertEqual({"UsbTest#a": (34, 999), "UsbTest#b": (0, 30), "NameTest#c": (33, 35)},
                         {name.removeprefix(PREFIX): versions for name, versions in found.versions.items()})

    def test_a_limit_of_the_android_versions_that_cannot_be_read_fails_the_script(self):
        for limit in ("minSdkVersion = FIRST_VERSION", "excludedSdks = [30]", "codeName = \"T\""):
            with self.subTest(limit), self.assertRaises(SystemExit) as raised:
                self.found({"README.md": "text"}, {DEVICE + "ATest.kt": source("ATest", "    @Test fun a() { one() }\n", f"@SdkSuppress({limit})\n")})
            self.assertIn("of ATest cannot be read", str(raised.exception))

    def test_a_file_of_test_data_lists_the_classes_that_name_it_and_the_data_that_no_class_names_is_reported(self):
        files = {CORE + "FooTest.kt": source("FooTest", '    @Test fun a() { read("fixtures/album.json") }\n'),
                 CORE + "BarTest.kt": source("BarTest", "    @Test fun b() { one() }\n"),
                 "core/src/test/resources/fixtures/album.json": "{}", "core/src/test/resources/robolectric.properties": "sdk=1"}
        found = self.found(files, {"core/src/test/resources/fixtures/album.json": '{"a": 1}', "core/src/test/resources/robolectric.properties": "sdk=2"})
        self.assertEqual({f"{PREFIX}FooTest#a": "names the changed file album.json"}, found.listed["core"])
        self.assertEqual(["core/src/test/resources/robolectric.properties"], found.unmapped)

    def test_a_file_that_the_reader_cannot_place_fails_the_script_with_a_message(self):
        repository = Repository(self)
        base = repository.commit({CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")})
        head = repository.commit({CORE + "FooTest.kt": source("FooTest", "    class Inner {\n        @Test fun b() { two() }\n    }\n")})
        done = subprocess.run([sys.executable, str(FOLDER / "changed_tests.py"), base, head], cwd=repository.folder, capture_output=True, text=True)
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::", done.stdout)
        self.assertIn("FooTest.kt has 1 @Test annotations", done.stdout)

    def test_the_script_says_so_when_no_test_changed_and_writes_the_counts(self):
        repository = Repository(self)
        base = repository.commit({CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")})
        head = repository.commit({"README.md": "text"})
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        environment = {**ENVIRONMENT, "GITHUB_OUTPUT": str(folder / "output"), "GITHUB_STEP_SUMMARY": str(folder / "summary")}
        done = subprocess.run([sys.executable, str(FOLDER / "changed_tests.py"), base, head, "--number", "5"], cwd=repository.folder, env=environment,
                              capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("No test was added or changed", done.stdout)
        output = dict(line.split("=", 1) for line in (folder / "output").read_text().splitlines())
        self.assertEqual({"unit_count": "0", "device_count": "0", "once_count": "0", "unit_parts": "[]", "device_jobs": "[]", "once_jobs": "[]"},
                         {key: output[key] for key in ("unit_count", "device_count", "once_count", "unit_parts", "device_jobs", "once_jobs")})
        self.assertIn("No test was added or changed", (folder / "summary").read_text())


class Plan(unittest.TestCase):
    def found(self, **listed: dict[str, str]) -> changed_tests.Found:
        return changed_tests.Found({"core": {}, "app": {}, "lint-rules": {}, "device": {}, **listed}, [], [], [])

    def test_the_unit_tests_are_in_parts_of_nearly_the_same_time_and_a_test_carries_its_module(self):
        core = {f"io.github.A#t{number:02d}": "new test" for number in range(31)}
        lint = {"io.github.L#one": "new test", "io.github.L#two": "new test"}
        found = self.found(core=core, app={"io.github.B#u": "new test"}, **{"lint-rules": lint})
        plan = changed_tests.plan(found, 3, "36", "1080x2400@420")
        parts = plan["unit"]["parts"]
        # A test of the rules of Lint takes 100 seconds in 50 runs, so two of them are more than a part of 150 seconds holds.
        self.assertEqual((34, 50, 2), (plan["unit"]["count"], plan["unit"]["runs"], len(parts)))
        self.assertEqual("app:io.github.B#u", parts[0][0])
        self.assertEqual(["lint-rules:io.github.L#two"], parts[1])
        device = plan["device"]
        self.assertEqual((0, 10, "36", "1080x2400@420"), (device["count"], device["runs"], device["api"], device["screen"]))

    def test_a_test_with_robolectric_counts_for_twenty_plain_ones(self):
        plain = {f"io.github.A#t{number:02d}": "new test" for number in range(100)}
        self.assertEqual(1, len(changed_tests.plan(self.found(core=plain), 0)["unit"]["parts"]))
        heavy = changed_tests.Found({"core": {}, "app": {f"io.github.R#t{number}": "new test" for number in range(16)}, "lint-rules": {}, "device": {}},
                                    [], [], [], {f"io.github.R#t{number}" for number in range(16)})
        # A part of 150 seconds holds seven of them.
        self.assertEqual(3, len(changed_tests.plan(heavy, 0)["unit"]["parts"]))

    def test_a_test_with_a_row_counts_with_its_seconds_and_a_long_one_is_shared_by_parts(self):
        for name, seconds in changed_tests.times_of(changed_tests.UNIT_TEST_TIMES).items():
            module, test = name.split(":")
            parts = changed_tests.plan(self.found(**{module: {test: "new test"}}), 0)["unit"]["parts"]
            shares = math.ceil(seconds / changed_tests.UNIT_SECONDS_PER_PART)
            self.assertEqual([[name]] if shares == 1 else [[f"{name}@{share}of{shares}"] for share in range(1, shares + 1)], parts)
        # Quick tests fill the rest of a part. With one more there is a second part.
        name = f"core:{PREFIX}BrokenAnswersTest#pages"
        seconds = changed_tests.times_of(changed_tests.UNIT_TEST_TIMES)[name]
        for quick, parts in ((changed_tests.UNIT_SECONDS_PER_PART - seconds, 1), (changed_tests.UNIT_SECONDS_PER_PART - seconds + 1, 2)):
            others = {f"io.github.A#t{number}": "new test" for number in range(quick)}
            plan = changed_tests.plan(self.found(core={name.split(":")[1]: "new test", **others}), 0)
            self.assertEqual(parts, len(plan["unit"]["parts"]))

    def test_long_tests_next_to_each_other_do_not_fill_a_part_over_its_time(self):
        # Dividing by the middle of each test would put a and b into one part of 160 seconds.
        seconds = {"a": 60, "b": 100, "c": 100, "d": 20}
        self.assertEqual([["a"], ["b"], ["c", "d"]], changed_tests.chunks(sorted(seconds), seconds, 150))

    def test_parts_that_cannot_be_divided_by_the_middle_are_as_few_and_as_even_as_they_can_be(self):
        # Filling up to 150 seconds needs four parts, with c and d in one. Filling up to 100 needs no more, and no part of them takes longer.
        seconds = {"a": 60, "b": 100, "c": 100, "d": 40, "e": 40}
        self.assertEqual([["a"], ["b"], ["c"], ["d", "e"]], changed_tests.chunks(sorted(seconds), seconds, 150))

    def test_the_long_lists_are_planned_by_their_time(self):
        source = (ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/LongListsTest.kt").read_text(encoding="utf-8")
        names = sorted(f"io.github.yyan115.opentune.LongListsTest#{method}" for method in re.findall(r"@Test fun (\w+)\(", source))
        self.assertEqual([], [name for name in names if changed_tests.counted_device_seconds(name) <= changed_tests.DEVICE_SECONDS_PER_PART / 2])
        plan = changed_tests.plan(self.found(device={name: "changed test" for name in names}), 0)
        for part in plan["device"]["parts"]:
            self.assertEqual(1, len(part), part)

    def test_a_test_whose_runs_are_longer_than_a_part_is_shared_by_parts_of_its_own(self):
        for name, shares in changed_tests.SHARED_DEVICE_TESTS.items():
            class_name, method = name.split("#")
            source = (ROOT / "app/src/androidTest/kotlin" / f"{class_name.replace('.', '/')}.kt").read_text(encoding="utf-8")
            self.assertIn(f"fun {method}(", source)
            self.assertIn("Parameterized::class", source, "Only the parameters of a test can be shared")
            plan = changed_tests.plan(self.found(device={"io.A#a": "new test", name: "changed test", "io.z.Z#z": "new test"}), 0)
            self.assertEqual([["io.A#a", "io.z.Z#z"], *([f"{name}@{share}of{shares}"] for share in range(1, shares + 1))], plan["device"]["parts"])
            self.assertEqual(3, plan["device"]["count"])
            limited = changed_tests.Found({"core": {}, "app": {}, "lint-rules": {}, "device": {name: "new test"}}, [], [], [], versions={name: (34, 999)})
            self.assertEqual("34", changed_tests.plan(limited, 0)["device"]["api"])

    def test_a_test_that_two_groups_list_counts_once_in_each_kind(self):
        plan = changed_tests.plan(self.found(core={"io.A#t": "new test"}, device={"io.A#t": "new test"}), 0)
        self.assertEqual((1, 1), (plan["unit"]["count"], plan["device"]["count"]))
        self.assertEqual([["core:io.A#t"]], plan["unit"]["parts"])
        self.assertEqual([["io.A#t"]], plan["device"]["parts"])

    def test_the_output_gives_the_parts_as_numbers_and_the_tests_of_each_part(self):
        fit = changed_tests.DEVICE_SECONDS_PER_PART // changed_tests.DEVICE_SECONDS
        names = [f"io.A#t{number:02d}" for number in range(fit + 2)]
        plan = changed_tests.plan(self.found(device={name: "new test" for name in names}), 1)
        output = changed_tests.outputs(plan)
        jobs = json.loads(output["device_jobs"])
        self.assertEqual([{"part": part, "api": "30", "screen": "1080x2400@420", "runs": 10} for part in (1, 2)], jobs)
        half = len(names) // 2
        texts = json.loads(output["device_tests"])
        self.assertEqual({"1": " ".join(names[:half]), "2": " ".join(names[half:])}, {number: texts[number] for number in ("1", "2")})
        self.assertEqual(("0", "[]", "{}"), (output["unit_count"], output["unit_parts"], output["unit_tests"]))
        self.assertTrue(all("\n" not in value for value in output.values()))

    def test_a_list_that_needs_more_parts_than_a_check_may_start_fails_with_a_message(self):
        fit = changed_tests.DEVICE_SECONDS_PER_PART // changed_tests.DEVICE_SECONDS
        tests = {f"io.A#t{number:04d}": "new test" for number in range(fit * changed_tests.MAX_PARTS + 1)}
        with self.assertRaises(SystemExit) as raised:
            changed_tests.plan(self.found(device=tests), 0)
        self.assertIn("The change has to be split", str(raised.exception))

    def test_a_name_that_a_shell_could_read_as_more_than_a_name_is_refused(self):
        with self.assertRaises(SystemExit):
            changed_tests.plan(self.found(core={"io.A#t; rm -rf x": "new test"}), 0)

    def test_the_android_version_changes_with_the_number_and_every_version_comes_in_a_row(self):
        versions = [changed_tests.version_for(number) for number in range(18)]
        self.assertEqual(changed_tests.VERSIONS, versions[:9])
        self.assertEqual(versions[:9], versions[9:])

    def test_the_next_version_that_runs_every_listed_test_takes_the_turn_of_one_that_does_not(self):
        found = self.found(device={"io.A#plain": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#usb": (34, 999), "io.B#other": (0, 29)}
        versions = [changed_tests.plan(found, number)["device"]["api"] for number in range(9)]
        self.assertEqual(["34", "34", "34", "34", "34", "34", "35", "36", "37.0"], versions)
        found.versions["io.A#usb"] = (0, 30)
        self.assertEqual(["29", "30", "29"], [changed_tests.plan(found, number)["device"]["api"] for number in (0, 1, 2)])

    def test_tests_that_no_version_runs_together_fail_the_script(self):
        found = self.found(device={"io.A#old": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#old": (0, 30), "io.A#usb": (34, 999)}
        with self.assertRaises(SystemExit) as raised:
            changed_tests.plan(found, 0)
        self.assertIn("No Android version runs every device test", str(raised.exception))

    def test_a_version_that_a_run_by_hand_names_has_to_run_every_listed_test(self):
        found = self.found(device={"io.A#plain": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#usb": (34, 999)}
        self.assertEqual("36", changed_tests.plan(found, 0, "36")["device"]["api"])
        with self.assertRaises(SystemExit) as raised:
            changed_tests.plan(found, 0, "33")
        self.assertIn("Android 33 does not run io.A#usb", str(raised.exception))

    def once(self, plan: dict) -> dict[str, list[str]]:
        """The tests that the single runs give each version."""
        texts = plan["device"]["texts"]
        found: dict[str, list[str]] = collections.defaultdict(list)
        for job in plan["device"]["jobs"]["once"]:
            found[job["api"]] += texts[job["part"] - 1].split()
        return dict(found)

    def test_every_version_but_the_one_of_the_ten_runs_runs_each_device_test_once(self):
        names = ["io.A#a", "io.A#b"]
        plan = changed_tests.plan(self.found(device={name: "new test" for name in names}), 3)
        self.assertEqual("32", plan["device"]["api"])
        others = [version for version in changed_tests.VERSIONS if version != "32"]
        self.assertEqual({version: names for version in others}, self.once(plan))
        self.assertEqual({1}, {job["runs"] for job in plan["device"]["jobs"]["once"]})
        self.assertEqual({10}, {job["runs"] for job in plan["device"]["jobs"]["device"]})
        # The versions after the one of the turn come first, and the screens go on in turn, so that the change meets every screen.
        self.assertEqual(["33", "34", "35", "36", "37.0", "29", "30", "31"], [job["api"] for job in plan["device"]["jobs"]["once"]])
        screens = [job["screen"] for job in plan["device"]["jobs"]["once"]]
        self.assertEqual(changed_tests.screen_for(3), plan["device"]["screen"])
        self.assertEqual([changed_tests.screen_for(4 + step) for step in range(8)], screens)
        self.assertEqual(set(changed_tests.SCREENS), set(screens))
        # The tests of the versions are the same, so their jobs run the part of the ten runs.
        self.assertEqual(1, len(plan["device"]["texts"]))

    def test_a_test_runs_once_only_on_the_versions_that_its_sdk_suppress_allows(self):
        found = self.found(device={"io.A#plain": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#usb": (34, 999)}
        plan = changed_tests.plan(found, 0)
        self.assertEqual("34", plan["device"]["api"])
        given = self.once(plan)
        self.assertEqual(sorted(set(changed_tests.VERSIONS) - {"34"}), sorted(given))
        for version, names in given.items():
            self.assertEqual(["io.A#plain"] + (["io.A#usb"] if float(version) >= 34 else []), names, version)

    def test_the_screen_that_a_run_by_hand_names_is_that_of_every_run_and_its_version_has_no_single_runs(self):
        found = self.found(device={"io.A#a": "new test"})
        plan = changed_tests.plan(found, 0, None, "1600x2560@320")
        self.assertEqual({"1600x2560@320"}, {job["screen"] for kind in ("device", "once") for job in plan["device"]["jobs"][kind]})
        plan = changed_tests.plan(found, 0, "36")
        self.assertEqual([], plan["device"]["jobs"]["once"])
        self.assertEqual("0", changed_tests.outputs(plan)["once_count"])

    def test_a_long_test_of_one_method_is_shared_by_as_many_single_runs_as_one_run_of_it_needs(self):
        name, seconds = next(iter(changed_tests.SHARED_DEVICE_SECONDS.items()))
        shares = math.ceil(seconds / changed_tests.DEVICE_SECONDS_PER_PART)
        self.assertEqual([f"{name}@{share}of{shares}" for share in range(1, shares + 1)], changed_tests.once_parts([name]))
        self.assertLess(shares, changed_tests.SHARED_DEVICE_TESTS[name])
        # The others count a tenth of their ten runs.
        names = [f"io.A#t{number:03d}" for number in range(changed_tests.DEVICE_SECONDS_PER_PART // 3 + 1)]
        self.assertEqual(2, len(changed_tests.once_parts(names)))
        self.assertEqual(1, len(changed_tests.once_parts(names[:-1])))

    def test_the_two_kinds_of_device_jobs_share_the_runners_by_their_numbers(self):
        total = changed_tests.PARTS_AT_A_TIME["device"]
        self.assertEqual({"device": total, "once": total}, changed_tests.at_a_time(5, 0))
        self.assertEqual({"device": total // 9, "once": total - total // 9}, changed_tests.at_a_time(1, 8))
        for ten, once in ((1, 8), (3, 8), (169, 128), (250, 1), (1, 250)):
            together = changed_tests.at_a_time(ten, once)
            self.assertEqual(total, together["device"] + together["once"], (ten, once))
            self.assertLessEqual(1, min(together.values()), (ten, once))

    def test_the_plan_names_the_tests_the_versions_and_the_tests_of_each_job(self):
        found = self.found(device={"io.A#a": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#usb": (34, 999)}
        written = changed_tests.written_plan(changed_tests.plan(found, 0))
        self.assertEqual(["io.A#a", "io.A#usb"], written["tests"])
        self.assertEqual(changed_tests.VERSIONS, written["versions"])
        self.assertEqual({"api": "29", "tests": ["io.A#a"]}, next(job for job in written["jobs"] if job["api"] == "29"))
        self.assertEqual(["36"], changed_tests.written_plan(changed_tests.plan(found, 0, "36"))["versions"])

    def test_the_versions_and_the_screens_are_those_of_the_nightly_run_and_every_pair_comes_in_a_row(self):
        nightly = yaml.safe_load((ROOT / ".github/workflows/nightly.yml").read_text(encoding="utf-8"))["jobs"]["device"]["strategy"]["matrix"]
        self.assertEqual([str(version) for version in nightly["api"]], changed_tests.VERSIONS)
        self.assertEqual([f"{screen['size']}@{screen['density']}" for screen in nightly["screen"]], changed_tests.SCREENS)
        rows = len(changed_tests.VERSIONS) * len(changed_tests.SCREENS)
        self.assertEqual(rows, len({(changed_tests.version_for(number), changed_tests.screen_for(number)) for number in range(rows)}))


def declarations(group: changed_tests.Group) -> list[kotlin_tests.Declaration]:
    """The declarations of the tests of a group in this repository."""
    return [declaration for folder in group.sources for path in (ROOT / folder).rglob("*.kt")
            for declaration in kotlin_tests.parse(path.as_posix(), path.read_text(encoding="utf-8"))]


def tests_of(group: changed_tests.Group) -> tuple[dict[str, str], set[str]]:
    """Every test of a group as if it were new, and the ones that use Robolectric."""
    found = declarations(group)
    listed = {f"{name}#{method}": "new test" for name, methods in changed_tests.test_classes(found).items() for method in methods}
    heavy = changed_tests.robolectric_classes(found)
    listed = {name: reason for name, reason in listed.items() if not name.startswith((changed_tests.THREAD_CHECKS, changed_tests.PICTURE_TESTS))}
    return listed, {name for name in listed if name.split("#")[0] in heavy}


class Times(unittest.TestCase):
    """The parts of the many runs are planned by the seconds that the tests take, so that no part comes near the limit of its job."""

    def found(self, **listed: dict[str, str]) -> changed_tests.Found:
        return changed_tests.Found({"core": {}, "app": {}, "lint-rules": {}, "device": {}, **listed}, [], [], [])

    def budget(self, job: str) -> float:
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        return 60 * check_job_times.budget_of(job, budgets)

    def test_the_tests_of_the_unit_part_that_reached_its_limit_are_in_parts_that_stay_below_their_time(self):
        names = [f"{PREFIX}{class_name}#{method}" for class_name, methods in PART_38.items() for method in methods.split()]
        self.assertEqual(133, len(set(names)))
        measured = {f"core:{PREFIX}{name}": seconds for name, seconds in PART_38_SECONDS.items()}
        other = PART_38_OTHERS / (len(names) - len(measured))
        parts = changed_tests.plan(self.found(core={name: "new test" for name in names}), 509)["unit"]["parts"]
        planned = set()
        for part in parts:
            seconds = 0.0
            for entry in part:
                test, _, share = entry.partition("@")
                planned.add(test)
                shares = int(share.split("of")[1]) if share else 1
                seconds += measured.get(test, other) * math.ceil(changed_tests.UNIT_RUNS / shares) / changed_tests.UNIT_RUNS
            self.assertLessEqual(seconds + AROUND_UNIT_TESTS, self.budget("New tests, many runs, unit tests part 1 of 9"), part)
        self.assertEqual({f"core:{name}" for name in names}, planned)

    def test_the_tests_of_the_device_part_that_was_cut_are_in_parts_that_stay_below_their_time(self):
        measured = {f"io.github.yyan115.opentune.{name}": seconds for name, seconds in PART_90.items()}
        parts = changed_tests.plan(self.found(device={name: "changed test" for name in measured}), 509)["device"]["parts"]
        for part in parts:
            seconds = sum(measured[entry] for entry in part)
            self.assertLessEqual(seconds + AROUND_DEVICE_TESTS, self.budget("New tests, many runs, Android 34 part 1 of 9"), part)
        self.assertEqual(sorted(measured), sorted(entry for part in parts for entry in part))

    def test_a_part_that_is_planned_fully_leaves_room_below_what_it_may_take_and_its_job_has_time_for_that(self):
        unit = self.budget("New tests, many runs, unit tests part 1 of 9")
        self.assertLess(changed_tests.UNIT_SECONDS_PER_PART, changed_tests.UNIT_SECONDS_PER_LONG_PART)
        self.assertLess(changed_tests.UNIT_SECONDS_PER_LONG_PART, changed_tests.UNIT_SECONDS_LIMIT)
        self.assertLessEqual(changed_tests.UNIT_SECONDS_PER_LONG_PART + AROUND_UNIT_TESTS, unit)
        self.assertLess(changed_tests.DEVICE_SECONDS_PER_PART, changed_tests.DEVICE_SECONDS_LIMIT)
        self.assertLessEqual(changed_tests.DEVICE_SECONDS_PER_PART + AROUND_DEVICE_TESTS,
                             self.budget("New tests, many runs, Android 34 part 1 of 9"))

    def test_every_row_names_a_test_that_exists_and_no_row_stays_for_one_that_is_gone(self):
        existing: dict[str, set[str]] = {}
        for group in changed_tests.GROUPS:
            listed, heavy = tests_of(group)
            existing[group.module] = set(listed)
            if group.kind != "unit":
                continue
            for name, seconds in changed_tests.times_of(changed_tests.UNIT_TEST_TIMES).items():
                module, test = name.split(":")
                if module == group.module and test in listed:
                    # A row says what was measured. One that says what the guess says is of no use.
                    self.assertNotEqual(seconds, changed_tests.guessed_seconds(name, test in heavy), name)
        self.assertEqual([], [name for name in changed_tests.times_of(changed_tests.UNIT_TEST_TIMES) if name.split(":")[1] not in existing[name.split(":")[0]]])
        self.assertEqual([], sorted(set(changed_tests.times_of(changed_tests.DEVICE_TEST_TIMES)) - existing["device"]))
        self.assertEqual(set(), set(changed_tests.times_of(changed_tests.DEVICE_TEST_TIMES)) & set(changed_tests.SHARED_DEVICE_TESTS))
        self.assertLess(10, min(changed_tests.times_of(changed_tests.DEVICE_TEST_TIMES).values()))

    def test_every_test_of_the_repository_at_once_fits_into_the_parts_that_a_run_may_have(self):
        listed, heavy = {}, set()
        for group in changed_tests.GROUPS:
            listed[group.module], group_heavy = tests_of(group)
            heavy |= group_heavy
        plan = changed_tests.plan(changed_tests.Found(listed, [], [], [], heavy), 0, "36")
        for kind in ("unit", "device"):
            self.assertLessEqual(len(plan[kind]["parts"]), changed_tests.MAX_PARTS, kind)
        # A run by hand with no version would run every test once on each other version as well.
        names = sorted(listed["device"])
        _, jobs = changed_tests.device_jobs(plan["device"]["parts"], names, {}, 0, "36", None, True)
        self.assertLessEqual(len(jobs["once"]), changed_tests.MAX_PARTS)
        # No unit part is planned longer than a part may be, and every test runs, as a whole or with all of its shares.
        planned = collections.Counter()
        for part in plan["unit"]["parts"]:
            seconds = 0.0
            for entry in part:
                test, _, share = entry.partition("@")
                shares = int(share.split("of")[1]) if share else 1
                planned[test] += 1 / shares
                seconds += changed_tests.counted_seconds(test, test.split(":")[1] in heavy) / shares
            self.assertLessEqual(seconds, changed_tests.UNIT_SECONDS_PER_LONG_PART + 1e-6, part)
            self.assertLessEqual(sum("@" in entry for entry in part), 1, part)
        self.assertEqual({f"{module}:{name}" for module in ("core", "app", "lint-rules") for name in listed[module]}, set(planned))
        self.assertEqual([], [test for test, share in planned.items() if abs(share - 1) > 1e-6])

    def test_parts_are_longer_only_when_a_run_may_not_have_so_many_of_them(self):
        def longest(count):
            seconds = {f"core:io.A#t{number:04d}": 50 for number in range(count)}
            parts = changed_tests.fitting_unit_parts(seconds)
            self.assertEqual(sorted(seconds), sorted(entry for part in parts for entry in part))
            return len(parts), max(sum(seconds[entry] for entry in part) for part in parts)

        fit = 3 * changed_tests.MAX_PARTS
        self.assertEqual((1, 150), longest(3))
        self.assertEqual((changed_tests.MAX_PARTS, 150), longest(fit))
        self.assertEqual((math.ceil((fit + 1) / 4), 200), longest(fit + 1))
        self.assertEqual((changed_tests.MAX_PARTS, 200), longest(4 * changed_tests.MAX_PARTS))
        # Nothing is planned longer than that. The plan refuses a list that needs more parts still.
        self.assertEqual((changed_tests.MAX_PARTS + 1, 200), longest(4 * changed_tests.MAX_PARTS + 1))

    def test_the_tests_of_a_class_run_apart_only_when_a_run_may_not_have_their_parts_otherwise(self):
        def pairs(count):
            return {f"core:io.{name}#t{number:04d}": seconds for name, seconds in (("A", 120), ("B", 80)) for number in range(count)}

        few, many = pairs(10), pairs(changed_tests.MAX_PARTS)
        self.assertEqual(changed_tests.unit_parts(few, 150), changed_tests.fitting_unit_parts(few))
        # Next to each other, two tests of A are too long for a part, so A alone would fill every part that a run may have.
        self.assertGreater(len(changed_tests.unit_parts(many, 200)), changed_tests.MAX_PARTS)
        parts = changed_tests.fitting_unit_parts(many)
        self.assertEqual([200] * changed_tests.MAX_PARTS, [sum(many[entry] for entry in part) for part in parts])
        self.assertEqual(sorted(many), sorted(entry for part in parts for entry in part))

    def test_whole_tests_fill_the_room_that_a_share_leaves_in_its_part(self):
        seconds = {"long": 160, "other": 200, "a": 70, "b": 40, "c": 30, "d": 5, "e": 90}
        # long leaves 70 s in each of its two parts and other 50 s. e fits into none of them.
        self.assertEqual([["e"], ["long@1of2", "a"], ["long@2of2", "b", "c"], ["other@1of2", "d"], ["other@2of2"]],
                         changed_tests.unit_parts(seconds, 150))

    def test_a_file_of_times_with_a_row_that_is_no_test_and_its_seconds_is_refused(self):
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        path = folder / "times.tsv"
        path.write_text("# A comment\ntest\tseconds\na.B#c\t12\n", encoding="utf-8")
        self.assertEqual({"a.B#c": 12}, changed_tests.read_seconds(path))
        for rows in ("a.B#c 12", "a.B#c\t", "a.B#c\t0", "a.B#c\t-1", "a.B#c\t1.5", "a.B#c\t1\na.B#c\t2"):
            path.write_text(f"test\tseconds\n{rows}\n", encoding="utf-8")
            with self.assertRaises(SystemExit, msg=rows) as raised:
                changed_tests.read_seconds(path)
            self.assertIn("times.tsv", str(raised.exception))


class Groups(unittest.TestCase):
    def test_every_folder_of_test_code_is_in_a_group(self):
        # A folder that holds tests and is in no group would leave its tests out of the many runs.
        known = {folder for group in changed_tests.GROUPS for folder in group.sources}
        found = set()
        for module in ("core", "app", "lint-rules"):
            for path in (ROOT / module / "src").glob("*/kotlin"):
                # The code of the app is no test, and the fuzz tests read their saved inputs once.
                if path.parent.name not in ("main", "debug", "preview", "fuzz"):
                    found.add(path.relative_to(ROOT).as_posix())
        self.assertEqual(set(), found - known)
        self.assertEqual(set(), known - found)

    def test_the_groups_follow_the_source_sets_of_the_build(self):
        build = {name: (ROOT / name / "build.gradle.kts").read_text(encoding="utf-8") for name in ("core", "app", "lint-rules")}
        for folder in ("core/src/brokenInput/kotlin", "core/src/sourceText/kotlin", "core/src/networkFaults/kotlin", "app/src/sharedTest/kotlin"):
            self.assertTrue(any(folder.split("/", 1)[1] in text.replace("../core/", "") for text in build.values()), folder)


if __name__ == "__main__":
    unittest.main()
