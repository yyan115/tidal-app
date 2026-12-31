package io.github.yyan115.opentune

import androidx.media3.common.Player
import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules for the tests that run on a device. */
class DeviceTestRulesTest {
    private val tests = File(
        "src/androidTest/kotlin/io/github/yyan115/opentune"
    ).walkTopDown().filter { it.extension == "kt" }.toList()

    /**
     * The runner DeviceTestRunner starts the checks that every device test passes. A test that runs
     * with another runner, or that takes the checks away, would pass without them in silence.
     */
    @Test fun everyDeviceTestRunsWithTheRunnerThatStartsTheChecks() {
        val runner = "io.github.yyan115.opentune.DeviceTestRunner"
        val build = SourceText.code(File("build.gradle.kts").readText())
        assertTrue(SourceText.holds(build, "testInstrumentationRunner = \"$runner\""))
        val start = SourceText.squeeze(
            SourceText.code(tests.single { it.name == "DeviceTestRunner.kt" }.readText())
        ).substringAfter("overridefunonStart(){").substringBefore("super.onStart()")
        assertTrue("The tests start before the app has a network", "AppNetwork().await()" in start)
        val lines = File("../scripts").walkTopDown().filter { it.extension == "sh" }
            .flatMap { it.readLines() }.toList()
        val calls = lines.filter { "Runner\"" in it || it.endsWith("Runner") }
        assertTrue("No script that starts tests is found", calls.isNotEmpty())
        assertEquals(emptyList<String>(), calls.filter { "/$runner" !in it })
        // The builder of the runners knows a test by this package.
        val classes = tests + File("../core/src/brokenInput").walkTopDown().filter { it.isFile }
        assertEquals(
            "Test classes outside the package of the app run without the checks",
            emptyList<String>(),
            classes.filter { !it.readText().startsWith("package io.github.yyan115.opentune") }
                .map { it.name }
        )
        val change = Regex("""ProxySelector\.setDefault\(|setVmPolicy\(|\.realOnes = """)
        assertEquals(
            "These take away what the checks see",
            listOf("DeviceChecks.kt", "DeviceChecksTest.kt"),
            tests.filter { change.containsMatchIn(it.readText()) }.map { it.name }.sorted()
        )
    }

    /**
     * A test with RealServers may reach the servers of other people. Only the tests with an account
     * are made for them, and those do not run in the checks.
     */
    @Test fun onlyTheTestsWithAnAccountReachRealServers() {
        fun with(text: String) = tests.filter { file ->
            SourceText.code(file.readText()).lines().any { it.trim().endsWith(text) }
        }.map { it.name }.sorted()
        val account = with("LiveAccount.rule()")
        assertTrue("Only $account are found", account.size >= 7)
        assertEquals(account, with("@RealServers"))
    }

    /**
     * A call that puts a song or a playlist into the library of the app, also one that is handed
     * over as a reference, as in `songs.forEach(app.library::save)`.
     */
    private val adds = Regex(
        """library(\.|::)(save|saveAll|played|setFavorite|recordPlay|addToPlaylist|createPlaylist|importPlays)\b|importer\.import|addDeviceFolder|folders\.(add|scan)|(model|vm)\.(import|addToPlaylist|createPlaylist|toggleFavorite)\("""
    )

    @Test fun aCallAndAReferenceBothCountAsAnAddition() {
        assertTrue(adds.containsMatchIn("app.library.save(track)"))
        assertTrue(adds.containsMatchIn("tracks.forEach(app.library::save)"))
        assertTrue("A read is no addition", !adds.containsMatchIn("app.library.savedTracks()"))
    }

    /**
     * What gives a test the data of the app: its library, its settings and its downloads. A song
     * that plays is written into the library as well, and so is an answer of TIDAL. A screen of the
     * app takes over the queue that an earlier player saved.
     */
    private val app = Regex(
        """as\s+OpenTuneApp|MainViewModel::class|Rule<MainActivity>|ActivityScenario\.launch|""" +
            """(EmptyPlayer|EmptyDownloadQueue|FakeTidal)\("""
    )

    @Test fun aDeviceTestThatUsesTheAppLeavesItsDataAsItFoundThem() {
        val using = tests.filter { file ->
            file.readText().let { "@RunWith" in it && app.containsMatchIn(it) }
        }
        assertTrue("Only ${using.size} tests that use the app are found", using.size >= 100)
        assertEquals(
            "These tests use the app without the LibraryCleanup rule",
            emptyList<String>(),
            using.filter { "LibraryCleanup()" !in it.readText() }.map { it.name }
        )
    }

