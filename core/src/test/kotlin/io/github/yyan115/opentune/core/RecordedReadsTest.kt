package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reading requests of the client against answers that the real service sent (see
 * RecordedAnswers.kt). Each test sends the request through the client, holds the request to the
 * recorded one, and checks the fields that the app uses of the answer.
 */
class RecordedReadsTest {
    private val album = "112706876"
    private val artist = "10249"
    private val track = "112706877"
    private val playlist = "80027568-f5ed-4a6c-b32f-f64d8933e4c2"
    private val mix = "000677013868a58ee74f90daf2dfd6"

    private fun <T> read(name: String, call: suspend (TidalClient) -> T): T {
        val recorded = Recorded.read(name)
        val replay = Replay(recorded)
        val result = runBlocking { call(replay.client) }
        replay.assertSent(recorded)
        return result
    }

    private fun assertWholeTracks(tracks: List<Track>) {
        assertTrue(tracks.isNotEmpty())
        for (song in tracks) {
            assertTrue(song.id.isNotBlank() && song.title.isNotBlank() && song.artist.isNotBlank())
            assertTrue(song.albumId.isNotBlank() && song.artistId.isNotBlank())
            assertTrue(song.durationMs > 0 && song.tags.isNotEmpty())
        }
    }

    @Test fun anAlbumIsReadWithItsCoverItsYearAndItsQualityTags() {
        val release = read("album-info") { it.release(ReleaseType.ALBUM, album) }
        assertEquals(album, release.id)
        assertEquals(ReleaseType.ALBUM, release.type)
        assertEquals("2002", release.subtitle)
        assertEquals(artist, release.artistId)
        assertTrue(release.title.startsWith("Example title"))
        assertTrue(release.artwork!!.endsWith("/640x640.jpg"))
        assertEquals(listOf("HIRES_LOSSLESS", "LOSSLESS"), release.tags)
        assertTrue(!release.ai && !release.explicit)
    }

    @Test fun theTracksOfAnAlbumHaveTheirNumbersTheirDurationAndTheirQuality() {
        val release = Release(album, "Album", "Artist", type = ReleaseType.ALBUM)
        val tracks = read("album-tracks") { it.tracks(release) }
        assertWholeTracks(tracks)
        assertEquals(track, tracks[0].id)
        assertEquals(187_000L, tracks[0].durationMs)
        assertEquals(1, tracks[0].trackNumber)
        assertEquals(1, tracks[0].discNumber)
        assertEquals(album, tracks[0].albumId)
        assertEquals(artist, tracks[0].artistId)
        assertEquals(listOf("HIRES_LOSSLESS", "LOSSLESS"), tracks[0].tags)
        assertTrue(tracks[0].artwork!!.endsWith("/640x640.jpg"))
    }

    @Test fun theCreditsOfAnAlbumNameRolesAndPeople() {
        val credits = read("album-credits") { it.credits("album", album) }
        assertTrue(credits.size > 10)
        assertEquals("Producer", credits[0].role)
        assertTrue(credits.all { it.role.isNotBlank() && it.people.isNotEmpty() })
        assertTrue(credits[0].people.all { it.name.isNotBlank() && it.id.isNotBlank() })
    }

    @Test fun theCreditsOfATrackNameRolesAndPeople() {
        val credits = read("track-credits") { it.credits("track", track) }
        assertTrue(credits.size > 3)
        assertEquals("Producer", credits[0].role)
        assertTrue(credits.all { it.role.isNotBlank() && it.people.isNotEmpty() })
    }

    @Test fun anArtistIsReadWithItsPictureAtTheSizeOfAnArtist() {
        val release = read("artist-info") { it.release(ReleaseType.ARTIST, artist) }
        assertEquals(artist, release.id)
        assertEquals(ReleaseType.ARTIST, release.type)
        assertTrue(release.title.startsWith("Example name"))
        assertTrue(release.artwork!!.endsWith("/750x750.jpg"))
    }

    @Test fun theAlbumsOfAnArtistAreAlbumsWithTheirCovers() {
        val albums = read("artist-albums") { it.artistAlbums(artist) }
        assertTrue(albums.isNotEmpty())
        assertTrue(albums.all { it.type == ReleaseType.ALBUM && it.id.isNotBlank() })
        assertTrue(albums.all { it.artwork != null && it.artistId == artist })
        assertTrue(albums.all { it.subtitle.length == 4 })
    }

    @Test fun theRadioOfAnArtistIsAListOfCompleteTracks() {
        assertWholeTracks(read("artist-radio") { it.artistRadio(artist) })
    }

    @Test fun theTopTracksOfAnArtistAreCompleteTracks() {
        assertWholeTracks(read("artist-top-tracks") { it.artistTopTracks(artist) })
    }

