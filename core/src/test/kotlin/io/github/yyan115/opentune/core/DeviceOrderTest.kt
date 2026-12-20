package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Album and Artist sorts of the songs on the device: discs in order, songs in their order on the disc, albums of the same name apart. */
class DeviceOrderTest {
    private fun song(
        title: String,
        album: String,
        disc: Int,
        number: Int,
        artist: String = "Band",
        albumArtist: String = ""
    ) = Track(
        "local:$title",
        title,
        artist,
        album,
        discNumber = disc,
        trackNumber = number,
        albumArtist = albumArtist
    )

    // Fixes: Album sort under On device mixing discs and albums with the same name
    @Test fun aTwoDiscAlbumPlaysDiscOneBeforeDiscTwo() {
        val songs =
            listOf(
                song("2-1", "Double", 2, 1),
                song("1-2", "Double", 1, 2),
                song("2-2", "Double", 2, 2),
                song("1-1", "Double", 1, 1)
            )
        assertEquals(
            listOf("1-1", "1-2", "2-1", "2-2"),
            songs.sortedWith(DeviceOrder.byAlbum).map {
                it.title
            }
        )
        assertEquals(
            listOf("1-1", "1-2", "2-1", "2-2"),
            songs.sortedWith(DeviceOrder.byArtist).map {
                it.title
            }
        )
    }

    @Test fun twoAlbumsOfTheSameNameStayApart() {
        val songs =
            listOf(
                song("A1", "Greatest Hits", 1, 1, "Alpha"),
                song("B1", "Greatest Hits", 1, 1, "Beta"),
                song("A2", "Greatest Hits", 1, 2, "Alpha"),
                song("B2", "Greatest Hits", 1, 2, "Beta")
            )
        assertEquals(
            listOf("A1", "A2", "B1", "B2"),
            songs.sortedWith(DeviceOrder.byAlbum).map {
                it.title
            }
        )
    }

    @Test fun aCompilationStaysTogetherByItsAlbumArtist() {
        val songs =
            listOf(
                song("Three", "Mixtape", 1, 3, "Zed", "Various"),
                song("One", "Mixtape", 1, 1, "Amy", "Various"),
                song("Two", "Mixtape", 1, 2, "Moe", "Various")
            )
        assertEquals(
            listOf("One", "Two", "Three"),
            songs.sortedWith(DeviceOrder.byAlbum).map {
                it.title
            }
        )
    }

    @Test fun theDiscAndTheAlbumArtistAreKeptWithATrack() {
        val track = song("1-1", "Double", 2, 5, albumArtist = "Various")
        assertEquals(
            track,
            JsonCodec.decodeTrack(JsonCodec.encodeTrack(track)).copy(addedAt = track.addedAt)
        )
    }
}
