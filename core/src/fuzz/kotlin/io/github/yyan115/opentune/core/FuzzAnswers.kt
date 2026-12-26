package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.DictionaryEntries
import com.code_intelligence.jazzer.junit.FuzzTest
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/**
 * The answers of TIDAL, as the readers get them after the client has parsed the text as JSON. An
 * answer that is no JSON object is refused before a reader sees it, so a test starts at the
 * object. The readers declare a JSONException for an answer that lacks a field that they need.
 */
class FuzzAnswers {
    private fun parsed(input: ByteArray?): JSONObject? = try {
        input?.let { JSONObject(Reader.text(it)) }
    } catch (_: JSONException) {
        null
    }

    @FuzzTest fun songsAndReleases(input: ByteArray?) {
        val answer = parsed(input) ?: return
        Reader.read(JSONException::class) { JsonCodec.track(answer) }
        for (type in ReleaseType.entries) {
            Reader.read(JSONException::class) { JsonCodec.release(answer, type) }
        }
        Reader.read(JSONException::class) { JsonCodec.folderEntries(answer) }
        Reader.read(JSONException::class) { JsonCodec.entries(answer) }
        Reader.read(JSONException::class) { JsonCodec.tags(answer) }
    }

    @DictionaryEntries(
        "+999999999",
        "-999999999",
        "999999999",
        "T",
        "Z",
        "+",
        "-",
        ":",
        ".",
        "0000",
        "https://",
        "/"
    )
    @FuzzTest
    fun timesAndImages(text: ByteArray?) = Reader.readingText(text) {
        val _ = JsonCodec.time(it)
        JsonCodec.image(it)
    }

    @FuzzTest fun pages(input: ByteArray?) {
        val answer = parsed(input) ?: return
        Reader.read(JSONException::class) { PageCodec.parse(answer) }
        for (layout in CarouselLayout.entries) {
            Reader.read(JSONException::class) {
                PageCodec.releases(answer, layout, ReleaseType.ALBUM)
            }
        }
        Reader.read(JSONException::class) { PageCodec.tracks(answer) }
    }

    @DictionaryEntries(
        "[wimpLink ",
        "[/wimpLink]",
        "<br/>",
        "<",
        ">"
    )
    @FuzzTest
    fun pageText(markup: ByteArray?) = Reader.readingText(markup) {
        PageCodec.plainText(it)
    }

    /**
     * The manifest is a file inside the answer, in Base64, so the test mutates it as bytes and
     * writes the answer around it. The first byte chooses the type of the manifest.
     */
    @FuzzTest fun streamManifests(data: ByteArray?) = Reader.reading(data) {
        if (it.isEmpty()) return@reading null
        val type = if (it[0].toInt() and 1 == 0) {
            "application/vnd.tidal.bts"
        } else {
            "application/dash+xml"
        }
        val manifest = Base64.getEncoder().encodeToString(it.copyOfRange(1, it.size))
        val answer = JSONObject().put("manifestMimeType", type).put("manifest", manifest)
        Reader.read(*Reader.cleanFailures) { StreamManifest.parse(answer) }
        Reader.read(*Reader.cleanFailures) { StreamManifest.parseVideo(answer) }
    }

    /** The answer around the manifest, as text. */
    @FuzzTest fun streamAnswers(input: ByteArray?) {
        val answer = parsed(input) ?: return
        Reader.read(*Reader.cleanFailures) { StreamManifest.parse(answer) }
        Reader.read(*Reader.cleanFailures) { StreamManifest.parseVideo(answer) }
    }

    @DictionaryEntries(
        "[00:00.00]",
        "[99:59:999]",
        "[",
        "]",
        ":",
        "."
    )
    @FuzzTest
    fun lyricLines(text: ByteArray?) = Reader.readingText(text) {
        LyricsParser.parseLrc(it)
    }

    @FuzzTest fun lyricsAndCredits(answer: ByteArray?) {
        val parsed = parsed(answer) ?: return
        Reader.read(JSONException::class) { LyricsParser.parse(parsed) }
        Reader.read(JSONException::class) { CreditsParser.parse(parsed) }
    }
}
