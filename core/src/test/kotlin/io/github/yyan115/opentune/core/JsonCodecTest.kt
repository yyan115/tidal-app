package io.github.yyan115.opentune.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonCodecTest {
    @Test fun aTextKeepsItsSignsAndLosesTheHalvesOfSigns() {
        val moon = "🌙"
        val unreadable = Char(0xFFFD)
        for (text in listOf("", "Walk", "Ночь 夜", "$moon$moon", "Walk $moon")) {
            assertEquals(text, text.wellFormed())
        }
        assertEquals("$unreadable", moon.take(1).wellFormed())
        assertEquals("$unreadable", moon.drop(1).wellFormed())
        assertEquals(
            "a${unreadable}b$moon$unreadable",
            ("a" + moon.take(1) + "b" + moon + moon.take(1)).wellFormed()
        )
        assertEquals("$unreadable$unreadable", (moon.drop(1) + moon.take(1)).wellFormed())
        val stored = JsonCodec.storeTrack(Track("1", "Walk " + moon.take(1), "Artist"))
        assertEquals("Walk $unreadable", JsonCodec.decodeTrack(JSONObject(stored)).title)
    }

    private val downloaded = Track(
        "42",
        "Walk",
        "Artist",
        "Album",
        "7",
        durationMs = 180_000,
        localUri = "content://example.provider/tree/downloads/42.flac",
        quality = "HIRES_LOSSLESS",
        tags = listOf("HIRES_LOSSLESS")
    )

    // Fixes: Songs shown as downloaded after restoring a backup
    @Test fun aTrackOfABackupHasNoAddressOfAFileOnTheDevice() {
        val written = JsonCodec.encodeBackupTrack(downloaded)
        assertFalse(written.has("localUri"))
        assertFalse(written.has("quality"))
        assertFalse(written.toString().contains("example.provider"))
        assertEquals(
            downloaded.copy(localUri = null, quality = null),
            JsonCodec.decodeBackupTrack(written)
        )
    }

    // Fixes: Songs shown as downloaded after restoring a backup
    @Test fun aBackupOfAnEarlierVersionIsReadWithoutTheAddressesOfFiles() {
        val earlier = JsonCodec.encodeTrack(downloaded)
        assertEquals(downloaded.localUri, earlier.getString("localUri"))
        val read = JsonCodec.decodeBackupTrack(earlier)
        assertEquals(null, read.localUri)
        assertEquals(null, read.quality)
        assertFalse(read.onDevice)
        assertEquals(downloaded.copy(localUri = null, quality = null), read)
    }

    @Test fun collectionCachePreservesPlaylistOwnershipAndTypes() {
        val releases = listOf(
            Release(
                "playlist-42",
                "Evening",
                "Owner",
                "https://example.org/art.jpg",
                "12 tracks",
                ReleaseType.PLAYLIST,
                "account-7"
            ),
            Release("album-10", "Album", "Artist")
        )
        assertEquals(releases, JsonCodec.decodeReleases(JsonCodec.encodeReleases(releases)))
    }

    @Test fun preservesLocalTracksAndMetadataAcrossPersistence() {
        val track = Track(
            "local:123", "Track \"one\"", "Artist", "Album",
            artwork = "file:///private/art.jpg",
            durationMs = 253000,
            localUri = "content://documents/audio/42", quality = "FLAC", addedAt = 1700000000
        )
        assertEquals(listOf(track), JsonCodec.decodeTracks(JsonCodec.encodeTracks(listOf(track))))
    }

    @Test fun anAlbumKeepsTheMarkOfExplicitAndOtherReleasesHaveNone() {
        val value = JSONObject("""{"id":7,"title":"Frank","explicit":true}""")
        val album = JsonCodec.release(value, ReleaseType.ALBUM)
        assertTrue(album.explicit)
        assertFalse(JsonCodec.release(value, ReleaseType.PLAYLIST).explicit)
        assertEquals(
            listOf(album),
            JsonCodec.decodeReleases(JsonCodec.encodeReleases(listOf(album)))
        )
    }

    @Test fun unwrapsCollectionItems() {
        val values = JsonCodec.items(
            JSONObject(
                """{"items":[{"created":"today","item":{"id":42,"title":"Song"}},{"id":43,"title":"Other"}]}"""
            )
        )
        assertEquals(listOf("42", "43"), values.map { it.get("id").toString() })
    }

    @Test fun formatsDurationsWithoutNegativeTime() {
        assertEquals("0:00", formatDuration(-1000))
        assertEquals("4:03", formatDuration(243000))
        assertEquals("65:01", formatDuration(3901000))
    }
}
