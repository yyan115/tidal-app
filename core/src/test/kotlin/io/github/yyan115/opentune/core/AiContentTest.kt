package io.github.yyan115.opentune.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiContentTest {
    private val human = Track("1", "Human song", "Artist")
    private val machine = Track("2", "Machine song", "Artist", ai = true)
    private val album = Release("a1", "Human album", "Artist")
    private val machineAlbum = Release("a2", "Machine album", "Artist", ai = true)
    private fun songs(marks: String) = marks.mapIndexed { index, mark ->
        Track(
            "$index",
            "Song $index",
            "Artist",
            ai =
                mark == 'm'
        )
    }

    @Test fun nothingIsBlockedWhileAiContentIsAllowed() {
        assertFalse(AiContent.blocked(machine, allowed = true))
        assertFalse(AiContent.blocked(human, allowed = true))
        assertFalse(AiContent.blocked(machineAlbum, allowed = true))
        assertEquals(
            listOf(human, machine),
            AiContent.playable(listOf(human, machine), allowed = true)
        )
    }

    @Test fun onlyWhatIsMarkedIsBlockedWhileAiContentIsNotAllowed() {
        assertTrue(AiContent.blocked(machine, allowed = false))
        assertFalse(AiContent.blocked(human, allowed = false))
        assertTrue(AiContent.blocked(machineAlbum, allowed = false))
        assertFalse(AiContent.blocked(album, allowed = false))
    }

    @Test fun thePlayableTracksKeepTheirOrder() {
        val list = songs("hmhmh")
        assertEquals(listOf("0", "2", "4"), AiContent.playable(list, allowed = false).map { it.id })
        assertTrue(AiContent.playable(songs("mm"), allowed = false).isEmpty())
    }

    @Test fun aQueueStartsAtTheChosenTrackWhileAiContentIsAllowed() {
        val list = songs("hmhm")
        assertEquals(1, AiContent.startIndex(list, 1, allowed = true))
        assertEquals(3, AiContent.startIndex(list, 3, allowed = true))
        assertEquals(
            "A position after the end is the last track",
            3,
            AiContent.startIndex(list, 9, allowed = true)
        )
        assertEquals(
            "A position before the start is the first track",
            0,
            AiContent.startIndex(list, -2, allowed = true)
        )
        assertNull(AiContent.startIndex(emptyList(), 0, allowed = true))
    }

    @Test fun aQueueStartsAtTheChosenTrackAmongThePlayableOnes() {
        val list = songs("hmhmh")
        assertEquals(0, AiContent.startIndex(list, 0, allowed = false))
        assertEquals(
            "The third track is the second one that may play",
            1,
            AiContent.startIndex(list, 2, allowed = false)
        )
        assertEquals(2, AiContent.startIndex(list, 4, allowed = false))
    }

    @Test fun aTrackThatMayNotPlayGivesItsPlaceToTheNextOneThatMay() {
        val list = songs("mmhmh")
        assertEquals(0, AiContent.startIndex(list, 0, allowed = false))
        assertEquals(0, AiContent.startIndex(list, 1, allowed = false))
        assertEquals(1, AiContent.startIndex(list, 3, allowed = false))
    }

    @Test fun nothingStartsWhenNoTrackFromTheChosenOneOnMayPlay() {
        assertNull(AiContent.startIndex(songs("hhm"), 2, allowed = false))
        assertNull(AiContent.startIndex(songs("mm"), 0, allowed = false))
        assertNull(AiContent.startIndex(emptyList(), 0, allowed = false))
    }

    @Test fun theMarkOfTidalIsReadForTracksAndAlbums() {
        assertTrue(
            JsonCodec.track(
                JSONObject("""{"id":5,"title":"T","ai":true,"artists":[{"name":"A"}]}""")
            ).ai
        )
        assertFalse(
            JsonCodec.track(
                JSONObject("""{"id":5,"title":"T","ai":false,"artists":[{"name":"A"}]}""")
            ).ai
        )
        assertFalse(
            "A track without the field is not marked",
            JsonCodec.track(JSONObject("""{"id":5,"title":"T","artists":[{"name":"A"}]}""")).ai
        )
        assertTrue(
            JsonCodec.release(
                JSONObject("""{"id":7,"title":"Album","ai":true}"""),
                ReleaseType.ALBUM
            ).ai
        )
    }

    @Test fun onlyAlbumsAndTracksCarryTheMark() {
        assertFalse(
            JsonCodec.release(
                JSONObject("""{"uuid":"p","title":"Playlist","ai":true}"""),
                ReleaseType.PLAYLIST
            ).ai
        )
        assertFalse(
            JsonCodec.release(
                JSONObject("""{"id":9,"name":"Artist","ai":true}"""),
                ReleaseType.ARTIST
            ).ai
        )
    }

    @Test fun theMarkSurvivesASavedCopy() {
        assertTrue(JsonCodec.decodeTrack(JsonCodec.encodeTrack(machine)).ai)
        assertFalse(JsonCodec.decodeTrack(JsonCodec.encodeTrack(human)).ai)
        assertTrue(JsonCodec.decodeRelease(JsonCodec.encodeRelease(machineAlbum)).ai)
        assertFalse(
            "A copy that was saved before the mark existed reads as not marked",
            JsonCodec.decodeTrack(
                JSONObject(JsonCodec.encodeTrack(human).toString()).apply {
                    remove("ai")
                }
            ).ai
        )
    }
}
