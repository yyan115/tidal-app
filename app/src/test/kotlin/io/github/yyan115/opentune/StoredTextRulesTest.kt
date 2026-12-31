package io.github.yyan115.opentune

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place that writes a text of a track or of a release to storage or to a preference uses the
 * well-formed form: a half of a sign, such as the first half of an emoji, becomes the sign for an
 * unreadable one. The database of Android joins such a half with the sign after it, and a file or a
 * preference in UTF-8 turns it into a question mark.
 *
 * A place that is new fails here. It either uses the form, or it is added to the list of places
 * that write no such text, with the reason.
 */
class StoredTextRulesTest {
    private val sources: Map<String, String> = listOf("src/main/kotlin", "../core/src/main/kotlin")
        .flatMap { root -> File(root).walkTopDown().filter { it.extension == "kt" }.toList() }
        .associate { it.name to it.readText() }

    /** The text between the brackets of each call of [name] in [text]. */
    private fun calls(text: String, name: String): List<String> =
        Regex(Regex.escape("$name(")).findAll(text).map { found ->
            var depth = 1
            var end = found.range.last + 1
            while (depth > 0 && end < text.length) {
                when (text[end++]) {
                    '(' -> depth++
                    ')' -> depth--
                }
            }
            text.substring(found.range.last + 1, end - 1)
        }.toList()

    /** The calls of [name] in the files that [where] accepts, with the file of each. */
    private fun callsInApp(name: String, where: (String) -> Boolean) =
        sources.filterKeys { it != "JsonCodec.kt" }.filterValues(where)
            .flatMap { (file, text) -> calls(text, name).map { file to it } }

    /** The files that put a text to a preference that is no text of a track or a release. */
    private val preferencesWithOtherTexts = mapOf(
        "AppSettings.kt" to "Choices, addresses and the address of the folder of the downloads",
        "SecureSessionStore.kt" to "Tokens and encrypted values in Base64",
        "OutputPolicy.kt" to "The build and the reason, written by the app"
    )

    /** The values that are put to a preference as they are, with the reason. */
    private val valuesOfOtherKinds = mapOf(
        "snapshot.tracksJson()" to "Well formed in QueueSnapshot, proved by StoredTextTest",
        "snapshot.manualMarks()" to "Marks of the queue, no text of a track",
        "snapshot.similarMarks()" to "Marks of the queue, no text of a track",
        "snapshot.orderText()" to "Places of the queue, no text of a track"
    )

    private val writesToPreferences = { text: String -> "SharedPreferences" in text }

    @Test fun theFilesAreFoundOnceEach() {
        val count = listOf("src/main/kotlin", "../core/src/main/kotlin").sumOf { root ->
            File(root).walkTopDown().count { it.extension == "kt" }
        }
        assertEquals("Two files have one name", count, sources.size)
    }

    @Test fun aTextThatIsPutToAPreferenceIsWellFormedOrNoTextOfATrack() {
        val unchecked = callsInApp("putString", writesToPreferences).filter { (file, arguments) ->
            "wellFormed" !in arguments && file !in preferencesWithOtherTexts &&
                valuesOfOtherKinds.keys.none { it in arguments }
        }
        assertEquals("putString without wellFormed(): $unchecked", emptyList<Any>(), unchecked)
    }

    @Test fun theListsOfOtherTextsHoldNoStalePlace() {
        for (file in preferencesWithOtherTexts.keys) {
            assertTrue(
                "$file puts no text to a preference any more",
                calls(sources.getValue(file), "putString").isNotEmpty()
            )
        }
        for (value in valuesOfOtherKinds.keys) {
            assertTrue(
                "$value is not put to a preference any more",
                callsInApp("putString", writesToPreferences).any { value in it.second }
            )
        }
    }

    @Test fun aPayloadThatIsPutToTheDatabaseIsWellFormed() {
        val payloads = callsInApp("put") { "ContentValues" in it }.filter { (_, arguments) ->
            arguments.startsWith("\"payload\"")
        }
        assertTrue("The writes of payloads are not found", payloads.size >= 4)
        val unchecked = payloads.filter { (_, arguments) ->
            "wellFormed" !in arguments && "storeTrack" !in arguments
        }
        assertEquals(
            "put(\"payload\") without wellFormed(): $unchecked",
            emptyList<Any>(),
            unchecked
        )
    }

    @Test fun aTrackIsNeverStoredFromTheTextOfTheEncoderThatIsNotWellFormed() {
        val users = sources.filterKeys { it != "JsonCodec.kt" }.filterValues { text ->
            Regex("""encode(Track|Release)\([^)]*\)\s*\.toString\(\)""").containsMatchIn(text)
        }.keys
        assertEquals("Use storeTrack(), or wellFormed(), in $users", emptySet<String>(), users)
    }

    @Test fun theBackupIsWrittenWellFormed() {
        val writes = calls(sources.getValue("BackupManager.kt"), "writer.write")
            .filter { ".toString()" in it }
        assertTrue("The writes of the backup are not found", writes.size >= 2)
        assertEquals(
            "writer.write(...toString()) without wellFormed(): $writes",
            emptyList<String>(),
            writes.filter { "wellFormed" !in it }
        )
    }
}
