package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pages of TIDAL, and the lists that their modules name, against answers that the real service
 * sent (see RecordedAnswers.kt). The pages of the home, the artist and the album are in
 * LiveShapesTest.
 */
class RecordedPagesTest {
    private fun page(
        name: String,
        path: String,
        query: Map<String, String> = emptyMap()
    ): PageData {
        val recorded = Recorded.read(name)
        val replay = Replay(recorded)
        val result = runBlocking { replay.client.page(path, query) }
        replay.assertSent(recorded)
        return result
    }

    private fun items(name: String): Pair<Recorded, org.json.JSONObject> {
        val recorded = Recorded.read(name)
        val replay = Replay(recorded)
        val result = runBlocking { replay.client.moduleItems(recorded.address(), 0, 50) }
        replay.assertSent(recorded)
        return recorded to result
    }

    @Test fun theExplorePageHasLinksThatOpenOtherPagesInOneCloudForEachKind() {
        val modules = page("page-explore", "pages/explore").modules.filterIsInstance<LinksModule>()
        assertEquals(
            listOf("Genres", "Moods & Activities", "Decades", ""),
            modules.map {
                it.title
            }
        )
        assertEquals(listOf(true, true, true, false), modules.map { it.cloud })
        assertTrue(modules.all { module -> module.links.all { it.title.isNotBlank() } })
        assertTrue(modules.all { module -> module.links.all { it.path.startsWith("pages/") } })
    }

    @Test fun theForYouPageHasRowsOfMixesAndOneOfAlbumsThatNamesWhatWasPlayed() {
        val modules = page(
            "page-for-you",
            "pages/for_you"
        ).modules.filterIsInstance<CarouselModule>()
        assertEquals(
            listOf(
                CarouselLayout.MIXES,
                CarouselLayout.MIXES,
                CarouselLayout.MIXES,
                CarouselLayout.ALBUMS
            ),
            modules.map { it.layout }
        )
        assertEquals(listOf(3, 4, 5, 6), modules.map { it.total })
        assertEquals("Radio stations for you", modules[2].title)
        assertTrue(modules.all { it.dataPath!!.startsWith("pages/data/") })
        assertTrue(modules[0].items.all { it.type == ReleaseType.MIX && it.id.isNotBlank() })
        assertTrue(modules[3].items.all { it.type == ReleaseType.ALBUM && it.artwork != null })
        assertTrue(modules[3].dataPath!!.contains("?albumId="))
    }

    @Test fun theMixesOfTheListenerAreOneRowOfMixes() {
        val modules = page("page-my-mixes", "pages/my_collection_my_mixes").modules
        val mixes = modules.single() as CarouselModule
        assertEquals(CarouselLayout.MIXES, mixes.layout)
        assertEquals(3, mixes.total)
        assertTrue(mixes.items.all { it.type == ReleaseType.MIX && it.artwork != null })
    }

    @Test fun aMixPageHasItsHeaderAndItsSongsWithTheirTotal() {
        val data = page("page-mix", "pages/mix", mapOf("mixId" to "000677013868a58ee74f90daf2dfd6"))
        val header = data.modules.filterIsInstance<MixHeader>().single()
        assertEquals("000677013868a58ee74f90daf2dfd6", header.mix.id)
        assertTrue(header.mix.artwork != null)
        val songs = data.modules.filterIsInstance<TrackListModule>().single()
        assertEquals(2, songs.tracks.size)
        assertEquals(100, songs.total)
        assertTrue(songs.dataPath!!.endsWith("?mixId=000677013868a58ee74f90daf2dfd6"))
    }

    @Test fun thePageBehindShowMoreHoldsTheWholeListOfOneModule() {
        val recorded = Recorded.read("page-show-more")
        val data = page("page-show-more", recorded.address())
        val songs = data.modules.filterIsInstance<TrackListModule>().single()
        assertEquals(300, songs.total)
        assertTrue(songs.tracks.all { it.id.isNotBlank() && it.durationMs > 0 })
    }

    @Test fun moreSongsOfAModuleComeByThePathOfTheModuleAsAListWithItsTotal() {
        val (recorded, answer) = items("module-items-tracks")
        assertEquals(300, answer.getInt("totalNumberOfItems"))
        val tracks = JsonCodec.items(answer).map(JsonCodec::track)
        assertEquals(2, tracks.size)
        assertEquals("112706877", tracks[0].id)
        assertEquals("10249", tracks[0].artistId)
        assertTrue(tracks.all { it.durationMs > 0 && it.albumId.isNotBlank() })
        assertTrue(recorded.address().contains("?artistId=10249"))
    }

    @Test fun moreAlbumsOfAModuleComeByThePathOfTheModuleAsAListWithItsTotal() {
        val (_, answer) = items("module-items-albums")
        assertEquals(18, answer.getInt("totalNumberOfItems"))
        val albums = JsonCodec.items(answer).map { JsonCodec.release(it, ReleaseType.ALBUM) }
        assertEquals(2, albums.size)
        assertTrue(
            albums.all {
                it.id.isNotBlank() && it.artwork != null && it.artistId == "10249"
            }
        )
    }
}
