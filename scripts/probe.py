import pathlib
import sys

path = pathlib.Path("app/src/test/kotlin/io/github/yyan115/opentune/PlaybackLogTest.kt")
text = path.read_text()
if sys.argv[1] == "without":
    lines = text.splitlines(keepends=True)
    at = next(i for i, line in enumerate(lines) if "override fun hasPendingReleases() = false" in line)
    del lines[at - 2:at + 2]
    text = "".join(lines)
mark = "    // Fixes: Debug log saying that sound starts while the output is refused\n"
assert text.count(mark) == 1
text = text.replace(mark, """    @Test fun probeOutputsOfEarlierTests() {
        val android = AudioTrackAudioOutputProvider.Builder(context).build()
        val config = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(androidx.media3.common.C.ENCODING_PCM_16BIT).setSampleRate(48_000)
            .setChannelMask(12).setBufferSize(19_200).build()
        val failed = mutableMapOf<String, Int>()
        var pending = 0
        var most = 0L
        repeat(300) {
            for (output in List(3) { android.getAudioOutput(config) }) output.release()
            if (android.hasPendingReleases()) pending++
            val start = System.nanoTime()
            val result = runCatching {
                said(Answer.REFUSES_TWICE) {
                    playFor(500)
                    pauseAll()
                }.map { line -> line.substringBefore(" at ") }.toString()
            }.getOrElse { error -> error.toString().take(120) }
            most = maxOf(most, (System.nanoTime() - start) / 1_000_000)
            failed[result] = (failed[result] ?: 0) + 1
        }
        println("PROBE ${System.getenv("PROBE_NAME")} pending $pending most $most ms " + failed)
    }

""" + mark)
path.write_text(text)
