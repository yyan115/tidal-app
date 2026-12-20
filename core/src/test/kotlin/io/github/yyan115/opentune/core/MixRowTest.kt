package io.github.yyan115.opentune.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** The mixes of TIDAL, in the shape that TIDAL sends them in a row of the For You page. */
class MixRowTest {
    private fun mix(id: String, title: String, subtitle: String) =
        """{"id":"$id","title":"$title","subTitle":"$subtitle","shortSubtitle":"Created by TIDAL",
        "mixType":"DAILY_MIX","images":{"MEDIUM":{"url":"https://resources.tidal.com/images/$id/640x640.jpg"}}}"""

    private val page =
        JSONObject(
            """{"title":"For you","rows":[{"modules":[{"id":"m","type":"MIX_LIST","title":"Custom mixes",
        "pagedList":{"dataApiPath":"pages/data/mixes","limit":6,"offset":0,"totalNumberOfItems":8,"items":[
        ${(1..6).joinToString(",") {
                mix("mix$it", "My Mix $it", "Artist $it, Artist ${it + 10} and more")
            }}]}}]}]}"""
        )

    @Test fun aMixShowsItsArtistsAndNotTheShortSubtitleThatEveryMixShares() {
        val row = PageCodec.parse(page).modules.single() as CarouselModule
        assertEquals(CarouselLayout.MIXES, row.layout)
        assertEquals("Artist 1, Artist 11 and more", row.items.first().subtitle)
    }

    @Test fun aRowOfMixesKnowsThatTidalHasMoreThanItSent() {
        val row = PageCodec.parse(page).modules.single() as CarouselModule
        assertEquals(6, row.items.size)
        assertEquals(8, row.total)
        assertEquals("pages/data/mixes", row.dataPath)
    }

    @Test fun aMixWithoutASubtitleKeepsTheShortOne() {
        val release = JsonCodec.release(
            JSONObject("""{"id":"x","title":"Mix","shortSubtitle":"Created by TIDAL"}"""),
            ReleaseType.MIX
        )
        assertEquals("Created by TIDAL", release.subtitle)
    }
}
