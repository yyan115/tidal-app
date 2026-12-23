package io.github.yyan115.opentune.core

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * Inputs that the fuzz tests of the readers (core/src/fuzz) found, with the result that the reader
 * gives for each. The inputs are also saved for the fuzz tests, see FUZZ-INPUTS.txt.
 */
class ReaderFaultsTest {
    // Fixes: Saved songs not loading when a date in an answer of TIDAL is out of range
    @Test fun aDateOutOfRangeIsNoTime() {
        assertEquals(0L, JsonCodec.time("+999999999-12-31T23:59:59Z"))
        assertEquals(0L, JsonCodec.time("+999999999-12-31T23:59:59"))
        assertEquals(0L, JsonCodec.time("-999999999-01-02T03:04-01"))
    }

    // The app reads a stored list through a guard that takes any failure, so nothing changes for
    // the listener, and the changelog has no line for it.
    @Test fun aReleaseOfAnUnknownTypeIsUnreadableData() {
        val stored = """[{"id":"4","title":"Album","artist":"Ana","type":"ALBLIST"}]"""
        try {
            val _ = JsonCodec.decodeReleases(stored)
            fail("The list is read")
        } catch (expected: JSONException) {
            assertEquals("Unknown release type", expected.message)
        }
    }
}
