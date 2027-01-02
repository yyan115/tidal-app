package io.github.yyan115.opentune

/**
 * What another app learns about the player of [app]: the song that Android shows, and the sound
 * that reaches the mixer of Android. The stand-in of scripts/watch_standin asks Android for both,
 * as the app of a watch and an app that records the screen do.
 */
class Ears(private val app: AppFromOutside) {
    /**
     * A tenth of a second: the tones of the song and of its part, 0 for none, their loudness, and
     * the one of the whole phone at its speaker in hundredths of a decibel below the loudest.
     */
    data class Heard(val song: Int, val part: Int, val loudness: Int, val speaker: Int)

    @IgnorableReturnValue
    fun standIn(command: String): String = app.shell(
        "am broadcast --receiver-foreground --include-stopped-packages -a $STAND_IN.COMMAND " +
            "-p $STAND_IN --es command $command --es app ${app.name}"
    ).substringAfter("data=\"", "no answer").substringBeforeLast("\"")

    /** Lets the stand-in listen until the emulator ends. */
    fun open() {
        if (standIn("listen") == LISTENS) return
        app.shell("am start -W -n $STAND_IN/.Ears")
        app.waitUntil("The stand-in listens to the sound") { standIn("listen") == LISTENS }
    }

    /** The newest [tenths] of a second, or fewer when it has not heard as much. */
    fun heard(tenths: Int): List<Heard> {
        val answer = standIn("heard").split(' ')
        check(answer.first() == LISTENS) { "The stand-in does not listen: $answer" }
        return answer.last().split(',').filter { it.isNotEmpty() }.takeLast(tenths).map {
            val (song, part, loudness, speaker) = it.split(':').map(String::toInt)
            Heard(song, part, loudness, speaker)
        }
    }

    /** Waits until one second of the sound is the tone [tone] alone, and gives the part. */
    @IgnorableReturnValue
    fun waitForTone(tone: Int, parts: IntRange = 0 until ToneSongs.PARTS): Int {
        var last = emptyList<Heard>()
        app.waitUntil({ "The sound of $tone Hz in the parts $parts, and not $last" }) {
            last = heard(SECOND)
            last.size == SECOND && last.all {
                it.song == tone && ToneSongs.part(it.part) in parts && it.speaker > SPEAKER_QUIET
            }
        }
        return ToneSongs.part(last.last().part)
    }

    /** Waits until [song] is heard in one of [parts] and is the one that Android shows. */
    @IgnorableReturnValue
    fun waitForSong(song: Int, parts: IntRange = 0 until ToneSongs.PARTS): Int {
        val part = waitForTone(ToneSongs.tone(song), parts)
        app.waitUntil("Android shows Song $song as the one that plays") {
            standIn("state") == "${app.name}|playing|Song $song"
        }
        return part
    }

    /** Waits until nothing was heard for a second. */
    fun waitForSilence() {
        app.waitUntil("Silence") {
            heard(SECOND).let { all -> all.size == SECOND && all.all { it.loudness < QUIET } }
        }
    }

    companion object {
        const val STAND_IN = "io.github.yyan115.opentune.standin"
        private const val LISTENS = "listening"
        private const val SECOND = 10
        private const val QUIET = 300

        /** The songs are at -4 decibels, and the mixer can turn them down a little. */
        private const val SPEAKER_QUIET = -4_000
    }
}