    @Test fun aDeviceTestThatAddsToTheLibraryTakesItOutAgain() {
        assertTrue("The device tests are not found from ${File(".").absolutePath}", tests.size > 20)
        val leaving = tests.filter { file ->
            file.readText().let {
                adds.containsMatchIn(SourceText.squeeze(it)) && "LibraryCleanup()" !in it
            }
        }.map { it.name }
        assertEquals(
            "These tests add to the library without the LibraryCleanup rule",
            emptyList<String>(),
            leaving
        )
    }

    /**
     * The tests share one phone. A setting that stays decides what the tests after it see: a phone
     * that was left at night drew their pages dark, and one that was left on a small screen ran
     * them on that. A rule puts a setting back also when the test or its preparation fails, so the
     * commands that change the phone are in the rules.
     */
    @Test fun aTestChangesThePhoneThroughARuleThatPutsItBack() {
        val change = Regex(
            """settings (put|delete) |uimode night |overlay (en|dis)able|wm (size|density) |""" +
                """allow_listener |svc (wifi|data) |setRotation\("""
        )
        for (command in listOf(
            "shell(\"settings put global heads_up_notifications_enabled 0\")",
            "BottomStrip.shell(\"cmd uimode night auto\")",
            "shell(\"wm size 720x1280\")"
        )) {
            assertTrue(command, change.containsMatchIn(command))
        }
        val rules = listOf(
            "CompanionApp.kt",
            "DisplaySettings.kt",
            "RealNetwork.kt",
            // The rule SmallScreen puts back what this class has read.
            "ScreenOverride.kt",
            "SoftKeyboard.kt"
        )
        // These switch the network or the battery saving off, or ask Android for a screen that it
        // may refuse, and put it back in a finally block or after the test.
        val byThemselves = listOf(
            "DebugLogEventsTest.kt",
            "LibraryArtworkLiveTest.kt",
            "LiveServiceTest.kt",
            "PlaybackSoakLiveTest.kt",
            "PlayerLayoutTest.kt",
            "ScreenOverrideTest.kt"
        )
        val shared = File("src/sharedTest/kotlin").walkTopDown().filter { it.extension == "kt" }
        assertEquals(
            "Only these change the phone, see DisplaySettings",
            (rules + byThemselves).sorted(),
            (tests + shared).filter { change.containsMatchIn(SourceText.code(it.readText())) }
                .map { it.name }.sorted()
        )
    }

    /**
     * The player leaves out a seek to the millisecond that it plays, and then no new output opens.
     * A song that plays comes to any place by itself.
     */
    @Test fun aTestThatLooksAtTheOutputsSeeksFromAnotherPlace() {
        val direct = Regex("""\bmodel\.seek\(""")
        fun trusts(test: String) = "outputs" in test && direct.containsMatchIn(test)
        assertTrue(trusts("val opened = outputs.opened\n model.seek(1_000)"))
        assertFalse(trusts("val opened = outputs.opened\n seekFromElsewhere(model, 1_000)"))
        assertEquals(
            "These tests wait for an output after a seek, see SeekFromElsewhere.kt",
            emptyList<String>(),
            tests.filter { trusts(SourceText.code(it.readText())) }.map { it.name }
        )
    }

    /**
     * The player service puts the result of the check of the 24-bit output in place and starts the
     * song again when the check fails. A screen of the catalog put another one there for the time
     * that it showed. The next screen was made before that one had gone, so the wrong result stayed
     * for every test after them, and no song was started again.
     */
    @Test fun noTestReplacesTheResultOfTheOutputCheckOfTheApp() {
        val replaces = Regex("""OutputPolicy\.state\s*=(?!=)""")
        assertTrue(replaces.containsMatchIn("OutputPolicy.state = it"))
        assertFalse(replaces.containsMatchIn("if (OutputPolicy.state == before)"))
        val shared = File("src/sharedTest/kotlin").walkTopDown().filter { it.extension == "kt" }
        assertEquals(
            emptyList<String>(),
            (tests + shared).filter { replaces.containsMatchIn(it.readText()) }.map { it.name }
        )
    }

