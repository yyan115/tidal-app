package io.github.yyan115.opentune.core

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app runs on Android 10 and later, and some Java methods exist only on newer versions. The
 * tests of the library run on a newer Java, so they would not notice.
 */
class OldAndroidApiTest {
    private val sources get() = File("src/main").walkTopDown().filter {
        it.extension == "kt"
    }.toList()

    @Test fun theUrlDecoderIsNotCalledWithACharset() {
        val offenders = sources.flatMap { file ->
            SourceText.find(
                SourceText.code(file.readText()),
                """URL(?:De|En)coder\s*\.\s*(?:de|en)code"""
            )
                .filter { it.squeezed.contains("Charsets.") }
                .map { "${file.name}:${it.line}" }
        }
        assertTrue(
            "These calls exist only from Android 13, so they name the character set as text instead: $offenders",
            offenders.isEmpty()
        )
    }
}
