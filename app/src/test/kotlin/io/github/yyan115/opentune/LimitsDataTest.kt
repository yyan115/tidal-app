package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.data.BulkDownload
import io.github.yyan115.opentune.data.CutFileRecord
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.FolderScanner
import io.github.yyan115.opentune.data.RefreshPace
import io.github.yyan115.opentune.data.RepeatWindow
import io.github.yyan115.opentune.data.TreeEntry
import io.github.yyan115.opentune.data.TreeReader
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The limits of the stored data and the rules around it: sizes, counts and times, each tested with
 * nothing, one, the limit itself and one above it.
 */
@UnstableApi
class LimitsDataTest {
    @get:Rule val folder = TemporaryFolder()

    // The window of the avoid-repeats setting

    @Test fun aWindowHasOneMinuteToThreeHundredSixtyFiveDays() {
        val most = RepeatWindow.MAX_MINUTES
        assertEquals(365 * 24 * 60, most)
        val windows = listOf(
            Triple(0, 0, 0) to null, Triple(0, 0, 1) to 1, Triple(0, 1, 0) to 60,
            Triple(1, 0, 0) to 1_440, Triple(365, 0, 0) to most, Triple(364, 23, 60) to most,
            Triple(365, 0, 1) to null, Triple(0, 0, most) to most, Triple(0, 0, most + 1) to null,
            Triple(-1, 0, 5) to null, Triple(0, -1, 5) to null, Triple(0, 0, -1) to null,
            Triple(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE) to null
        )
        for ((parts, total) in windows) {
            val (days, hours, minutes) = parts
            assertEquals(
                "$days d $hours h $minutes min",
                total,
                RepeatWindow.minutes(days, hours, minutes)
            )
        }
    }

    @Test fun everyWindowComesBackFromItsPartsAsTheSameNumberOfMinutes() {
        for (total in 1..RepeatWindow.MAX_MINUTES) {
            val parts = RepeatWindow.parts(total)
            assertTrue("$total", parts.hours in 0..23 && parts.minutes in 0..59)
            assertEquals(total, RepeatWindow.minutes(parts.days, parts.hours, parts.minutes))
        }
        assertEquals(RepeatWindow.Parts(0, 0, 0), RepeatWindow.parts(0))
        assertEquals(RepeatWindow.Parts(365, 0, 0), RepeatWindow.parts(RepeatWindow.MAX_MINUTES))
    }

    @Test fun aWindowInHoursFromAnEarlierVersionIsHeldAtThreeHundredSixtyFiveDays() {
        val hours = mapOf(
            Int.MIN_VALUE to 0,
            -1 to 0,
            0 to 0,
            1 to 60,
            8_760 to RepeatWindow.MAX_MINUTES,
            8_761 to RepeatWindow.MAX_MINUTES,
            Int.MAX_VALUE to RepeatWindow.MAX_MINUTES
        )
        for ((count, minutes) in hours) {
            assertEquals(
                "$count",
                minutes,
                RepeatWindow.fromHours(count)
            )
        }
    }

    @Test fun everyPresetIsOffOrAWindowThatIsAllowed() {
        assertEquals(listOf(0, 60, 360, 1_440, 10_080), RepeatWindow.presets)
        for (minutes in RepeatWindow.presets) {
            assertTrue("$minutes", minutes == 0 || minutes in 1..RepeatWindow.MAX_MINUTES)
        }
    }

    // The pace of a list that is read again

    @Test fun aReadingWaitsNineTimesAsLongAsItTookButNoMoreThanFiveSeconds() {
        val waits = mapOf(
            -1L to 0L,
            0L to 0L,
            1L to 9L,
            100L to 900L,
            555L to 4_995L,
            556L to 5_000L,
            1_000L to 5_000L,
            3_600_000L to 5_000L
        )
        for ((took, wait) in waits) assertEquals("$took ms", wait, RefreshPace.waitAfter(took))
    }

    @Test fun changesAreGatheredForTwoHundredMillisecondsBeforeAReading() = runBlocking {
        assertEquals(200L, RefreshPace.GATHER_MS)
        var clock = 0L
        val waits = mutableListOf<Long>()
        RefreshPace.follow(flowOf(1), now = { clock }, wait = { waits += it }) { clock += 100 }
        assertEquals(listOf(200L, 900L), waits)
    }

    // The record of cut files

    @Test fun theRecordOfCutFilesKeepsTheLatestHundred() {
        for (count in listOf(0, 1, 99, 100, 101, 150)) {
            val record = CutFileRecord(folder.newFile("cut-$count.txt"))
            repeat(count) { record.add(CutFileRecord.Entry("tree", "name-$it")) }
            val kept = record.entries().map { it.name }
            assertEquals("$count added", minOf(count, 100), kept.size)
            if (count > 0) assertEquals("name-${count - 1}", kept.last())
            if (count > 100) assertEquals("name-${count - 100}", kept.first())
        }
    }

    @Test fun aLineOfTheRecordHasTwoPartsOrFiveAndAnyOtherIsPassedOver() {
        val file = folder.newFile("parts-of-a-line.txt")
        val parts = listOf("tree", "name", "Song.flac", "4000", "77", "more")
        file.writeText((1..6).joinToString("") { parts.take(it).joinToString("\t") + "\n" })
        val cut = CutFileRecord.Entry("tree", "name")
        val whole = CutFileRecord.Whole("Song.flac", 4_000, 77)
        assertEquals(listOf(cut, cut.copy(whole = whole)), CutFileRecord(file).entries())
    }

