package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SameFileTest {
    private val song = Track(
        "local:old",
        "Night Walk",
        "Artist",
        "Album",
        durationMs = 200_000,
        fileName = "01 Night Walk.flac",
        fileSize = 5_000_000
    )

    private val renamed = song.copy(id = "local:renamed", fileName = "walk.flac")
    private val tagged = song.copy(id = "local:tagged", title = "Night walk (live)")

    @Test fun aFileIsToldByItsSizeItsLengthAndItsTagsOrItsName() {
        val cases = listOf(
            "the same" to song to true,
            "renamed" to renamed to true,
            "other tags, same name and size" to tagged to true,
            "a second longer" to song.copy(durationMs = 201_000) to true,
            "a second shorter" to song.copy(durationMs = 199_000) to true,
            "more than a second longer" to song.copy(durationMs = 201_001) to false,
            "one byte longer" to song.copy(fileSize = 5_000_001) to false,
            "other tags and another name" to tagged.copy(fileName = "walk.flac") to false,
            "another artist and name" to renamed.copy(artist = "Other") to false,
            "another album and name" to renamed.copy(album = "Other") to false,
            "a size that nothing knows" to song.copy(fileSize = 0) to false
        )
        for ((row, fits) in cases) {
            val (name, file) = row
            assertEquals(name, fits, SameFile.fits(song, file))
        }
        val unsized = song.copy(fileSize = 0)
        assertEquals("Two files of unknown size", false, SameFile.fits(unsized, unsized))
    }

    @Test fun ofSeveralFilesThatFitOnlyTheOneWithTagsAndNameIsTaken() {
        assertEquals(renamed, SameFile.pick(song, listOf(renamed)))
        assertEquals(song, SameFile.pick(song, listOf(renamed, song, tagged)))
        assertNull(SameFile.pick(song, listOf(renamed, tagged)))
        assertNull(SameFile.pick(song, listOf(renamed, renamed.copy(id = "local:2"))))
        assertNull(SameFile.pick(song, listOf(tagged, tagged.copy(id = "local:2"))))
        assertNull(SameFile.pick(song, emptyList()))
    }

    @Test fun ofCopiesOfOneFileOneIsTaken() {
        val copy = song.copy(id = "local:copy")
        assertEquals(song, SameFile.pick(song, listOf(song, copy)))
        assertEquals(copy, SameFile.pick(song, listOf(renamed, copy, song)))
        // Not copies: no album, or another length.
        val untagged = song.copy(album = "")
        assertNull(SameFile.pick(untagged, listOf(untagged, untagged.copy(id = "local:2"))))
        assertNull(SameFile.pick(song, listOf(song, copy.copy(durationMs = 200_001))))
    }

    @Test fun theTagsTellOneSoundOfAnAlbumFromAnother() {
        val cases = listOf(
            "the same" to song to true,
            "renamed" to renamed to true,
            "other tags" to tagged to false,
            "another artist" to song.copy(artist = "Other") to false,
            "another album" to song.copy(album = "Other") to false,
            "another album artist" to song.copy(albumArtist = "Other") to false,
            "another disc" to song.copy(discNumber = 2) to false,
            "another track number" to song.copy(trackNumber = 2) to false,
            "a millisecond longer" to song.copy(durationMs = 200_001) to false
        )
        for ((row, tells) in cases) {
            val (name, file) = row
            assertEquals(name, tells, SameFile.tagsTell(song, file))
        }
        val untagged = song.copy(album = "")
        assertEquals("Without an album", false, SameFile.tagsTell(untagged, untagged))
    }

    @Test fun theDocumentOfTheSameIdMayHaveNewTagsAndAnotherSize() {
        val rewritten = tagged.copy(fileSize = 5_000_100)
        assertTrue(SameFile.stillThere(song, rewritten))
        assertEquals(false, SameFile.stillThere(song, rewritten.copy(durationMs = 200_001)))
        assertEquals(false, SameFile.stillThere(song, rewritten.copy(fileName = "walk.flac")))
        val unknown = song.copy(durationMs = 0, fileSize = 0)
        assertTrue("The same tags on a card that is away", SameFile.stillThere(unknown, unknown))
        val named = unknown.copy(title = "Other")
        assertEquals("A name alone", false, SameFile.stillThere(unknown, named))
    }

    @Test fun aSongWaitsUnderAnIdOfItsOwn() {
        val id = SameFile.missingId(song)
        assertTrue(id.startsWith(MISSING_ID_PREFIX) && BackupBounds.isId(id))
        assertEquals(id, SameFile.missingId(song.copy()))
        assertEquals(id, SameFile.missingId(song.copy(id = id, title = "Changed")))
        listOf(renamed, tagged, song.copy(fileSize = 1), song.copy(durationMs = 1)).forEach {
            assertNotEquals(id, SameFile.missingId(it))
        }
    }
}