    @Test fun theTracksOfAMixAreCompleteTracks() {
        assertWholeTracks(read("mix-items") { it.mixTracks(mix) })
    }

    @Test fun anEditorialPlaylistIsReadWithItsNumberOfTracksAndWithoutAnOwner() {
        val release = read("playlist-info") { it.release(ReleaseType.PLAYLIST, playlist) }
        assertEquals(playlist, release.id)
        assertEquals(ReleaseType.PLAYLIST, release.type)
        assertEquals("0", release.ownerId)
        assertTrue(release.description.isNotBlank())
        assertNotNull(release.artwork)
    }

    @Test fun theTracksOfAPlaylistAreCompleteTracks() {
        val release = Release(playlist, "Playlist", "", type = ReleaseType.PLAYLIST)
        assertWholeTracks(read("playlist-items") { it.tracks(release) })
    }

    @Test fun aTrackIsReadWithItsQualityTagsItsGainAndItsAlbum() {
        val song = read("track-info") { it.track(track) }
        assertEquals(track, song.id)
        assertEquals(187_000L, song.durationMs)
        assertEquals(album, song.albumId)
        assertEquals(artist, song.artistId)
        assertEquals(listOf("HIRES_LOSSLESS", "LOSSLESS"), song.tags)
        assertNotNull(song.replayGain)
        assertNotNull(song.peak)
        assertTrue(!song.ai && !song.explicit)
    }

    @Test fun theRadioOfATrackIsAListOfCompleteTracks() {
        assertWholeTracks(read("track-radio") { it.trackRadio(track) })
    }

    @Test fun aVideoIsReadWithItsPictureAndItsLength() {
        val video = read("video-info") { it.release(ReleaseType.VIDEO, "544107832") }
        assertEquals("544107832", video.id)
        assertEquals("3:26", video.subtitle)
        assertTrue(video.artwork!!.endsWith("/640x360.jpg"))
        assertTrue(video.artist.isNotBlank())
    }

    @Test fun theLyricsOfATrackHaveTimedLinesAndAProvider() {
        val lyrics = read("track-lyrics") { it.lyrics("156230") }!!
        assertTrue(lyrics.synced)
        assertEquals(10, lyrics.lines.size)
        assertEquals(11_420L, lyrics.lines[0].timeMs)
        assertEquals(17_740L, lyrics.lines[1].timeMs)
        assertEquals("Example line 1", lyrics.lines[0].text)
        assertEquals("MUSIXMATCH", lyrics.provider)
        assertTrue(!lyrics.rightToLeft && lyrics.plain.isNotBlank())
        assertEquals(-1, lyrics.lineAt(5_000L))
        assertEquals(0, lyrics.lineAt(12_000L))
        assertEquals(1, lyrics.lineAt(20_000L))
    }

    @Test fun aStreamOfHighResolutionLosslessNamesItsFormatInTheManifestAndAround() {
        val stream =
            read("track-playback-hi-res") { it.stream(track, AudioQuality.HI_RES_LOSSLESS) }
        assertEquals("HI_RES_LOSSLESS", stream.quality)
        assertEquals("flac", stream.codec)
        assertEquals(24, stream.bitDepth)
        assertEquals(192_000, stream.sampleRate)
        assertEquals("application/dash+xml", stream.mimeType)
        assertTrue(stream.dashManifest!!.contains("SegmentTemplate"))
        assertEquals(-10.05, stream.trackGain!!, 0.0)
        assertEquals(0.999873, stream.trackPeak!!, 0.0)
        assertEquals(-10.05, stream.albumGain!!, 0.0)
        assertEquals(0.786159, stream.albumPeak!!, 0.0)
        assertEquals("FLAC · 24-bit · 192.0 kHz", stream.qualityLabel)
    }

    @Test fun aStreamOfLosslessQualityIsFlacAtSixteenBitsAndTheCdRate() {
        val stream = read("track-playback-lossless") { it.stream(track, AudioQuality.LOSSLESS) }
        assertEquals("LOSSLESS", stream.quality)
        assertEquals("flac", stream.codec)
        assertEquals(16, stream.bitDepth)
        assertEquals(44_100, stream.sampleRate)
        assertEquals("FLAC · 16-bit · 44.1 kHz", stream.qualityLabel)
    }

    @Test fun aStreamOfHighQualityIsAacWithTheRateOfItsManifest() {
        val stream = read("track-playback-high") { it.stream(track, AudioQuality.HIGH) }
        assertEquals("HIGH", stream.quality)
        assertEquals("mp4a.40.2", stream.codec)
        assertEquals(0, stream.bitDepth)
        assertEquals(44_100, stream.sampleRate)
    }

    @Test fun aVideoHasTheAddressOfItsStream() {
        val address = read("video-playback") { it.videoUrl("544107832") }
        assertEquals("https://example.invalid/audio/1", address)
    }
}
