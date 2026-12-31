package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.BrowseTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A name is found as a keyboard or a voice writes it, without its accents. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CarSearchAccentsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    /** The accent stored as a sign of its own, as some programs write it into a file. */
    private val apart = "Ro" + 0x308.toChar() + "yksopp"

    private val names = listOf(
        "beyonce" to "Beyoncé",
        "BEYONCE " to "Beyoncé",
        " sigur ros" to "Sigur Rós",
        "motorhead" to "Motörhead",
        "röyksopp" to apart,
        "mo" to "MØ",
        "кино" to "Кино"
    )

    // Fixes the kind (table): Names with accents and searches that end in a space not found on the phone
    @Test fun aSearchOfTheSongsOnThePhoneFindsEveryName() {
        names.forEachIndexed { place, (_, name) ->
            app.library.save(
                Track("local:$place", "Song $place", name, localUri = "file:///$place.flac")
            )
        }
        val tree = BrowseTree(app)
        val missed = names.filterIndexed { place, (typed, _) ->
            runBlocking { tree.search(typed) }.none { it.mediaId.endsWith("local:$place") }
        }
        assertEquals(emptyList<Pair<String, String>>(), missed)
    }
}
