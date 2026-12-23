package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.playback.manualMarks
import java.util.Collections
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Random runs of the actions of a listener against the player of the app: play, pause, skip, seek,
 * changes of the queue, shuffle, repeat, and a player that is stopped or killed and built again
 * from the saved queue. A run is made by a seeded [Random], so the same seed makes the same run.
 *
 * After every action the rules of [PlayerRules] are checked:
 * - No sound is given to the outputs while the player is paused.
 * - Only the output of the last stream plays, and only while the player plays.
 * - An output gets only the streams of its depth: 16-bit songs and 24-bit songs.
 * - The position moves back only by a seek, a skip, a change of the queue or a repeat.
 * - A paused player stays at its place.
 * - The song that plays is in the queue.
 * - The queue changes only as the action says, and a shuffle keeps every song.
 * - The saved queue equals the queue.
 * - The player has no error, and is idle only with an empty queue.
 *
 * A fault names the seed, the actions and what the outputs were told last. The environment variable
 * PLAYER_SEED runs the seeds that it lists, and PLAYER_SEEDS and PLAYER_ACTIONS make longer runs.
 * Two classes share the seeds, see [SHARES].
 */
@UnstableApi
abstract class PlayerRandomRuns(val share: Int) : PlayerBase() {
    private val seeds: Iterable<Long> =
        System.getenv("PLAYER_SEED")?.split(',')?.map(String::toLong)
            ?: (0L until (setting("PLAYER_SEEDS") ?: SEEDS))

    @Test fun everyRuleHoldsAfterEveryAction() {
        val faults = mutableListOf<String>()
        val shared = seeds.ofShare(share)
        for (seed in shared) faults += runSeed(seed)
        if (faults.isNotEmpty()) {
            throw AssertionError(
                "${faults.size} faults in ${shared.size} runs. The first ones:\n" +
                    faults.take(MAX_REPORTED).joinToString("\n")
            )
        }
    }

    /** The machine can be busy, so the time that a song takes to load must not change a run. */
    @Test fun aSeedMakesTheSameRunHoweverLongTheSongsLoad() {
        for (seed in seeds.take(SEEDS_RUN_TWICE).ofShare(share)) {
            val fast = mutableListOf<String>()
            val slow = mutableListOf<String>()
            h.loads.slowMs = 0
            val _ = runSeed(seed, fast)
            h.loads.slowMs = SLOW_MS
            val _ = runSeed(seed, slow)
            assertEquals("Seed $seed", fast.joinToString("\n"), slow.joinToString("\n"))
        }
    }

    /** The faults of the run of this seed. [seen] gets what the player showed after each action. */
    private fun runSeed(seed: Long, seen: MutableList<String> = mutableListOf()): List<String> {
        val random = Random(seed)
        h.kill()
        h.preferences.edit().clear().commit()
        h.build()
        val run = run("seed $seed")
        val start = h.clock.elapsedRealtime()
        seen += run.run(newQueue(random)).line(start)
        repeat((setting("PLAYER_ACTIONS") ?: ACTIONS).toInt()) {
            seen += run.run(nextStep(random)).line(start)
            // A run goes on after its first fault only to find the next one at the same place.
            if (run.faults.isNotEmpty()) return run.faults.take(1)
        }
        return run.faults
    }

    /** What a run that is repeated must show again, with the time since [start]. */
    private fun Seen.line(start: Long) = "${at - start} ms: state $state, playing $isPlaying, " +
        "$mediaId at $positionMs ms, place $index of $queue, bytes $floatBytes and $integerBytes"

    private fun newQueue(random: Random): Step {
        val count = 1 + random.nextInt(h.songs.tracks.size)
        val numbers = h.songs.tracks.indices.toMutableList().also {
            Collections.shuffle(it, random)
        }.take(count)
        return step("queue of $numbers", Effect.MOVES, numbers.map { song(it).id }) {
            setQueue(numbers.map { songs.tracks[it] })
        }
    }

    private fun nextStep(random: Random): Step {
        val queue = ids()
        if (queue.isEmpty()) return newQueue(random)
        val current = h.player.currentMediaItemIndex
        return when (random.nextInt(100)) {
            in 0..13 -> play()

            in 14..22 -> pause()

            in 23..42 -> playFor(200L + random.nextInt(3_000))

            in 43..50 -> next()

            in 51..56 -> previous()

            in 57..66 -> seek(random.nextInt(4_500).toLong())

            in 67..70 -> {
                val to = random.nextInt(queue.size)
                step("jump to place $to", Effect.MOVES) { player.seekTo(to, 0) }
            }

            in 71..76 -> {
                val number = random.nextInt(h.songs.tracks.size)
                val next = random.nextBoolean()
                val expected = queue.toMutableList().also {
                    it.add(
                        QueueOrder.insertIndex(h.player.manualMarks(), current, next),
                        song(number).id
                    )
                }
                step(
                    "${if (next) "play next" else "add last"} song $number",
                    Effect.NONE,
                    expected
                ) { add(song(number), next) }
            }

            in 77..80 -> {
                val at = random.nextInt(queue.size)
                step(
                    "remove place $at",
                    Effect.MOVES,
                    queue.toMutableList().also { it.removeAt(at) }
                ) { player.removeMediaItem(at) }
            }

            in 81..83 -> {
                val from = random.nextInt(queue.size)
                val to = random.nextInt(queue.size)
                step(
                    "move place $from to $to",
                    Effect.MOVES,
                    queue.toMutableList().also { it.add(to, it.removeAt(from)) }
                ) { player.moveMediaItem(from, to) }
            }

            in 84..85 -> newQueue(random)

            in 86..88 -> shuffle(!h.player.shuffleModeEnabled)

            in 89..91 -> repeat(random.nextInt(3))

            in 92..94 -> step("stop and build again", Effect.REBUILD) {
                stop()
                val _ = restore()
            }

            else -> step("kill and build again", Effect.REBUILD) {
                kill()
                val _ = restore()
            }
        }
    }

    private companion object {
        /** The seeds of the runs. They are fixed, so that a run can be repeated. */
        const val SEEDS = 120L
        const val ACTIONS = 40L
        const val MAX_REPORTED = 12

        /** The first seeds run a second time, with songs that take [SLOW_MS] each to load. */
        const val SEEDS_RUN_TWICE = 4
        const val SLOW_MS = 3L

        fun setting(name: String) = System.getenv(name)?.toLongOrNull()
    }
}

/** The first share of the seeds. */
@UnstableApi
class PlayerRandomRunsTest : PlayerRandomRuns(0)

/** The second share of the seeds. */
@UnstableApi
class PlayerRandomRunsSecondTest : PlayerRandomRuns(1)
