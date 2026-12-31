package io.github.yyan115.opentune

import android.media.AudioManager
import android.net.ConnectivityManager
import android.view.KeyEvent
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.manualMarks
import java.time.Duration
import kotlin.random.Random
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowSystemClock

/** One random order of events of [PlayerAppRunsTest], with the model of what was asked. */
@UnstableApi
class PlayerAppOrder(
    private val stage: ServiceStage,
    private val world: PlayerAppWorld,
    private val random: Random
) {
    private val model = PlayerAppModel()
    private val screen get() = stage.model
    private val player get() = stage.player

    private class Move(
        val name: String,
        val weight: Int,
        val applies: () -> Boolean,
        val act: () -> Unit
    )

    private val queued get() = model.ids.isNotEmpty()

    /** A first list, from a player that holds nothing. */
    fun begin(): String {
        world.restart()
        screen.stopPlayback()
        stage.pass(SETTLE_MS)
        if (player.shuffleModeEnabled) screen.toggleShuffle()
        player.repeatMode = Player.REPEAT_MODE_OFF
        stage.pass(SETTLE_MS)
        newList()
        return "new list ${model.ids} at ${model.current}"
    }

    fun end() {
        world.tidal.gone = false
        screen.setSleepTimer(0)
        screen.stopPlayback()
        stage.pass(SETTLE_MS)
    }

    /** Takes an event that applies now, does it and gives its name. */
    fun next(): String {
        val open = moves.filter { it.applies() }
        var at = random.nextInt(open.sumOf { it.weight })
        val move = open.first {
            at -= it.weight
            at < 0
        }
        val before = "${model.current} of ${model.ids.size}"
        // A paused player that waits on a song that cannot play passes over it at some later event.
        val unsettled = model.onBroken && !model.wants
        move.act()
        if (unsettled) {
            model.open()
            model.orderKnown()
            model.orderOpen = true
        }
        return "${move.name} (from $before)"
    }

    /** Whether the player wants to play and stands on a failure, which it may still try again. */
    val failed get() = player.playerError != null && player.playWhenReady

    /** Whether the last event left something for the player to decide. */
    val open get() = model.orderOpen || model.placeOpen || model.playOpen

    /** What does not fit between the model and the app, or null. */
    fun wrong(): String? {
        val ids = stage.queue
        val wants = player.playWhenReady
        val heard = if (model.playOpen) {
            ids.isNotEmpty() && wants && player.playbackState == Player.STATE_READY &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        } else {
            model.sounds
        }
        val some = ids.isNotEmpty()
        // A paused player can stand on a song that cannot play, or past it.
        val waits = model.onBroken && !model.wants
        return when {
            !model.orderOpen && ids != model.ids -> "the queue is $ids, not ${model.ids}"

            model.orderOpen && orderWrong(ids) != null -> orderWrong(ids)

            !model.placeOpen && !waits && some && player.currentMediaItemIndex != model.current ->
                "place ${player.currentMediaItemIndex} plays, not ${model.current} of $ids"

            !model.playOpen && some && wants != model.wants ->
                "the player is set to play $wants, the listener wants ${model.wants}"

            player.isPlaying != (heard && !model.onBroken) ->
                "sound ${player.isPlaying}, expected $heard, in state ${player.playbackState}" +
                    ", held back ${player.playbackSuppressionReason}"

            model.chosen?.let { it != player.currentMediaItem?.mediaId } == true ->
                "${player.currentMediaItem?.mediaId} plays, not ${model.chosen} that was tapped"

            else -> world.shownWrong() ?: world.notifiedWrong()
        }
    }

    /** What does not fit in a queue whose order is open in part, or null. */
    private fun orderWrong(ids: List<String>): String? {
        val songs = ids.zip(player.manualMarks())
        val asked = model.ids.zip(model.manual)
        val order = compareBy<Pair<String, Boolean>>({ it.first }, { it.second })
        val listed = songs.filterNot { it.second }.map { it.first }
        val restored = model.restores?.filter { it in listed }
        return when {
            songs.sortedWith(order) != asked.sortedWith(order) ->
                "the queue holds $songs, not the songs of $asked"

            ids.take(model.head.size) != model.head ->
                "shuffle moved the start of the queue, ${model.head}, to $ids"

            // A song that is in a list twice can come back at either of its places.
            restored != null && restored.distinct() == restored &&
                listed.distinct() == listed && restored != listed ->
                "shuffle off gave $listed, not the order from before, $restored"

            else -> null
        }
    }

    /** Takes from the player what the last event left open. */
    fun adopt() {
        model.chosen = null
        if (model.orderOpen || model.placeOpen) {
            model.ids.clear()
            model.ids += stage.queue
            model.manual.clear()
            model.manual += player.manualMarks()
            model.current = player.currentMediaItemIndex.coerceAtLeast(0)
            model.orderKnown()
            model.placeOpen = false
        }
        if (model.onBroken && !model.wants) {
            model.current = player.currentMediaItemIndex.coerceAtLeast(0)
        }
        if (model.playOpen) {
            // A player that stopped on an error has read its songs.
            val failed = player.playerError != null
            model.prepared = failed || player.playbackState != Player.STATE_IDLE
            model.wants = player.playWhenReady
            model.away =
                player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
            model.ended = player.playbackState == Player.STATE_ENDED
            model.stopped = failed
            model.playOpen = false
        }
    }

    private fun place() = random.nextInt(model.ids.size)

    /** A song of TIDAL that does not play, which has to come over the network. */
    private fun isStream(at: Int) = at != model.current && !model.ids[at].startsWith("local:") &&
        model.ids[at] != PlayerAppWorld.REFUSED

    private val playable by lazy { world.songs.filter { it.id !in PlayerAppWorld.UNPLAYABLE } }

    private fun some() = playable.random(random)

    /** A player that waits at its end, or stopped at a song that cannot play, starts at a press. */
    private fun toggle() {
        if (model.wants && !model.ended && !model.stopped) model.pause() else model.play()
    }

    private fun newList() {
        val good = playable.shuffled(random)
        val list = good.take(MIN_LIST + random.nextInt(MIN_LIST)).toMutableList()
        // A song that cannot play stands now and then between two that can.
        if (random.nextInt(BROKEN_IN) == 0) {
            val id = PlayerAppWorld.UNPLAYABLE.random(random)
            list.add(1 + random.nextInt(list.size - 1), world.song(id))
        }
        var start = random.nextInt(list.size)
        if (list[start].id in PlayerAppWorld.UNPLAYABLE) start--
        screen.play(list, start)
        model.take(list.map(Track::id), start)
        if (model.shuffle) model.chosen = list[start].id
    }

    /** A list that takes a while to build, with a step taken before the player has it. */
    private fun slowList() {
        val long = List(SLOW_SONGS) { world.songs[it % NEAR] }
        val hadNext = player.hasNextMediaItem()
        // A place of the queue that is shown, which a swipe can take out before the list is there.
        val shown = model.ids.size
        screen.play(long, 0)
        model.take(long.map(Track::id), 0)
        val kind = random.nextInt(4)
        // The button of next is there only when the queue that is shown has a next song.
        when (if (kind == 0 && !hadNext) 1 else kind) {
            0 -> screen.next().also { model.next() }

            // Before the list shows, a step on a place counts in that list.
            // With shuffle on the list is mixed, and nobody knows the song at a place of it.
            2 -> if (shown > 0 && !model.shuffle) {
                val at = random.nextInt(shown)
                screen.removeQueue(at)
                model.remove(at)
            }

            1 -> screen.togglePlay().also { model.pause() }

            else -> {
                val song = some()
                screen.queue(song)
                model.add(song.id, false)
            }
        }
    }

    /** [restarts] says whether the press starts a first song again that no song precedes. */
    private fun previousByPosition(restarts: Boolean, press: () -> Unit) {
        val position = player.currentPosition
        // Near the edge of three seconds the time of the press decides what it does.
        if (position in RESTART_EDGE) return
        press()
        val before = model.current
        if (position <= RESTART_EDGE.last) model.previous()
        if (position > RESTART_EDGE.last || (restarts && model.current == before)) model.seek()
    }

    private fun shuffleEvent(press: () -> Unit) {
        val before = stage.queue.sorted() to player.currentMediaItem?.mediaId
        press()
        stage.pass(SETTLE_MS)
        model.switchShuffle()
        check(before == stage.queue.sorted() to player.currentMediaItem?.mediaId) {
            "Shuffle changed the songs or the song that plays: $before, then ${stage.queue}"
        }
    }

    private fun songEnd() {
        val length = player.duration
        screen.seek(length - END_SEEK_MS)
        stage.pass(END_SEEK_MS * 3)
        model.songEnds()
    }

    private fun timerRunsOut() {
        screen.setSleepTimer(1)
        stage.until("the timer is set") { screen.state.value.sleepEndsAt > 0 }
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(TIMER_SECONDS))
        stage.pass(TIMER_LOOK_MS)
        model.pause()
    }

    private fun appStartsAgain() {
        stage.pass(SAVE_MS)
        world.restart()
        model.pause()
        model.ended = false
        model.stopped = false
        model.prepared = false
    }

    private fun signOut() {
        screen.signOut()
        model.drop { !it.startsWith("local:") }
        stage.until("the account is forgotten") {
            stage.queue.all { it.startsWith("local:") }
        }
    }

    private fun connectionGoesAndComes() {
        val far = model.ids.indices.filter(::isStream).random(random)
        world.tidal.gone = true
        screen.jumpTo(far)
        model.tap(far)
        stage.pass(SETTLE_MS)
        world.tidal.gone = false
        val network = stage.app.getSystemService(ConnectivityManager::class.java)
        shadowOf(network).networkCallbacks.toList()
            .forEach { it.onAvailable(ShadowNetwork.newInstance(1)) }
    }

    /** Three things at the same moment: whatever wins, the app has to agree with itself. */
    private fun atTheSameMoment() {
        val car = world.car()
        val all = listOf<() -> Unit>(
            { car.pause() },
            { car.play() },
            { car.seekToNextMediaItem() },
            { world.tapWidget(R.id.widget_play) },
            { world.pressHeadset() },
            { screen.togglePlay() },
            { screen.next() }
        )
        all.shuffled(random).take(3).forEach { it() }
        stage.pass(SETTLE_MS)
        model.open()
    }

    private fun focusGivenBack() {
        world.focus(AudioManager.AUDIOFOCUS_GAIN)
        model.away = false
    }

    private fun focusTaken(forAWhile: Boolean) {
        if (forAWhile) {
            world.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            model.away = true
        } else {
            world.focus(AudioManager.AUDIOFOCUS_LOSS)
            model.pause()
        }
    }

    private val moves = listOf(
        Move("play button", 8, { queued }) { screen.togglePlay().also { toggle() } },
        Move("car play", 4, { queued }) { world.car().play().also { model.play() } },
        Move("car pause", 4, { queued }) { world.car().pause().also { model.pause() } },
        Move("widget play", 4, { queued }) {
            world.tapWidget(R.id.widget_play).also { toggle() }
        },
        Move("headset", 3, { queued }) { world.pressHeadset().also { toggle() } },
        Move("next", 4, { queued }) { screen.next().also { model.next() } },
        Move("car next", 2, { queued }) {
            world.car().seekToNextMediaItem().also { model.next() }
        },
        Move("widget next", 2, { queued }) {
            world.tapWidget(R.id.widget_next).also { model.next() }
        },
        Move("previous", 3, { queued }) {
            // The screen decides by its own reading of the position, so the song is moved first
            // to a place where no time of the press changes the answer.
            if (!model.ended) {
                screen.seek(if (random.nextBoolean()) 0 else SEEK_MS)
                stage.pass(SETTLE_MS)
            }
            previousByPosition(false) { screen.previous() }
        },
        Move("car previous", 2, { queued }) {
            world.car().seekToPreviousMediaItem().also { model.previous() }
        },
        Move("widget previous", 2, { queued }) {
            previousByPosition(true) { world.tapWidget(R.id.widget_previous) }
        },
        Move("seek", 4, { queued }) {
            screen.seek(random.nextLong(SEEK_MS))
            model.seek()
        },
        Move("tap", 4, { queued }) {
            val at = place()
            screen.jumpTo(at).also { model.tap(at) }
        },
        Move("play next", 3, { true }) {
            val song = some()
            screen.queue(song, next = true).also { model.add(song.id, true) }
        },
        Move("add to queue", 3, { true }) {
            val song = some()
            screen.queue(song).also { model.add(song.id, false) }
        },
        Move("move", 3, { model.ids.size > 1 }) {
            val from = place()
            val to = place()
            screen.moveQueue(from, to).also { model.move(from, to) }
        },
        Move("remove", 3, { queued }) {
            val at = place()
            screen.removeQueue(at).also { model.remove(at) }
        },
        Move("shuffle", 3, { queued }) { shuffleEvent { screen.toggleShuffle() } },
        Move("car shuffle", 1, { queued }) {
            shuffleEvent { world.car().shuffleModeEnabled = !world.car().shuffleModeEnabled }
        },
        Move("repeat", 2, { queued }) {
            screen.toggleRepeat()
            model.repeat = (model.repeat + 1) % 3
        },
        Move("car repeat", 1, { queued }) {
            model.repeat = random.nextInt(3)
            world.car().repeatMode = model.repeat
        },
        Move("new list", 3, { true }) { newList() },
        Move("slow list", 1, { true }) { slowList() },
        Move("missing list", 1, { true }) {
            screen.play(listOf(Track("local:missing:1", "Gone", "")))
        },
        Move("stop", 1, { queued }) {
            screen.stopPlayback()
            model.clear()
        },
        Move("call or other app", 2, { model.sounds }) { focusTaken(forAWhile = true) },
        Move("sound given back", 6, { model.away }) { focusGivenBack() },
        Move("sound taken for good", 1, { model.sounds }) { focusTaken(forAWhile = false) },
        Move("unplugged", 1, { model.sounds }) { world.unplug().also { model.pause() } },
        Move("sleep timer", 1, { queued }) { timerRunsOut() },
        Move("song ends", 3, { model.sounds }) { songEnd() },
        Move("app starts again", 2, { queued }) { appStartsAgain() },
        Move("sign out", 1, { model.ids.any { !it.startsWith("local:") } }) { signOut() },
        Move("connection goes and comes", 1, { model.ids.indices.any(::isStream) }) {
            connectionGoesAndComes()
        },
        Move("same moment", 2, { queued }) { atTheSameMoment() }
    )

    private companion object {
        const val SETTLE_MS = 300L
        const val SAVE_MS = 1_500L
        const val SEEK_MS = 40_000L
        const val END_SEEK_MS = 300L
        const val TIMER_SECONDS = 61L
        const val TIMER_LOOK_MS = 1_200L
        const val SLOW_SONGS = 400
        const val NEAR = 6
        const val MIN_LIST = 3
        const val BROKEN_IN = 4
        val RESTART_EDGE = 2_000L..4_000L
    }
}
