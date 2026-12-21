package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every icon of OpenTuneIcons is used by a screen. Lint finds a resource that nothing uses, but
 * not a member of a Kotlin object, so this rule reads the sources for it.
 */
class IconRulesTest {
    private val ui = File("src/main/kotlin/io/github/yyan115/opentune/ui")
    private val definition = File(ui, "OpenTuneIcons.kt")
    private val others = File("src/main/kotlin").walkTopDown().filter {
        it.extension == "kt" && it.name != definition.name
    }.map { SourceText.code(it.readText()) }.toList()

    /** The icons with the icon that each one is another name for, or null. */
    private fun icons(source: String): Map<String, String?> =
        Regex("""(?m)^    val (\w+)(?: by lazy|\s+get\(\) = (\w+))""").findAll(
            SourceText.code(source)
        ).associate { it.groupValues[1] to it.groupValues[2].ifEmpty { null } }

    /** The icons of [source] that no screen in [screens] uses, directly or by another name. */
    private fun unused(source: String, screens: List<String>): List<String> {
        val all = icons(source)
        val direct = all.keys.filter { name ->
            screens.any { Regex("""OpenTuneIcons\.$name\b""").containsMatchIn(it) }
        }.toSet()
        val used = direct + all.filterKeys { it in direct }.values.filterNotNull()
        return all.keys.filter { it !in used }
    }

    @Test fun theIconsAreFound() {
        val found = icons(definition.readText())
        assertTrue("Found ${found.size} icons", found.size > 50)
        assertEquals("Waves is another name for Brand", "Brand", found["Waves"])
        assertTrue("Brand has a drawing of its own", found.containsKey("Brand"))
    }

    @Test fun everyIconIsUsed() {
        assertEquals(
            "These icons are used nowhere. Remove them from OpenTuneIcons.",
            emptyList<String>(),
            unused(definition.readText(), others)
        )
    }

    @Test fun anIconThatNothingUsesIsFound() {
        val source = """
            object OpenTuneIcons {
                val Used by lazy { glyph("Used", "M0 0") }
                val Lonely by lazy { glyph("Lonely", "M0 0") }
                val Base by lazy { glyph("Base", "M0 0") }
                val Other get() = Base
            }
        """.trimIndent()
        val screens = listOf("Icon(OpenTuneIcons.Used)", "Icon(OpenTuneIcons.Other)")
        assertEquals(listOf("Lonely"), unused(source, screens))
    }
}
