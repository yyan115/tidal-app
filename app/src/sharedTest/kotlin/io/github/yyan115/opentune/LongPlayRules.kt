package io.github.yyan115.opentune

/**
 * The rules that end a long play run at once: songs back to back for a set time with the fake
 * TIDAL. Each rule returns the ways in which a run broke it, so that an empty list means that the
 * run kept it. The rules take what the player reported, and they know nothing of Android, so the
 * unit tests run them on every check. The memory, the processor time, the data and the files say
 * something only after the whole run, and scripts/long_play_result.py holds them to their budgets.
 */
object LongPlayRules {
    /**
     * A change of song as the player reports it. [from] and [to] number the songs of the queue from
     * 0, [atMs] is the time of the report in milliseconds after the start of the run, and
     * [automatic] is true when the song ended by itself.
     */
    data class Change(val from: Int, val to: Int, val atMs: Long, val automatic: Boolean)

    /** A time in which the player was told to play and played no sound, from [fromMs] to [toMs]. */
    data class Silence(val fromMs: Long, val toMs: Long) {
        val lengthMs get() = toMs - fromMs
    }

    /**
     * A time in which the phone stood still, from [fromMs] to [toMs]. Nothing played and no report
     * arrived in it, so it counts neither as time of a song nor as silence of the app.
     */
    data class Stop(val fromMs: Long, val toMs: Long) {
        val lengthMs get() = toMs - fromMs
    }

    /**
     * A song counts as played to its end when it played for its length, give or take this time.
     * The time is read from the reports of a controller, which arrive within a few milliseconds of
     * the change. A second is far more than that and far less than a song that ended early.
     */
    const val END_TOLERANCE_MS = 1_000L

    /**
     * The longest time in which the player may be silent while it is told to play, after the first
     * song has started. The app loads the stream of the next song while the one before plays, and
     * the songs of the run have one format, so the player changes from one to the next without a
     * pause: 178 changes in two runs of 45 minutes, on Android 10 and on Android 16, had none. A
     * listener hears a pause of a few hundred milliseconds as a break in the music. One second is
     * far above what the changes need and below the 1.1 s that the app needs to open a new output,
     * which happens only when the format of the song changes.
     */
    const val MAX_SILENCE_MS = 1_000L

    /**
     * The songs that ended, in the order in which they ended. Song 1 must end first, by itself,
     * after playing for its length, and the song that follows must be song 2, and so on. A song
     * that was skipped, left by a seek, played twice or left out shows in the order or in the
     * reason. A song that ended early shows in the time that it played, which is the time since
     * the song before it ended, or since the first sound for the first song. A song may play
     * longer by the silences that [MAX_SILENCE_MS] allows.
     */
    fun songs(
        changes: List<Change>,
        songMs: Long,
        firstSoundMs: Long,
        stops: List<Stop> = emptyList()
    ): List<String> = changes.mapIndexedNotNull { index, change ->
        val number = index + 1
        val from = changes.getOrNull(index - 1)?.atMs ?: firstSoundMs
        val played = change.atMs - from
        val early = played + heldBack(stops, from) < songMs - END_TOLERANCE_MS
        val late = played - stoodIn(stops, from, change.atMs) >
            songMs + MAX_SILENCE_MS + END_TOLERANCE_MS
        when {
            change.from != index || change.to != index + 1 ->
                "Change $number: song $number should end and " +
                    "song ${number + 1} should start, " +
                    "but song ${change.from + 1} ended and song ${change.to + 1} started"

            !change.automatic ->
                "Song $number was left after $played ms of $songMs ms by a skip or a seek"

            early || late -> "Song $number played for $played ms, and it lasts $songMs ms"

            else -> null
        }
    }

    /** The silences that are longer than [MAX_SILENCE_MS] while the phone ran. */
    fun silences(silences: List<Silence>, stops: List<Stop> = emptyList()): List<String> =
        silences.filter {
            it.lengthMs - stoodIn(stops, it.fromMs, it.toMs) > MAX_SILENCE_MS
        }.map {
            "The sound stopped for ${it.lengthMs} ms, from ${it.fromMs / 1000} s after the start " +
                "of the run, and the limit is $MAX_SILENCE_MS ms"
        }

    /** How long the phone stood still from [fromMs] to [toMs]. */
    private fun stoodIn(stops: List<Stop>, fromMs: Long, toMs: Long) =
        stops.sumOf { (minOf(it.toMs, toMs) - maxOf(it.fromMs, fromMs)).coerceAtLeast(0) }

    /**
     * How long a stop held the report back that arrived at [atMs]. What follows such a report seems
     * shorter than it was.
     */
    private fun heldBack(stops: List<Stop>, atMs: Long) = stops
        .filter { it.toMs in atMs - END_TOLERANCE_MS..atMs + END_TOLERANCE_MS }
        .sumOf { it.lengthMs }
}
