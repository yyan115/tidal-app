package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.FuzzTest
import org.json.JSONException
import org.json.JSONObject

/**
 * The lists that the app keeps as text on the device and in a backup file, which a listener can
 * edit or damage. A text that cannot be read is a JSONException.
 */
class FuzzStoredLists {
    @FuzzTest fun tracks(text: ByteArray?) = Reader.readingText(text, JSONException::class) {
        JsonCodec.decodeTracks(it)
    }

    @FuzzTest fun releases(text: ByteArray?) = Reader.readingText(text, JSONException::class) {
        JsonCodec.decodeReleases(it)
    }

    @FuzzTest fun backedUpTracks(track: ByteArray?) = Reader.readingText(
        track,
        JSONException::class
    ) {
        JsonCodec.decodeBackupTrack(JSONObject(it))
    }

    @FuzzTest fun lyrics(text: ByteArray?) = Reader.readingText(text, JSONException::class) {
        LyricsCodec.decode(it)
    }
}
