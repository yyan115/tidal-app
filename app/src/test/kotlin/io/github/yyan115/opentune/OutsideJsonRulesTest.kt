package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A JSON text from outside the app goes through OutsideJson, which refuses a text that nests too
 * deeply before the parser sees it. The parser of Android reads nested brackets by recursion, so a
 * text with thousands of them ends in a StackOverflowError, which no reader catches. These rules
 * read every call that makes a JSON parser read a text and fail for one that is not on the list
 * below. A call on the list reads something that the app made itself, or no text at all.
 */
class OutsideJsonRulesTest {
    private val sources = listOf("src/main/kotlin", "../core/src/main/kotlin").flatMap { folder ->
        File(folder).walkTopDown().filter { it.extension == "kt" }.toList()
    }

    private class Allowed(val file: String, val call: String, val reason: String)

    private val door = "The door itself, after its check of the depth."
    private val values = "It makes a JSON value from a list of values, and reads no text."
    private val own = "The text was written by the app itself and cannot nest deeply."
    private val ownFile = "The file was written by the app itself and cannot nest deeply."
    private val backup = "The backup reader refuses a nesting deeper than BackupManager.MAX_DEPTH."

    private val allowed = listOf(
        Allowed("OutsideJson.kt", "JSONObject(text)", door),
        Allowed("OutsideJson.kt", "JSONArray(text)", door),
        Allowed("JsonCodec.kt", "JSONArray(track.tags)", values),
        Allowed("JsonCodec.kt", "JSONArray(release.tags)", values),
        Allowed("JsonCodec.kt", "JSONArray(value)", own),
        Allowed("JsonCodec.kt", "JSONArray(value)", own),
        Allowed("ListenBrainz.kt", "JSONArray(listens)", values),
        Allowed(
            "StreamManifest.kt",
            "InputSource(StringReader(manifest))",
            "The XML of a manifest, which OutsideXml.requireShallow checks just before."
        ),
        Allowed("ListenUpload.kt", "JSONObject(it.second)", own),
        Allowed("Lyrics.kt", "JSONObject(value)", own),
        Allowed("BackupManager.kt", "JSONArray(others)", values),
        Allowed("BackupManager.kt", "JSONArray(own)", values),
        Allowed("BackupManager.kt", "JSONArray(songs)", values),
        Allowed("BackupManager.kt", "JSONArray(settings.equalizerLevels)", values),
        Allowed("BackupManager.kt", "JSONArray(settings.equalizerCustom)", values),
        Allowed("BackupManager.kt", "JSONTokener(reader.nextString())", backup),
        Allowed("BackupManager.kt", "JsonReader(source.bufferedReader(Charsets.UTF_8))", backup),
        Allowed("DownloadList.kt", "JSONObject(row.getString(1))", own),
        Allowed("DownloadWorker.kt", "JSONObject(encoded)", own),
        Allowed("LibraryStore.kt", "JSONObject(cursor.getString(1))", own),
        Allowed("LibraryStore.kt", "JSONObject(text)", own),
        Allowed("PartialDownload.kt", "JSONObject(partInfo.readText())", ownFile),
        Allowed("SecureSessionStore.kt", "JSONObject(text)", own),
        Allowed("SecureSessionStore.kt", "JSONObject(text)", own),
        Allowed("AudioSources.kt", "JSONObject(file.readText())", ownFile),
        Allowed("AudioSources.kt", "JSONObject(offlineFile(id).readText())", ownFile),
        Allowed("ResolvingSource.kt", "JSONObject(it)", own),
        Allowed("SongRecord.kt", "JSONObject(it)", own),
        Allowed("MainViewModel.kt", "JSONArray(it)", own),
        Allowed("MainViewModel.kt", "JSONArray(next)", values),
        Allowed("PagesViewModel.kt", "JSONObject(it)", own),
        Allowed("QueueTracks.kt", "JSONObject(record)", own)
    )

    private class Call(val file: String, val line: Int, val text: String)

    /** The calls that make a parser read a text, or that build a value from a list. */
    private fun parserCalls(): List<Call> = sources.flatMap { file ->
        val code = SourceText.code(file.readText())
        SourceText.find(code, "JSONObject|JSONArray|JSONTokener|JsonReader|InputSource")
            .filter { !it.squeezed.endsWith("()") }
            .map { Call(file.name, it.line, it.squeezed) }
    }

    @Test fun theRulesFindTheCallsOfTheParsers() {
        val found = parserCalls().size
        assertTrue(
            "Only $found calls found: the pattern of a call is out of date",
            found >= allowed.size
        )
    }

    // Fixes the kind (rule): Crash on an answer with thousands of nested brackets
    @Test fun everyParserCallIsBehindTheDoorOrOnTheList() {
        val left = allowed.toMutableList()
        val offenders = parserCalls().filter { call ->
            val entry = left.firstOrNull { it.file == call.file && it.call == call.text }
            entry == null || !left.remove(entry)
        }.map { "${it.file}:${it.line} ${it.text}" }
        assertTrue(
            "These calls parse a text without OutsideJson: $offenders. A text from outside the " +
                "app goes through OutsideJson.jsonObject or jsonArray. A text that the app " +
                "wrote itself goes on the list of this test, with its reason.",
            offenders.isEmpty()
        )
        assertTrue(
            "These entries of the list match no call any more: " +
                left.map { "${it.file} ${it.call}" },
            left.isEmpty()
        )
    }

    @Test fun theReadersOfOutsideTextsUseTheDoor() {
        val door = "OutsideJson\\s*\\.\\s*json(?:Object|Array)"
        val users = sources.filter {
            SourceText.find(SourceText.code(it.readText()), door).isNotEmpty()
        }.map { it.name }.toSet()
        assertTrue(
            "These files read texts through OutsideJson: $users",
            users.containsAll(
                listOf("TidalClient.kt", "StreamManifest.kt", "ListenBrainz.kt", "UpdateCheck.kt")
            )
        )
    }

    @Test fun theReaderOfAManifestChecksItsXml() {
        val text = SourceText.code(sources.first { it.name == "StreamManifest.kt" }.readText())
        assertTrue(
            "The XML of a manifest is read without OutsideXml.requireShallow",
            SourceText.holds(text, "OutsideXml.requireShallow(manifest)")
        )
    }

    @Test fun everyEntryOfTheListHasAReason() {
        assertTrue(allowed.all { it.reason.length > 20 })
    }
}
