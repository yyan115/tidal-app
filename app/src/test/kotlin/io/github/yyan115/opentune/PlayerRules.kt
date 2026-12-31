package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.playback.manualMarks

/** What the tests saw of the player after one action. */
@UnstableApi
class Seen(h: PlayerHarness) {
    val queue = h.ids()
    val manual = h.player.manualMarks()
    val index = h.player.currentMediaItemIndex
    val mediaId: String? = h.player.currentMediaItem?.mediaId

    /**
     * The mark that the player gives to the entry of the queue that plays. It stays when the queue
     * gets another order, and a song that is in the queue twice has two of them.
     */
    val entry: Any? = h.player.currentTimeline.let {
        if (it.isEmpty) null else it.getWindow(index, Timeline.Window()).uid
    }
    val positionMs = h.player.currentPosition
    val playWhenReady = h.player.playWhenReady
    val isPlaying = h.player.isPlaying
    val suppression = h.player.playbackSuppressionReason
    val at = h.clock.elapsedRealtime()
    val state = h.player.playbackState
    val repeat = h.player.repeatMode
    val shuffle = h.player.shuffleModeEnabled
    val floatTold = h.float.toldToPlay
    val integerTold = h.integer.toldToPlay
    val floatBytes = h.float.soundedBytes
    val integerBytes = h.integer.soundedBytes
    val floatEncodings = h.float.encodings.toList()
    val integerEncodings = h.integer.encodings.toList()
    val floatLast = h.float.configuredAt > h.integer.configuredAt
    val errors = h.errors.toList()
    val outputFaults = h.float.faults + h.integer.faults
}

/** What an action does to the place of the player. */
enum class Effect {
    /** Only the clock moves the position. */
    NONE,

    /** The action moves the position, the song or the queue. */
    MOVES,

    /** The action turns shuffle on or off, which reorders the songs. */
    SHUFFLE,

    /** The action stops the player and builds a new one from the saved queue. */
    REBUILD
}

/**
 * One action of a run: a name for the report, what it does to the place of the player, the queue
 * that it must leave (null when the action reorders it by chance), and the action itself.
 */
@UnstableApi
class Step(
    val label: String,
    val effect: Effect,
    val expectedQueue: List<String>?,
    val action: PlayerHarness.() -> Unit
)

/**
 * The rules that hold after every action, for every queue and every order of actions. Each rule
 * gives the text of the fault, or null when it holds. [before] is what the tests saw after the
 * action before, or null at the start and after the player was built again.
 */
@UnstableApi
class PlayerRules(private val h: PlayerHarness) {
    class Rule(val name: String, val check: (Seen?, Seen, Step) -> String?)