    /**
     * The player keeps a setting while its service lives, also without a queue, and the device
     * tests share one player. What a test sets is taken back by EmptyPlayer, or it would decide how
     * the player of a later test starts.
     */
    @Test fun whatATestSetsOnThePlayerIsTakenBackBeforeTheNextTest() {
        // A song goes with the queue. The service refuses the others from every controller, see
        // PlaybackCommands.
        val notKept = setOf(
            "mediaItem",
            "mediaItems",
            "playbackSpeed",
            "volume",
            "trackSelectionParameters"
        )
        val settings = Player::class.java.methods
            .filter { it.name.startsWith("set") && it.parameterCount == 1 }
            .map { method -> method.name.removePrefix("set").replaceFirstChar(Char::lowercase) }
            .filter { it !in notKept }
        val sets = Regex("""\.(${settings.joinToString("|")})\s*=(?!=)""")
        fun settingsIn(files: List<File>) = files
            .flatMap { file -> sets.findAll(SourceText.code(file.readText())) }
            .map { it.groupValues[1] }.toSet()
        val inTests = settingsIn(tests)
        val takenBack = settingsIn(tests.filter { it.name == "EmptyPlayer.kt" })
        assertTrue("$inTests", inTests.containsAll(listOf("repeatMode", "shuffleModeEnabled")))
        assertEquals("EmptyPlayer leaves these", emptySet<String>(), inTests - takenBack)
        // A test starts a song with a call as well.
        assertTrue("EmptyPlayer leaves the wish to play", "playWhenReady" in takenBack)
    }

    /**
     * A wait that takes the position or the play state of the screen as the sign of a song that is
     * heard. A wait that names the outputs beside it is none.
     */
    private fun asksTheScreen(wait: String) = "outputs" !in wait &&
        Regex("""position|(?<!!)model\.state\.value\.playback\.playing""").containsMatchIn(wait)

    /** The conditions that a test waits for, with the function of the screen or with its own. */
    private fun waits(test: String) =
        Regex("""\b(waitUntil|waitFor|await)\(("[^"]*")?[^"{}]*\)\{[^}]*""")
            .findAll(SourceText.squeeze(test)).map { it.value }

    @Test fun aWaitForTheScreenIsToldFromOneForTheOutputs() {
        fun asks(condition: String) = waits("compose.waitUntil(5_000) { $condition }")
            .single().let(::asksTheScreen)
        assertTrue(asks("model.position.value > 200"))
        assertTrue(asks("shown(notice) || model.state.value.playback.playing"))
        assertFalse(asks("model.state.value.playback.playing && outputs.playedMs() > 200"))
        assertFalse("A wait for the pause", asks("!model.state.value.playback.playing"))
    }

    /**
     * The screen and a controller of the player move the position of a song on by the clock while
     * the player counts as playing, also when the output stands still. So a wait for the position
     * to pass a point is over in a song that nobody hears.
     */
    @Test fun aTestThatWaitsForASongToGoOnAsksTheOutputs() {
        val passing = Regex("""position\.value>[^=]|currentPosition>""")
        fun trusts(test: String) =
            waits(test).any { "outputs" !in it && passing.containsMatchIn(it) }
        assertTrue(trusts("compose.waitUntil(5_000) { model.position.value > nearEnd + 500 }"))
        assertTrue(trusts("await(\"song $1\") { onMain { player.currentPosition >= from + 9 } }"))
        assertFalse(trusts("compose.waitUntil(5_000) { outputs.playedMs() > 500 }"))
        assertFalse(trusts("await(\"it goes on\") { outputs.playedMs() >= 1_000 }"))
        assertFalse(
            "The place of a seek",
            trusts("compose.waitUntil(9) { position.value in 1..2 }")
        )
        assertEquals(
            "These tests take the position of the player for sound, see AndroidOutputs",
            emptyList<String>(),
            tests.filter { trusts(it.readText()) }.map { it.name }
        )
    }

    /**
     * The player counts as playing while the library tries an output that was refused again, and
     * the screen moves its position on by the clock. A test that took this for a song took a
     * notice that was still to come for a song that went around the bit-perfect connection, and it
     * would take a song that has no output for one that plays.
     */
    @Test fun aTestOfBitPerfectOutputAsksTheOutputsWhetherASongIsHeard() {
        val dac = Regex("""\bMixerPort\b|MadeUpDac\(|"usbDac"|class BitPerfect""")
        val bitPerfect = tests.filter { dac.containsMatchIn(it.readText()) }
        assertTrue("Only ${bitPerfect.size} tests found", bitPerfect.size >= 9)
        val asking = bitPerfect.filter { waits(it.readText()).any(::asksTheScreen) }
        assertEquals(
            "These tests take the screen for the output, see AndroidOutputs",
            emptyList<String>(),
            asking.map { it.name }
        )
    }
}
