package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A download is stopped at every place on its way, in every way that a device knows. Whatever the
 * place and the way, the device holds no file without its song, the library no song without its
 * file, and nothing is kept of a song that does not wait. The next run then downloads a song that
 * still waits.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadStopTableTest {
    /** How TIDAL sends the song and where its file goes. */
    private enum class Route(
        val text: String,
        val segments: Boolean,
        val picked: Boolean = false,
        val renames: Boolean = true
    ) {
        SEGMENTS("segments, music folder", true),
        ONE_FILE("one file, music folder", false),
        PICKED("segments, picked folder", true, picked = true),
        NO_RENAME("one file, picked folder that keeps names", false, true, renames = false)
    }

    private fun stage(route: Route) = DownloadStage(route.segments, route.picked, route.renames)

    /** The places of a download that nothing stops. */
    private fun places(stage: DownloadStage): List<String> {
        stage.queue()
        stage.run()
        assertTrue("The song is not saved: ${stage.places} ${stage.log()}", stage.saved)
        assertEquals("After a download that nothing stopped", emptyList<String>(), stage.wrong())
        assertTrue("Only ${stage.places.size} places: ${stage.places}", stage.places.size >= 15)
        return stage.places.toList()
    }

    /**
     * Stops the download of each route at each of its places with [stop], and gives what [then]
     * finds wrong after it.
     */
    private fun problems(
        stop: (DownloadStage) -> Unit,
        then: (DownloadStage) -> List<String>
    ): String = Route.entries.flatMap { route ->
        stage(route).use { stage ->
            val places = places(stage)
            places.indices.flatMap { number ->
                stage.clear()
                stage.queue()
                stage.run { if (it == number) stop(stage) }
                then(stage).map { "${route.text}, ${places[number]} ($number): $it" }
            }
        }
    }.joinToString("\n")

    /** The next run downloads the song when it waits. */
    private fun next(stage: DownloadStage): List<String> {
        if (!stage.waits && !stage.saved) return listOf("the song is lost")
        stage.run()
        return stage.wrong() +
            if (stage.saved) emptyList() else listOf("the next run does not save the song")
    }

    @Test fun aCancelAtAnyPlaceLeavesTheWholeSongOrNothing() = assertEquals(
        "",
        problems({ it.app.downloads.cancel(it.song.id) }) {
            it.wrong() + if (it.waits) listOf("the cancelled song waits") else emptyList()
        }
    )

    @Test fun aSignOutAtAnyPlaceLeavesTheWholeSongOrNothing() = assertEquals(
        "",
        problems(DownloadStage::signOut) {
            it.wrong() + if (it.waits) listOf("the song waits without an account") else emptyList()
        }
    )

    // Fixes: Song file left in the download folder by a stopped download
    // Fixes the kind (table): Song file left in the download folder by a stopped download
    @Test fun aStopByAndroidAtAnyPlaceLeavesASongThatTheNextRunDownloads() =
        assertEquals("", problems(DownloadStage::stopByAndroid) { it.wrong() + next(it) })

    @Test fun aStorageThatIsFullFromAnyPlaceOnLeavesNoFileWithoutItsSong() = assertEquals(
        "",
        problems(DownloadStage::fill) {
            // A note of a file that is gone can only be taken away when there is room again.
            val atOnce = it.wrongFiles()
            it.makeRoom()
            it.cleanUp()
            it.queue()
            atOnce + next(it)
        }
    )

    /**
     * Stops the whole app at each place of the download of the [route] and starts it again. Gives
     * what [check] finds wrong after the clean-up of that start. It hears whether TIDAL had sent
     * the whole song before the stop.
     */
    private fun problemsAfterTheEnd(
        route: Route,
        check: (DownloadStage, Boolean) -> List<String>
    ): String = stage(route).use { stage ->
        val places = places(stage)
        val lastRequest = places.indexOfLast { it.startsWith("a request") }
        stage.clear()
        stage.queue()
        val photos = mutableListOf<File>()
        stage.run { photos += stage.photograph("${route.name}-$it") }
        photos.flatMapIndexed { number, photo ->
            stage.startFrom(photo)
            stage.cleanUp()
            check(stage, number > lastRequest).map { "${places[number]} ($number): $it" }
        }.joinToString("\n")
    }

    // Fixes: Song file left in the download folder after the app was stopped
    // Fixes the kind (table): Song file left in the download folder after the app was stopped
    @Test fun anEndOfTheAppAtAnyPlaceLeavesNothingBehindAfterTheNextStart() {
        for (route in Route.entries) {
            val wrong = problemsAfterTheEnd(route) { stage, _ -> stage.wrong() + next(stage) }
            assertEquals(route.text, "", wrong)
        }
    }

    // Fixes: Song downloaded again after the app was stopped while saving it
    // Fixes the kind (table): Song downloaded again after the app was stopped while saving it
    @Test fun aSongThatHadArrivedAtTheEndOfTheAppIsNotSentAgain() {
        for (route in Route.entries) {
            val wrong = problemsAfterTheEnd(route) { stage, whole ->
                stage.run()
                val again = whole && stage.sent == stage.size
                if (again) listOf("TIDAL sends the whole song again") else emptyList()
            }
            assertEquals(route.text, "", wrong)
        }
    }
}
