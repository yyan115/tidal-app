package io.github.yyan115.opentune

import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.LocalPlaybackPosition
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.PlaybackState
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * The full player and the queue while the player changes under them. The whole app is drawn over
 * the player service, and every tap is one on the screen.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class PlayerFollowsTheQueueTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule(order = 2)
    val stage = ServiceStage()

    private val restoration = StateRestorationTester(compose)

    /** The number of the start of the app. A new one draws the screens over its new model. */
    private val started = mutableIntStateOf(0)

    /** What the player is said to hold, or null for what it does hold. */
    private val held = mutableStateOf<PlaybackState?>(null)

    @Before fun draw() {
        stage.app.settings.update {
            it.copy(welcomeDone = true, setupPending = false, checkUpdates = false)
        }
        // The usual maker of the models keeps the app of the first test of the run.
        val _ = ViewModelProvider(
            compose.activity,
            ViewModelProvider.AndroidViewModelFactory(stage.app)
        )[PagesViewModel::class.java]
        restoration.setContent {
            key(started.intValue) {
                val state by stage.model.state.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalPlaybackPosition provides stage.model.position) {
                    OpenTuneTheme("dark") {
                        OpenTuneRoot(
                            stage.model,
                            held.value?.let { state.copy(playback = it) } ?: state
                        )
                    }
                }
            }
        }
    }

    private fun text(id: Int, vararg words: Any) = stage.app.getString(id, *words)

    private fun shows(what: androidx.compose.ui.test.SemanticsMatcher) =
        compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    private fun until(what: String, done: () -> Boolean) = stage.until(what) {
        compose.waitForIdle()
        done()
    }

    private val closePlayer get() = hasContentDescription(text(R.string.player_close))

    /** A song of 90 seconds in a file of its own. */
    private fun longSong(): Track {
        val folder = File(stage.app.filesDir, "long").apply { mkdirs() }
        val file = Songs(folder, count = 1, seconds = 90).file("song-0")
        return Track(
            "local:long",
            "Long",
            "Artist",
            durationMs = 90_000,
            localUri = Uri.fromFile(file).toString()
        )
    }

    private fun songs(count: Int, album: String = "Album") =
        stage.songs(count).map { it.copy(album = album) }

    /** Plays [tracks] and opens the full player with a tap on the small one. */
    private fun openPlayer(tracks: List<Track>, source: String = "") {
        stage.model.play(tracks, source = source)
        until("the first song plays") { stage.player.isPlaying }
        compose.onNode(hasTestTag("mini-player")).performClick()
        until("the full player opens") { shows(closePlayer) }
    }

    private fun openQueue(count: Int) {
        compose.onNode(hasText(text(R.string.player_queue_count, count))).performClick()
        until("the queue opens") { shows(hasText(text(R.string.queue_title))) }
    }

    // Fixes: Seek bar doing nothing after the song that played was removed from the end of the queue
    @Test fun aSeekAfterTheLastSongWasRemovedMovesASongThatHadNotPlayed() {
        val tracks = songs(2)
        stage.model.play(tracks, 1)
        until("the last song plays") { stage.player.isPlaying }
        compose.onNode(hasTestTag("mini-player")).performClick()
        until("the full player opens") { shows(closePlayer) }
        stage.model.removeQueue(1)
        until("the queue ran out") { stage.player.playbackState == Player.STATE_ENDED }
        stage.pass(600)
        compose.onNode(
            androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        ).performSemanticsAction(SemanticsActions.SetProgress) { set -> val _ = set(20_000f) }
        stage.pass(1_000)
        compose.waitForIdle()
        assertTrue("The song stays at its start", stage.player.currentPosition >= 20_000)
    }

    // Fixes the kind (table): Seek bar doing nothing after the song that played was removed from the end of the queue
    @Test fun theSeekBarMovesASongThatThePlayerHasNotRead() {
        val states = listOf<Pair<String, () -> Unit>>(
            "after the app started again" to {
                stage.play(songs(2))
                stage.pass(1_500)
                stage.restart()
                started.intValue++
                until("the queue is back") { shows(hasTestTag("mini-player")) }
            },
            "after the playing last song was removed" to {
                stage.model.play(songs(2), 1)
                until("the last song plays") { stage.player.isPlaying }
                stage.model.removeQueue(1)
                until("the queue ran out") { stage.player.playbackState == Player.STATE_ENDED }
            }
        )
        for ((what, reach) in states) {
            reach()
            compose.onNode(hasTestTag("mini-player")).performClick()
            until("$what: the full player opens") { shows(closePlayer) }
            stage.pass(600)
            compose.onNode(
                androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
            ).performSemanticsAction(SemanticsActions.SetProgress) { set -> val _ = set(20_000f) }
            stage.pass(1_000)
            compose.waitForIdle()
            assertTrue("$what: the song stays", stage.player.currentPosition >= 20_000)
            compose.onNode(closePlayer).performClick()
            stage.model.stopPlayback()
            until("$what: stopped") { stage.player.mediaItemCount == 0 }
        }
    }

    // Fixes: Full player opening by itself after the queue was cleared
    @Test fun theNextSongAfterClearLeavesTheFullPlayerClosed() {
        openPlayer(songs(2))
        openQueue(2)
        compose.onNode(hasText(text(R.string.action_clear))).performClick()
        until("the question") { shows(hasText(text(R.string.queue_clear_title))) }
        compose.onAllNodes(hasText(text(R.string.action_clear)))[1].performClick()
        until("the queue is empty") { stage.player.mediaItemCount == 0 }
        stage.pass(1_000)
        stage.model.play(songs(3))
        until("a song plays again") { stage.player.isPlaying }
        stage.pass(1_000)
        assertEquals(
            "The full player opened by itself",
            false,
            shows(closePlayer)
        )
    }

    // Fixes the kind (table): Full player opening by itself after the queue was cleared
    @Test fun theFullPlayerStaysClosedHoweverTheQueueWasEmptied() {
        val ways = listOf<Pair<String, () -> Unit>>(
            "the queue cleared" to { stage.model.clearQueue() },
            "playback stopped from outside" to { stage.player.clearMediaItems() },
            "the only song removed" to { stage.model.removeQueue(0) }
        )
        for ((what, empty) in ways) {
            openPlayer(songs(1))
            empty()
            until("$what: the queue is empty") { stage.model.state.value.playback.queue.isEmpty() }
            stage.model.play(songs(2))
            until("$what: a song plays again") { stage.player.isPlaying }
            stage.pass(1_000)
            assertEquals("$what: the full player opened by itself", false, shows(closePlayer))
            stage.model.stopPlayback()
            until("$what: stopped") { stage.model.state.value.playback.queue.isEmpty() }
        }
    }

    // Fixes: Queue shown as empty for a moment after Android had ended the app
    // Fixes the kind (table): Queue shown as empty for a moment after Android had ended the app
    @Test fun theQueueIsNotCalledEmptyBeforeThePlayerHasAnswered() {
        val tracks = songs(3)
        openPlayer(tracks)
        openQueue(3)
        val empty = hasText(text(R.string.queue_empty_title))
        // Android ended the app. Its screen comes back as it was, and the player has not
        // answered yet, which is so for a moment and also for longer on a slow phone.
        held.value = PlaybackState()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        for (moment in listOf("at once", "a second later")) {
            assertEquals("$moment: the queue is called empty", false, shows(empty))
            stage.pass(1_000)
        }
        held.value = null
        until("the queue is back") { shows(hasText(text(R.string.queue_title))) }
        assertEquals(false, shows(empty))
        assertTrue(shows(hasText(tracks[2].title)))
    }

    /** Keeps the saved queue from coming back until [then] has run, as a long sign-out does. */
    private fun whileTheQueueIsHeldBack(then: () -> Unit) {
        val turn = ReflectionHelpers.getField<Mutex>(stage.app.account, "turn")
        assertTrue(turn.tryLock())
        try {
            then()
        } finally {
            turn.unlock()
        }
    }

    /** Plays the second of [tracks] for a moment, so that it is the saved song and its place. */
    private fun leaveASavedQueue(tracks: List<Track>) {
        tracks.forEach(stage.app.library::save)
        stage.model.play(tracks, 1)
        until("the saved song plays") { stage.player.isPlaying }
        stage.pass(1_500)
    }

    /** Ends the app and starts it again while the saved queue is held back, and runs [then]. */
    private fun startedAgainWithoutTheQueueYet(then: () -> Unit) = whileTheQueueIsHeldBack {
        stage.restart(waits = false)
        started.intValue++
        stage.pass(1_000)
        then()
        stage.pass(500)
    }

    private val onHome get() = hasAnyAncestor(hasTestTag("home-list"))

    /**
     * Ends the app and starts it again while every worker for computing is busy, and runs [then].
     * The saved queue is decoded on one of them, so it is not there yet, while the library can be
     * read and Home shows what it holds.
     */
    private fun startedAgainWhileTheQueueIsStillDecoded(then: () -> Unit) {
        val free = CountDownLatch(1)
        val workers = maxOf(2, Runtime.getRuntime().availableProcessors())
        repeat(workers) {
            val _ = CoroutineScope(Dispatchers.Default).launch { free.await() }
        }
        try {
            stage.restart(waits = false)
            started.intValue++
            then()
            stage.pass(500)
        } finally {
            free.countDown()
        }
    }

    @Test fun theCardOfHomePlaysTheSavedQueueWhileItIsStillBeingRead() {
        val tracks = songs(3)
        // Home and its card are there for a listener who is signed in.
        val file = File(checkNotNull(Uri.parse(tracks[0].localUri).path))
        StreamingTidal(file.readBytes()).connect(stage.app)
        val taps = listOf(
            "Play on the card" to hasContentDescription(text(R.string.player_play)),
            "the cover of the card" to hasTestTag("continue-cover")
        )
        for ((what, tapped) in taps) {
            leaveASavedQueue(tracks)
            startedAgainWhileTheQueueIsStillDecoded {
                until("$what: Home offers to go on") { shows(tapped.and(onHome)) }
                compose.onNode(tapped.and(onHome)).performClick()
            }
            until("$what: the queue plays") { stage.player.isPlaying }
            stage.pass(500)
            assertEquals(what, tracks.map(Track::id), stage.queue)
            assertEquals(what, 1, stage.player.currentMediaItemIndex)
            stage.model.stopPlayback()
            stage.model.closeAll()
            until("$what: stopped") { stage.player.mediaItemCount == 0 }
        }
    }

    @Test fun aSongQueuedWhileTheQueueIsStillBeingReadJoinsIt() {
        val tracks = songs(3)
        val added = tracks[0].copy(id = "local:added")
        val ids = tracks.map(Track::id)
        for ((next, expected) in listOf(
            false to listOf(ids[0], ids[1], added.id, ids[2]),
            true to listOf(ids[0], ids[1], added.id, ids[2])
        )) {
            val what = if (next) "Play next" else "Add to queue"
            leaveASavedQueue(tracks)
            startedAgainWithoutTheQueueYet { stage.model.queue(added, next) }
            until("$what: the song is in the queue") { added.id in stage.queue }
            stage.pass(1_000)
            assertEquals(what, expected, stage.queue)
            assertEquals("$what: the place", 1, stage.player.currentMediaItemIndex)
            assertEquals("$what: nothing was asked to play", false, stage.player.playWhenReady)
            stage.model.stopPlayback()
            until("$what: stopped") { stage.player.mediaItemCount == 0 }
        }
    }

    @Test fun shuffleAndRepeatStayForAListThatComesBeforeTheQueueIsBack() {
        val tracks = songs(3)
        val others = songs(5).map { it.copy(id = it.id + "-other") }
        others.forEach(stage.app.library::save)
        val lists = listOf<Pair<String, () -> Unit>>(
            "a list of the screen" to { stage.model.play(others) },
            "a list of a car" to {
                val car = stage.controller()
                car.setMediaItems(others.map { MediaItem.Builder().setMediaId(it.id).build() })
                car.prepare()
                car.play()
            }
        )
        for ((what, play) in lists) {
            leaveASavedQueue(tracks)
            stage.player.shuffleModeEnabled = true
            stage.player.repeatMode = Player.REPEAT_MODE_ALL
            stage.pass(1_500)
            startedAgainWithoutTheQueueYet(play)
            until("$what: the list plays") {
                stage.queue.size == others.size && stage.player.isPlaying
            }
            stage.pass(500)
            assertTrue("$what: shuffle is off", stage.player.shuffleModeEnabled)
            assertEquals("$what: repeat", Player.REPEAT_MODE_ALL, stage.player.repeatMode)
            stage.player.shuffleModeEnabled = false
            stage.player.repeatMode = Player.REPEAT_MODE_OFF
            stage.model.stopPlayback()
            until("$what: stopped") { stage.player.mediaItemCount == 0 }
        }
    }

    @Test fun aPauseOfAHeadsetCountsWhileTheQueueIsStillBeingRead() {
        val tracks = songs(3)
        leaveASavedQueue(tracks)
        startedAgainWithoutTheQueueYet {
            // A Bluetooth headset sends Play and Pause, and a car does the same.
            val headset = stage.controller()
            headset.play()
            stage.pass(300)
            headset.pause()
        }
        until("the queue is back") { stage.queue == tracks.map(Track::id) }
        stage.pass(2_000)
        assertEquals("The player plays after the pause", false, stage.player.playWhenReady)
        assertEquals(1, stage.player.currentMediaItemIndex)
    }

    // Fixes: Queue called empty and player closed by an event while the queue was brought back
    @Test fun anEventBeforeTheQueueIsBackDoesNotCallItEmpty() {
        val tracks = songs(3)
        openPlayer(tracks)
        openQueue(3)
        val empty = hasText(text(R.string.queue_empty_title))
        stage.pass(1_500)
        whileTheQueueIsHeldBack {
            // Android ended the app, and its screen comes back as it was.
            stage.restart(waits = false)
            restoration.emulateSavedInstanceStateRestore()
            stage.pass(1_000)
            // A car turns repeat on in that moment.
            stage.player.repeatMode = Player.REPEAT_MODE_ALL
            stage.pass(500)
            compose.waitForIdle()
            assertEquals("The queue is called empty", false, shows(empty))
        }
        until("the queue is back") { shows(hasText(tracks[2].title)) }
        assertTrue("The full player closed", shows(closePlayer))
    }

    // Fixes the kind (table): Queue called empty and player closed by an event while the queue was brought back
    @Test fun noEventMakesTheQueueKnownBeforeItIsBack() {
        val events = listOf<Pair<String, (Player) -> Unit>>(
            "repeat from a car" to { it.repeatMode = Player.REPEAT_MODE_ALL },
            "shuffle from a car" to { it.shuffleModeEnabled = true },
            "another speed" to { it.setPlaybackSpeed(1.5f) }
        )
        for ((what, event) in events) {
            stage.play(songs(3))
            stage.pass(1_500)
            whileTheQueueIsHeldBack {
                stage.restart(waits = false)
                stage.pass(1_000)
                event(stage.player)
                stage.pass(500)
                val playback = stage.model.state.value.playback
                assertEquals("$what: the screen says it knows the queue", false, playback.known)
            }
            until("$what: the queue is back") { stage.model.state.value.playback.queue.size == 3 }
            assertTrue(what, stage.model.state.value.playback.known)
            stage.player.repeatMode = Player.REPEAT_MODE_OFF
            stage.player.shuffleModeEnabled = false
            stage.player.setPlaybackSpeed(1f)
            stage.model.stopPlayback()
            until("$what: stopped") { stage.player.mediaItemCount == 0 }
        }
    }

    // Fixes: Seek bar showing the old place for a moment after a seek or a change of song
    // Fixes the kind (table): Seek bar showing the old place for a moment after a seek or a change of song
    @Test fun thePlaceThatIsShownFollowsAtOnce() {
        val tracks = listOf(songs(1)[0], longSong())
        openPlayer(tracks)
        stage.model.togglePlay()
        until("the song pauses") { !stage.player.isPlaying }
        fun shown() = stage.model.position.value to stage.model.state.value.playback.duration
        // What the player reports is taken in at once, and no time passes before the check, so
        // the next look at the player does not come into it.
        val moves = listOf<Triple<String, () -> Unit, Pair<Long, Long>>>(
            Triple("a seek", { stage.model.seek(40_000) }, 40_000L to 60_000L),
            Triple("a second seek", { stage.model.seek(12_000) }, 12_000L to 60_000L),
            Triple("the next song", { stage.model.next() }, 0L to 90_000L),
            Triple("the song before", { stage.model.previous() }, 0L to 60_000L)
        )
        for ((what, move, expected) in moves) {
            stage.pass(600)
            move()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(what, expected, shown())
        }
        stage.pass(600)
        compose.onNode(
            androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        ).performSemanticsAction(SemanticsActions.SetProgress) { set -> val _ = set(30_000f) }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertTrue("The bar shows the old place", shows(hasText("0:30")))
    }

    // Fixes: List named as the source of songs that were added to the queue later
    @Test fun aSongAddedByHandIsNotSaidToComeFromTheList() {
        openPlayer(songs(2), source = "Road trip")
        assertTrue(shows(hasText("Road trip")))
        stage.model.queue(
            Track("local:own", "Own", "Other", "Own album", localUri = songs(1)[0].localUri)
        )
        until("the song is added") { stage.player.mediaItemCount == 3 }
        stage.model.next()
        until("the added song plays") { stage.player.currentMediaItem?.mediaId == "local:own" }
        until("its album is named") { shows(hasText("Own album")) }
        assertEquals(false, shows(hasText("Road trip")))
        stage.model.next()
        until("the list goes on") { stage.player.currentMediaItemIndex == 2 }
        until("the list is named again") { shows(hasText("Road trip")) }
    }

    /** A downloaded song of TIDAL, so that Autoplay can ask for songs that resemble it. */
    private fun downloaded(id: String) =
        songs(1)[0].copy(id = id, title = "Downloaded", album = "First album")

    /** A TIDAL that answers with two songs that resemble the one that it is asked about. */
    private fun answerWithSimilarSongs(server: MockWebServer) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!request.path.orEmpty().contains("/radio")) {
                    return MockResponse().setResponseCode(404)
                }
                val items = listOf(9001, 9002).joinToString(",") {
                    """{"id":$it,"title":"Similar $it","album":{"id":1,"title":"Similar album"}}"""
                }
                return MockResponse().setBody("""{"items":[$items]}""")
            }
        }
        stage.app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                SignedIn,
                stage.app.http,
                apiBase = server.url("/v1/").toString(),
                authBase = server.url("/oauth/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
        )
        stage.app.settings.update {
            it.copy(autoplay = true, offline = false, avoidRepeatMinutes = 0)
        }
    }

    private object SignedIn : SessionStore {
        override fun read() = Session("a", "r", System.currentTimeMillis() + 3_600_000, "9", "US")

        override fun write(session: Session) = Unit

        override fun clear() = Unit
    }

    // Fixes the kind (table): List named as the source of songs that were added to the queue later
    @Test fun theListIsNamedForItsOwnSongsAlone() {
        val server = promptServer()
        answerWithSimilarSongs(server)
        // The songs that TIDAL names are on the device too, so that they play in the test.
        listOf("9001", "9002").forEach { stage.app.library.save(downloaded(it)) }
        openPlayer(listOf(downloaded("101")), source = "Road trip")
        stage.player.seekTo(stage.player.duration - 200)
        until("Autoplay goes on") { stage.player.currentMediaItem?.mediaId == "9001" }
        until("its album is named") { shows(hasText("Similar album")) }
        assertEquals(false, shows(hasText("Road trip")))
        // The marks are kept with the queue, for a song of Autoplay as for one added by hand.
        stage.model.togglePlay()
        stage.pass(2_000)
        // What the listener does, and the name that the full player shows above the song then.
        val kept = listOf<Triple<String, () -> Unit, String>>(
            Triple("the song of Autoplay", {}, "Similar album"),
            Triple("a song added by hand", { addByHandAndPlayIt() }, "Own album"),
            Triple("the song of the list", { stage.player.seekTo(0, 0) }, "Road trip")
        )
        for ((what, move, name) in kept) {
            move()
            assertNamed(what, name)
            stage.pass(2_000)
            stage.restart()
            started.intValue++
            until("$what: the queue is back") { shows(hasTestTag("mini-player")) }
            compose.onNode(hasTestTag("mini-player")).performClick()
            assertNamed("$what after a restart", name)
        }
        stage.app.replaceTidal(null)
        server.shutdown()
    }

    /** The full player names [name] as the place that the current song comes from. */
    private fun assertNamed(what: String, name: String) {
        until("$what: \"$name\" is named") { shows(hasText(name)) }
        assertEquals(what, name == "Road trip", shows(hasText("Road trip")))
    }

    private fun addByHandAndPlayIt() {
        val count = stage.player.mediaItemCount
        val own = songs(1, "Own album")[0].copy(id = "local:own", title = "Own")
        stage.model.queue(own, next = true)
        stage.until("the song is added") { stage.player.mediaItemCount == count + 1 }
        stage.player.seekTo(stage.player.currentMediaItemIndex + 1, 0)
    }

    /** How the text [words] of the queue is drawn: its colour. */
    private fun colour(words: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = compose.onAllNodes(
            hasText(words) and androidx.compose.ui.test.hasAnyAncestor(
                androidx.compose.ui.test.hasTestTag("queue-list")
            ),
            useUnmergedTree = true
        )[0]
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
            val _ = read(layouts)
        }
        return layouts.single().layoutInput.style.color
    }

    // Fixes: Title of a played song weaker than its artist in the queue
    // Fixes the kind (table): Title of a played song weaker than its artist in the queue
    @Test fun aPlayedSongIsDimmedAsAWhole() {
        val tracks = songs(5).mapIndexed { place, song -> song.copy(artist = "Artist $place") }
        openPlayer(tracks)
        repeat(3) { stage.model.next() }
        until("the fourth song plays") { stage.player.currentMediaItemIndex == 3 }
        openQueue(5)
        for (played in 0..2) {
            assertEquals(
                "Song $played has its title and its artist in the same colour",
                colour("Artist $played"),
                colour(tracks[played].title)
            )
            assertEquals(
                "Its artist keeps the colour",
                colour("Artist 4"),
                colour("Artist $played")
            )
            assertTrue(
                "A song to come stands out above song $played",
                colour(tracks[4].title).luminance() > colour(tracks[played].title).luminance()
            )
        }
    }
}
