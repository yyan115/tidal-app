package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules for the tests that run on a device. */
class DeviceTestRulesTest {
    private val tests = File(
        "src/androidTest/kotlin/io/github/yyan115/opentune"
    ).walkTopDown().filter { it.extension == "kt" }.toList()

    /**
     * A call that puts a song or a playlist into the library of the app, also one that is handed
     * over as a reference, as in `songs.forEach(app.library::save)`.
     */
    private val adds = Regex(
        """library(\.|::)(save|saveAll|played|setFavorite|recordPlay|addToPlaylist|createPlaylist|importPlays)\b|importer\.import|addDeviceFolder|folders\.(add|scan)|(model|vm)\.(import|addToPlaylist|createPlaylist|toggleFavorite)\("""
    )

    @Test fun aCallAndAReferenceBothCountAsAnAddition() {
        assertTrue(adds.containsMatchIn("app.library.save(track)"))
        assertTrue(adds.containsMatchIn("tracks.forEach(app.library::save)"))
        assertTrue("A read is no addition", !adds.containsMatchIn("app.library.savedTracks()"))
    }

    @Test fun aDeviceTestThatAddsToTheLibraryTakesItOutAgain() {
        assertTrue("The device tests are not found from ${File(".").absolutePath}", tests.size > 20)
        val leaving = tests.filter { file ->
            file.readText().let {
                adds.containsMatchIn(SourceText.squeeze(it)) && "LibraryCleanup()" !in it
            }
        }.map { it.name }
        assertEquals(
            "These tests add to the library without the LibraryCleanup rule",
            emptyList<String>(),
            leaving
        )
    }
}
