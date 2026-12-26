package io.github.yyan115.opentune

/**
 * The rules of the long play run: songs back to back for a set time with the fake TIDAL. Each rule
 * returns the ways in which a run broke it, so that an empty list means that the run kept it. The
 * rules take what the player and the process reported, and they know nothing of Android, so the
 * unit tests run them on every check.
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
     * What the process held at [atMs] after the start of the run, in kilobytes: the objects of the
     * Java heap after a collection, the native heap, and the proportional set size of the process.
     */
    data class Reading(val atMs: Long, val javaKb: Long, val nativeKb: Long, val totalKb: Long)

    /** How much each series may grow from the start of the steady part to its end. */
    data class Limits(val javaKb: Long, val nativeKb: Long, val totalKb: Long)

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
     * The first part of the run is left out of the memory rule: the Android runtime compiles the
     * code that runs, and the first songs fill the caches of the covers, the segments and the
     * decoder. The share is a fifth of the run.
     */
    const val WARMUP_SHARE = 0.2

    /**
     * The number of readings of which the middle one is taken at the start and at the end of the
     * steady part. The middle one of five does not follow a single reading that a collection or a
     * burst of work moved.
     */
    const val WINDOW = 5

    /** The growth that the memory rule allows. See [memory] for the reasons of the numbers. */
    val LIMITS = Limits(javaKb = 5 * 1024L, nativeKb = 30 * 1024L, totalKb = 34 * 1024L)

    /**
     * The songs that ended, in the order in which they ended. Song 1 must end first, by itself,
     * after playing for its length, and the song that follows must be song 2, and so on. A song
     * that was skipped, left by a seek, played twice or left out shows in the order or in the
     * reason. A song that ended early shows in the time that it played, which is the time since
     * the song before it ended, or since the first sound for the first song. A song may play
     * longer by the silences that [MAX_SILENCE_MS] allows.
     */
    fun songs(changes: List<Change>, songMs: Long, firstSoundMs: Long): List<String> =
        changes.mapIndexedNotNull { index, change ->
            val number = index + 1
            val played = change.atMs - (changes.getOrNull(index - 1)?.atMs ?: firstSoundMs)
            val early = played < songMs - END_TOLERANCE_MS
            val late = played > songMs + MAX_SILENCE_MS + END_TOLERANCE_MS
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

    /** The silences that are longer than [MAX_SILENCE_MS]. */
    fun silences(silences: List<Silence>): List<String> =
        silences.filter { it.lengthMs > MAX_SILENCE_MS }.map {
            "The sound stopped for ${it.lengthMs} ms, from ${it.fromMs / 1000} s after the start " +
                "of the run, and the limit is $MAX_SILENCE_MS ms"
        }

    /**
     * The memory must stay steady. For each series the middle of the last [WINDOW] readings may not
     * be more than the limit above the middle of the first [WINDOW] readings after the warm-up.
     *
     * The limits are twice the growth of the clean run of 45 minutes on each Android version, the
     * larger of the two, in whole megabytes. On Android 10 the Java heap grew by 2.5 MB, the native
     * heap by 14.9 MB and the process by 17.0 MB, and on Android 16 by 2.5, 0.7 and 4.7 MB. So the
     * limits are 5 MB for the Java heap, 30 MB for the native heap and 34 MB for the process. The
     * Java heap is the most exact series after a collection, and a leak of a song in ten, with the
     * 1.9 MB of segments of one song, adds 12 MB in 60 songs. The native heap grows steadily on
     * Android 10 by about 0.2 MB a song and not on Android 16, which the large limit lets
     * through. A longer run grows by more, so the run is best kept to 70 minutes or less.
     */
    fun memory(readings: List<Reading>, limits: Limits = LIMITS): List<String> {
        if (readings.isEmpty()) return listOf("No memory reading was taken")
        val warmup = (readings.last().atMs * WARMUP_SHARE).toLong()
        val steady = readings.filter { it.atMs >= warmup }
        if (steady.size < 2 * WINDOW) {
            return listOf(
                "Only ${steady.size} readings were taken after the warm-up, and " +
                    "${2 * WINDOW} are needed for a verdict, so the run is too short"
            )
        }
        return listOf(
            Triple("The Java heap after a collection", limits.javaKb, Reading::javaKb),
            Triple("The native heap", limits.nativeKb, Reading::nativeKb),
            Triple("The memory of the process", limits.totalKb, Reading::totalKb)
        ).mapNotNull { (name, limit, series) ->
            val start = middle(steady.take(WINDOW).map(series))
            val end = middle(steady.takeLast(WINDOW).map(series))
            if (end - start <= limit) {
                null
            } else {
                "$name grew by ${(end - start) / 1024} MB, from ${start / 1024} MB to " +
                    "${end / 1024} MB, and the limit is ${limit / 1024} MB"
            }
        }
    }

    fun middle(values: List<Long>): Long = values.sorted()[values.size / 2]
}
