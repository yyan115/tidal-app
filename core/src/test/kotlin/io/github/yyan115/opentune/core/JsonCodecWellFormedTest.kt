package io.github.yyan115.opentune.core

import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every function of the codec that gives a text for storage (named encode... or store...) gives it
 * well formed: a half of a sign, such as the first half of an emoji, is the sign for an unreadable
 * one. A new function that gives a text is called here with a title that ends in half an emoji,
 * and it fails when the text keeps the half. A parameter of a type that is not known here fails
 * the test too, so that the function is added to it.
 */
class JsonCodecWellFormedTest {
    private val half = Character.toChars(0x1F600).first()
    private val title = "ends in half $half"
    private val track = Track("1", title, title, title, tags = listOf(title))
    private val release = Release(
        "1",
        title,
        title,
        subtitle = title,
        type = ReleaseType.ALBUM,
        description = title,
        tags = listOf(title)
    )

    private fun argument(type: Class<*>, generic: String): Any = when {
        type == Track::class.java -> track
        type == Release::class.java -> release
        type == List::class.java && generic.contains("Track") -> listOf(track)
        type == List::class.java && generic.contains("Release") -> listOf(release)
        else -> throw AssertionError("Give the parameter $type ($generic) a value in this test")
    }

    @Test fun everyTextThatTheCodecGivesIsWellFormed() {
        val functions = JsonCodec.javaClass.declaredMethods.filter {
            Modifier.isPublic(it.modifiers) && it.returnType == String::class.java &&
                (it.name.startsWith("encode") || it.name.startsWith("store"))
        }
        assertTrue("The functions are not found: $functions", functions.size >= 3)
        for (function in functions) {
            val arguments = function.parameterTypes.indices.map {
                argument(function.parameterTypes[it], function.genericParameterTypes[it].toString())
            }
            val text = function.invoke(JsonCodec, *arguments.toTypedArray()) as String
            assertEquals("${function.name} gives a half of a sign", text.wellFormed(), text)
        }
    }
}
