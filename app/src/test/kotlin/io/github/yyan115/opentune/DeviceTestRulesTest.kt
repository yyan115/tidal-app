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
     * NewPlayer gives the player a song, which the player writes into the library. Before the
     * cleanup had looked at the library, the song stayed for the tests after it, and a list of a
     * car had one song less than the list of the app.
     */
    @Test fun theSongOfTheNewPlayerIsTakenOutOfTheLibraryAgain() {
        fun order(source: String, rule: String) = checkNotNull(
            Regex("""order = (-?\d+)\)\s+val \w+ = $rule\(\)""").find(source)
        ) { "The order of $rule is not found" }.groupValues[1].toInt()
        val using = tests.map { it.name to it.readText() }.filter { "= NewPlayer()" in it.second }
        assertTrue("No test with a new player is found", using.isNotEmpty())
        assertEquals(
            "In these tests NewPlayer runs before LibraryCleanup",
            emptyList<String>(),
            using.filter { (_, source) ->
                order(source, "NewPlayer") < order(source, "LibraryCleanup")
            }.map { it.first }
        )
    }

    /** ActivityScenario throws for its state while Android changes it, see StateOfAScreen. */
    @Test fun aTestAsksTheScreenAndNotTheScenarioForItsState() {
        val asks = Regex("""\bscenario\.state\b""")
        assertTrue(asks.containsMatchIn("compose.activityRule.scenario.state == RESUMED"))
        assertEquals(
            "These tests ask the scenario for the state",
            emptyList<String>(),
            tests.filter { asks.containsMatchIn(SourceText.code(it.readText())) }.map { it.name }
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
            // Keeps the system interface from the service of the player while a test ends it.
            "FreePlayerService.kt",
            "RealNetwork.kt",
            // The rule SmallScreen puts back what this class has read.
            "ScreenOverride.kt",
            "SoftKeyboard.kt",
            // Lays the device of a run on its side again before each test.
            "TurnedScreen.kt"
        )
        // These switch the network or the battery saving off, or ask Android for a screen that it
        // may refuse, and put it back in a finally block or after the test.
        val byThemselves = listOf(
            "DebugLogEventsTest.kt",
            "LibraryArtworkLiveTest.kt",
            "LiveServiceTest.kt",
            "PlaybackSoakLiveTest.kt",
            "ReleaseAppTest.kt",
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

    private fun closing(code: String, open: Int): Int {
        val up = code[open]
        val down = if (up == '(') ')' else '}'
        var depth = 0
        for (at in open until code.length) {
            if (code[at] == up) {
                depth++
            } else if (code[at] == down && --depth == 0) {
                return at
            }
        }
        return code.lastIndex
    }

    /** The code of [source] without its comments and with every text of one line emptied. */
    private fun bare(source: String) = SourceText.code(source)
        .replace(Regex(""""(?:\\.|[^"\\\n])*""""), "\"\"")

    /** The loops of [code] that wait for something to happen, as ranges of [code]. */
    private fun waitingLoops(code: String): List<IntRange> {
        val clock = Regex("""(currentTimeMillis|uptimeMillis|elapsedRealtime|elapsed)\(\)""")
        val leaves = Regex("""\b(return|break)\b""")
        val whileLoops = Regex("""\bwhile\s*\(""").findAll(code).mapNotNull { loop ->
            val end = closing(code, loop.range.last)
            var next = end + 1
            while (next < code.length && code[next].isWhitespace()) next++
            val last = if (code.getOrNull(next) == '{') {
                closing(code, next)
            } else {
                code.indexOf('\n', next).takeIf { it >= 0 } ?: code.lastIndex
            }
            val condition = code.substring(loop.range.last + 1, end)
            // A loop that only a time ends, and that nothing leaves earlier, waits on the clock.
            val onTheClock = clock.containsMatchIn(condition) && "&&" !in condition &&
                "||" !in condition &&
                !leaves.containsMatchIn(code.substring(minOf(next, last), last + 1))
            (loop.range.first..last).takeUnless { onTheClock }
        }
        val others = Regex("""\bdo\s*\{|\bwaitUntil(\([^()]*\))?\s*\{""").findAll(code)
            .map { it.range.first..closing(code, it.range.last) }
        return (whileLoops + others).toList()
    }

    /** The lines of [source] with a pause that waits on the clock. */
    private fun clockPauses(source: String): List<Int> {
        val code = bare(source)
        val loops = waitingLoops(code)
        return Regex("""\b(Thread|SystemClock)\.sleep\(|(?<![.\w])delay\(""").findAll(code)
            .filter { pause -> loops.none { pause.range.first in it } }
            .map { SourceText.lineAt(code, it.range.first) }.toList()
    }

    @Test fun aPauseThatALoopForAStateHoldsIsToldFromAWaitOnTheClock() {
        fun waitsOnTheClock(code: String) = clockPauses(code).isNotEmpty()
        assertTrue(waitsOnTheClock("act()\nThread.sleep(500)\nlook()"))
        assertTrue(waitsOnTheClock("repeat(40) {\n    Thread.sleep(250)\n}"))
        assertTrue(
            waitsOnTheClock("while (System.currentTimeMillis() < end) {\n Thread.sleep(9)\n}")
        )
        assertFalse(waitsOnTheClock("while (!done()) {\n    Thread.sleep(50)\n}"))
        assertFalse(waitsOnTheClock("while (!done()) Thread.sleep(50)"))
        assertFalse(
            waitsOnTheClock(
                "while (System.currentTimeMillis() < end) { if (a()) return\n delay(9) }"
            )
        )
        assertFalse(waitsOnTheClock("compose.waitUntil(5_000) {\n Thread.sleep(9)\n still()\n}"))
    }

    /**
     * A pause of a fixed length passes on a fast machine and fails on a slow one, or passes
     * without the thing having happened. So a pause stands in a loop that waits for a state. These
     * are the pauses that wait for no state, each with what it is. A number here only goes down.
     */
    @Test fun aDeviceTestWaitsForTheThingAndNotOnTheClock() {
        val onTheClock = mapOf(
            // The crawler reads the screen again until it stays, after each of these.
            "AppCrawlerTest.kt" to 3,
            // The pace of the writes to an output.
            "BitPerfectOutputTest.kt" to 1,
            // Android loses a change of the battery saving now and then, and it is made again.
            "DebugLogEventsTest.kt" to 1,
            // Songs that are added at moments of their own, and a queue that has to stay still.
            "DownloadRunTest.kt" to 2,
            // The time in which a picture is tried again.
            "LargeCoverTest.kt" to 1,
            // The work of an ended service is held back for a while.
            "LastPlayTest.kt" to 1,
            // The clock has to move between two reads of a file.
            "LocalImporterTest.kt" to 1,
            // No sound may start in this time.
            "OutputSequenceTest.kt" to 1,
            // Android may not end the app in this time.
            "PlaybackWithoutScreenTest.kt" to 1,
            // The thread that writes the stacks of a test that hangs.
            "PlayerLayoutTest.kt" to 1,
            // The first two seconds of a screen are looked at.
            "ScreenChangeTest.kt" to 1,
            // Pictures of screens that never rest, for a person.
            "ScreenTourTest.kt" to 2,
            // Tests with a real account, which the checks do not run.
            "LibraryArtworkLiveTest.kt" to 1,
            "PagesLiveTest.kt" to 2,
            "PlaybackSoakLiveTest.kt" to 3
        )
        assertEquals(
            "A new pause waits for no state, or one is gone and its number stays",
            onTheClock.toSortedMap(),
            tests.associate { it.name to clockPauses(it.readText()).size }
                .filterValues { it > 0 }.toSortedMap()
        )
    }

    /** What a test acts on while it waits: a switch that is turned over, a tap or a seek. */
    private fun actsWhileItWaits(source: String): Boolean {
        val code = bare(source)
        val act = Regex("""\btoggle\w*\(|performClick\(|\.seek\(""")
        return Regex("""\bwaitUntil(\([^()]*(\([^()]*\))?[^()]*\))?\s*\{""").findAll(code).any {
            act.containsMatchIn(code.substring(it.range.last, closing(code, it.range.last) + 1))
        }
    }

    /**
     * A condition is looked at many times, and faster than the app answers. A switch that it turns
     * over is turned back by the next look.
     */
    @Test fun whatATestWaitsForChangesNothing() {
        assertTrue(actsWhileItWaits("waitUntil(9) { if (on) model.toggleShuffle()\n !on }"))
        assertFalse(actsWhileItWaits("model.toggleShuffle()\n waitUntil(9) { !on }"))
        assertEquals(
            "SeekFromElsewhere.kt seeks once, when the song is at another place",
            listOf("SeekFromElsewhere.kt"),
            tests.filter { actsWhileItWaits(it.readText()) }.map { it.name }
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
     * The fake TIDAL has no stream for a song unless a test gives it one, and the player skips
     * such a song within 30 ms. A test that waits for it to be the current one can miss it.
     */
    @Test fun aTestThatWaitsForASongOfTheFakeKeepsItThere() {
        val waited = Regex("""waitUntil[^{}]*\{[^{}]*track\?\.id==""")
        val kept = Regex("""manifest|localUri|hold="playbackinfo""")
        fun missable(test: String) = SourceText.squeeze(test).let {
            "FakeTidal(" in it && waited.containsMatchIn(it) && !kept.containsMatchIn(it)
        }
        val wait = "FakeTidal() compose.waitUntil(9) { model.state.value.playback.track?.id == id }"
        assertTrue(missable(wait))
        assertFalse(missable("tidal.hold = \"playbackinfo\"\n $wait"))
        assertEquals(
            "These tests wait for a song whose stream the fake refuses",
            emptyList<String>(),
            tests.filter { missable(it.readText()) }.map { it.name }
        )
    }

    /**
     * The covers of the checks are songs of one second. The player has left such a song before a
     * test has looked at the screen twice, and the menu of the player goes with it.
     */
    @Test fun aTestThatReadsThePlayerOfASongOfOneSecondPausesIt() {
        val short = Regex("""cover-[ab]\d?\.flac""")
        val reads = Regex(""""Track options"|"player-cover"|"Audio details"|Queue · """)
        fun leaves(test: String) = short.containsMatchIn(test) && "model.play(" in test &&
            reads.containsMatchIn(test) && "togglePlay" !in test
        val play = "\"cover-a1.flac\" model.play(songs) \"Track options\""
        assertTrue(leaves(play))
        assertFalse(leaves("$play model.togglePlay()"))
        assertEquals(
            emptyList<String>(),
            tests.filter { leaves(it.readText()) }.map { it.name }
        )
    }

    /**
     * Android 12L names no active window after the app came back, until a test asks for the
     * windows of the screen.
     */
    @Test fun aTestThatReadsTheActiveWindowAsksForTheWindowsOfTheScreen() {
        val blind = tests.filter { file ->
            file.readText().let {
                "rootInActiveWindow" in it && "FLAG_RETRIEVE_INTERACTIVE_WINDOWS" !in it
            }
        }
        assertEquals(emptyList<String>(), blind.map { it.name })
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