    val rules = listOf(
        Rule("No sound is given to the outputs while the player is paused") { before, a, _ ->
            val grew = before != null && (
                before.floatBytes != a.floatBytes || before.integerBytes != a.integerBytes
                )
            when {
                a.playWhenReady -> null

                a.floatTold || a.integerTold ->
                    "an output was told to play while the player is paused"

                before != null && !before.playWhenReady && grew ->
                    "audio sounded while the player was paused"

                else -> null
            }
        },
        Rule("Only the output of the last stream plays, and only while the player plays") {
                _,
                a,
                _
            ->
            val playing = a.isPlaying
            val told = listOf(a.floatTold, a.integerTold).count { it }
            when {
                !playing && told > 0 ->
                    "an output was told to play in state ${a.state}, suppression ${a.suppression}"

                playing && told != 1 -> "$told outputs were told to play, state ${a.state}"

                playing && a.floatTold != a.floatLast ->
                    "the ${if (a.floatTold) "float" else "integer"} output plays, not the last one"

                else -> null
            }
        },
        Rule("An output gets only the streams of its depth") { _, a, _ ->
            when {
                a.integerEncodings.any { it != C.ENCODING_PCM_16BIT } ->
                    "the integer output got ${a.integerEncodings}"

                a.floatEncodings.any { it == C.ENCODING_PCM_16BIT } ->
                    "the float output got a stream of 16 bits"

                else -> null
            }
        },
        Rule("The position moves back only by a seek, a skip, a change of the queue or a repeat") {
                before,
                a,
                step
            ->
            val repeating = before?.repeat != Player.REPEAT_MODE_OFF ||
                a.repeat != Player.REPEAT_MODE_OFF
            if (before != null && step.effect != Effect.MOVES && !repeating &&
                a.entry == before.entry && a.positionMs < before.positionMs
            ) {
                "the position went from ${before.positionMs} to ${a.positionMs} ms in ${a.mediaId}"
            } else {
                null
            }
        },
        Rule("A paused player stays at its place") { before, a, step ->
            if (before != null && !before.playWhenReady && !a.playWhenReady &&
                step.effect in listOf(Effect.NONE, Effect.SHUFFLE) && before.index == a.index &&
                before.positionMs != a.positionMs && before.state == a.state
            ) {
                "the position went from ${before.positionMs} to ${a.positionMs} ms while paused"
            } else {
                null
            }
        },
        Rule("The song that plays is in the queue") { _, a, _ ->
            when {
                a.queue.isEmpty() && a.mediaId != null -> "${a.mediaId} plays from no queue"

                a.queue.isEmpty() -> null

                a.index !in a.queue.indices ->
                    "the place ${a.index} is outside the queue of ${a.queue.size}"

                a.queue[a.index] != a.mediaId ->
                    "the song ${a.mediaId} is not at place ${a.index} of the queue"

                else -> null
            }
        },
        Rule("The queue changes only as the action says, and a shuffle keeps every song") {
                before,
                a,
                step
            ->
            val expected = step.expectedQueue
            when {
                expected != null && a.queue != expected -> "the queue is ${a.queue}, not $expected"

                expected == null && before != null && (
                    a.queue.sorted() != before.queue.sorted() ||
                        (a.mediaId != before.mediaId && !endsDuring(before, a))
                    ) ->
                    "a shuffle changed the songs or the song that plays: ${before.queue} at " +
                        "${before.index}, then ${a.queue} at ${a.index}"

                expected == null && before != null && a.shuffle &&
                    a.queue.take(before.index + 1) != before.queue.take(before.index + 1) ->
                    "turning shuffle on moved the songs up to the current one"

                else -> null
            }
        },
        Rule("The saved queue equals the queue") { _, a, _ ->
            h.save()
            val saved = h.saved()
            when {
                a.queue.isEmpty() && saved != null -> "an empty queue was saved with songs"

                a.queue.isEmpty() -> null

                saved == null -> "a queue of ${a.queue.size} songs was not saved"

                saved.tracks.map { it.id } != a.queue ->
                    "the saved songs ${saved.tracks.map { it.id }} are not the queue ${a.queue}"

                saved.manual != a.manual -> "the saved marks ${saved.manual} are not ${a.manual}"

                saved.index != a.index -> "the saved place ${saved.index} is not ${a.index}"

                // A queue that has played to its end starts its last song again.
                saved.positionMs != if (a.state == Player.STATE_ENDED) 0 else a.positionMs ->
                    "the saved position ${saved.positionMs} is not that of ${a.positionMs}"

                saved.shuffle != a.shuffle || saved.repeat != a.repeat ->
                    "shuffle ${saved.shuffle} and repeat ${saved.repeat} were saved, not ${a.shuffle} and ${a.repeat}"

                else -> null
            }
        },
        Rule("The outputs are used as the player must use them") { _, a, _ ->
            a.outputFaults.firstOrNull()
        },
        Rule("The player has no error, and is idle only with an empty queue") { _, a, _ ->
            when {
                a.errors.isNotEmpty() -> "player error: ${a.errors.first()}"

                a.queue.isNotEmpty() && a.state == Player.STATE_IDLE -> "idle with a queue"

                a.queue.isEmpty() && a.state in listOf(
                    Player.STATE_READY,
                    Player.STATE_BUFFERING
                ) -> "state ${a.state} with an empty queue"

                else -> null
            }
        }
    )

    /**
     * Whether the song that played before [before] ended in the time that [after] took. A change of
     * the queue in the last block of a song leaves nothing of it to play, so the song ends then.
     */
    private fun endsDuring(before: Seen, after: Seen) =
        before.positionMs + (after.at - before.at) >=
            Songs.SECONDS_OF_A_SONG * 1_000 - Songs.BLOCK_MS

    /** The faults after [step], one text for each rule that fails. */
    fun check(before: Seen?, after: Seen, step: Step): List<String> = rules.mapNotNull { rule ->
        rule.check(before, after, step)?.let { "${rule.name}: $it" }
    }
}

/**
 * A run of actions. Every action is followed by the rules, and a fault ends the run with the
 * actions so far, so that the run can be repeated.
 */
@UnstableApi
class PlayerRun(
    private val h: PlayerHarness,
    private val rules: PlayerRules,
    private val title: String
) {
    private val actions = mutableListOf<String>()
    private var before: Seen? = null

    /** The faults found so far, with the actions that led to them. */
    val faults = mutableListOf<String>()

    /** What the player showed after the last action. */
    var last: Seen? = null
        private set

    /**
     * Runs [step], lets the player settle, and checks every rule. The harness throws when the
     * player does not settle, and the test tools of Media3 throw an error of the player. Neither
     * knows the run, so a failure of that kind gets the run and its actions here, like a fault.
     */
    @IgnorableReturnValue
    fun run(step: Step): Seen {
        actions += step.label
        try {
            step.action(h)
            h.settle()
        } catch (e: Exception) {
            throw AssertionError(fault("the action threw ${causes(e)}"), e)
        }
        val after = Seen(h)
        last = after
        // A new player has nothing of the one before to compare with.
        rules.check(if (step.effect == Effect.REBUILD) null else before, after, step).forEach {
            faults += fault(it)
        }
        before = after
        return after
    }

    /** [what] with the run, its actions so far and what the outputs were told. */
    private fun fault(what: String) = "$title after ${actions.joinToString(" > ")}\n    $what\n" +
        "    float output: ${h.float.events.joinToString("; ")}\n" +
        "    integer output: ${h.integer.events.joinToString("; ")}"

    /** [e] and every cause of it, each with its message. */
    private fun causes(e: Throwable) = e.causes.joinToString(", caused by ")

    fun assertNoFaults() {
        if (faults.isNotEmpty()) throw AssertionError(faults.first())
    }
}