    // The question before a long download

    @Test fun aDownloadOfMoreThanTenSongsAsksFirst() {
        for (count in edges(10) + 9) {
            assertEquals("$count", count > 10, BulkDownload.needsConfirmation(count))
        }
    }

    // The tries of a download

    @Test fun aSongHasFiveTriesWithAWaitOfTenSecondsMoreAfterEach() {
        assertEquals(5, DownloadRetry.TRIES)
        assertEquals(10L, DownloadRetry.WAIT_SECONDS)
        val id = "limits-song"
        DownloadRetry.forget(id)
        val waits = (1..7).map { DownloadRetry.waitForAnother(id, random = HalfRandom) }
        assertEquals(listOf(10_000L, 20_000L, 30_000L, 40_000L, null, null, null), waits)
        DownloadRetry.forget(id)
        assertEquals(10_000L, DownloadRetry.waitForAnother(id, random = HalfRandom))
        DownloadRetry.forget(id)
    }

    @Test fun aFailureOfTheServicePassesForRequestTimeoutRateLimitAndFromFiveHundred() {
        val statuses = listOf(0, 1, 407, 408, 409, 428, 429, 430, 499, 500, 501, 599, 600)
        for (status in statuses) {
            val passes = status == 408 || status == 429 || status >= 500
            assertEquals("$status", passes, DownloadRetry.passes(ServiceException(status, "x")))
        }
    }

    // The scan of a folder

    private val directory = "vnd.android.document/directory"

    private fun chain(levels: Int) = TreeReader { id ->
        val level = id.removePrefix("d").toInt()
        buildList {
            add(TreeEntry("f$level", "song$level.flac", "audio/flac", false))
            if (level < levels) add(TreeEntry("d${level + 1}", "dir${level + 1}", directory, true))
        }
    }

    @Test fun aScanReadsFolders24LevelsBelowTheRoot() {
        for (levels in edges(24)) {
            val found = FolderScanner(chain(levels)).audioFiles("d0").count()
            assertEquals("$levels levels", minOf(levels, 24) + 1, found)
        }
    }

    @Test fun aScanFindsTwoHundredThousandFilesAtMost() {
        val all = List(200_001) { TreeEntry("f$it", "s$it.flac", "audio/flac", false) }
        for (count in edges(200_000)) {
            val scanner = FolderScanner(TreeReader { all.take(count) })
            assertEquals("$count files", minOf(count, 200_000), scanner.audioFiles("root").count())
        }
    }

    // The log

    private fun logOf(limit: Int, name: String): Pair<DebugLog, File> {
        val file = folder.root.resolve("$name/events.log")
        var time = 1_796_700_000_000L
        return DebugLog(file, limit) { time++ } to file
    }

    @Test fun theLogKeepsNothingAtASizeOfZeroAndNeverMoreThanATenthAboveItsLimit() {
        for (limit in listOf(0, 1, 100, 101, 1_000)) {
            val (log, file) = logOf(limit, "limit-$limit")
            repeat(60) { log.add(DebugLog.Category.APP, "Line $it") }
            val kept = log.entries()
            assertTrue("$limit: ${file.length()} bytes", file.length() <= limit + limit / 10)
            if (limit < 100) {
                assertEquals("$limit", emptyList<DebugLog.Entry>(), kept)
            } else {
                assertEquals("$limit", "Line 59", kept.last().text)
            }
        }
    }

    @Test fun aLineOfTheLogNeedsThreePartsAndHasASongFromFive() {
        val file = folder.root.resolve("parts/events.log").also { it.parentFile!!.mkdirs() }
        file.writeText(
            "APP\t1\tthree\nAPP\t2\n\nAPP\nAPP\t3\tfour\tid\n" +
                "APP\t4\tfive\tid\tname\nAPP\t5\tsix\tid\tname\textra\n"
        )
        val entries = DebugLog(file).entries()
        assertEquals(listOf("three", "four", "five", "six"), entries.map { it.text })
        assertEquals(
            listOf(null, null, DebugLog.Song("id", "name"), DebugLog.Song("id", "name")),
            entries.map { it.song }
        )
    }

    private fun chained(length: Int): Throwable =
        (1 until length).fold(RuntimeException(null as String?)) { inner, _ ->
            RuntimeException(null as String?, inner)
        }

    @Test fun aFailureIsDescribedThroughItsFirstFourCauses() {
        for (length in listOf(1, 2, 4, 5)) {
            val text = DebugLog.describe(chained(length), messages = false)
            val classes = Regex(
                "java.lang.RuntimeException"
            ).findAll(text.substringBefore(" at ")).count()
            assertEquals("$length causes", minOf(length, 4), classes)
        }
    }

    @Test fun aFailureIsDescribedThroughItsFirstSixFrames() {
        for (frames in edges(6)) {
            val error = RuntimeException(null as String?)
            error.stackTrace = Array(frames) { StackTraceElement("C", "m$it", "F.kt", it + 1) }
            val text = DebugLog.describe(error, messages = false)
            assertEquals(
                "$frames frames",
                minOf(frames, 6),
                Regex(" at C\\.").findAll(" $text").count()
            )
        }
    }
}
