package io.github.yyan115.opentune

import android.os.Bundle
import java.lang.ref.Reference
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Reads every text that the objects of the app hold in memory. It starts at the objects that are
 * given to it and follows every field and every entry from there, so a field that is new needs no
 * entry in any list. Classes of Java and of Android are followed only when they hold objects of
 * the app, such as a list, a map or a bundle.
 *
 * [leaves] says which objects are not opened, such as a stand-in of a test.
 */
class HeldTexts(private val leaves: (Any) -> Boolean = { false }) {
    private class Step(val value: Any, val name: String, val before: Step?) {
        fun path(): String = generateSequence(this) { it.before }.map { it.name }
            .toList().asReversed().joinToString(" > ")
    }

    private val seen: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
    private val waiting = ArrayDeque<Step>()

    /** The path to every text below [roots] for which [matches] gives a text, with that text. */
    fun find(roots: Map<String, Any?>, matches: (String) -> String?): List<String> {
        val found = mutableListOf<String>()
        roots.forEach { (name, value) -> open(value, name, null) }
        while (waiting.isNotEmpty()) {
            val step = waiting.removeFirst()
            val text = textOf(step.value)
            if (text != null) {
                matches(text)?.let { found += "${step.path()}: $it" }
            } else {
                inside(step)
            }
        }
        return found
    }

    /** How many objects were read. */
    val count get() = seen.size

    private fun open(value: Any?, name: String, before: Step?) {
        if (value == null || value is Number || value is Boolean || value is Enum<*>) return
        if (value is Class<*> || value is ClassLoader || value is Thread || leaves(value)) return
        if (seen.add(value)) waiting += Step(value, name, before)
    }

    private fun textOf(value: Any): String? = when (value) {
        is CharSequence -> value.toString()
        is ByteArray -> String(value, Charsets.ISO_8859_1)
        is CharArray -> String(value)
        is android.net.Uri, is org.json.JSONObject, is org.json.JSONArray -> value.toString()
        else -> null
    }

    private fun inside(step: Step) {
        when (val value = step.value) {
            // What only a weak reference holds is not kept.
            is Reference<*> -> Unit

            is AtomicReference<*> -> open(value.get(), "value", step)

            is Array<*> -> value.forEachIndexed { place, item -> open(item, "[$place]", step) }

            is Map<*, *> -> copy(value.entries).forEach { (key, item) ->
                open(key, "key", step)
                open(item, "[$key]".take(NAME_SIGNS), step)
            }

            is Collection<*> -> copy(value).forEachIndexed { place, item ->
                open(item, "[$place]", step)
            }

            is Bundle -> value.keySet().forEach { key ->
                @Suppress("DEPRECATION")
                open(value.get(key), "[$key]", step)
            }

            else -> fields(value.javaClass).forEach { field ->
                open(read(field, value), "${value.javaClass.simpleName}.${field.name}", step)
            }
        }
    }

    /** The entries as they are now. Another thread can change a collection while it is read. */
    private fun <T> copy(items: Collection<T>): List<T> {
        for (attempt in 1..TRIES) {
            runCatching { ArrayList(items) }.onSuccess { return it }
        }
        return emptyList()
    }

    /** The objects that the classes [names] hold beside their instances. */
    fun ofClasses(names: Collection<String>, loader: ClassLoader): Map<String, Any?> = names
        .mapNotNull { name -> runCatching { Class.forName(name, false, loader) }.getOrNull() }
        .flatMap { type ->
            runCatching { type.declaredFields.toList() }.getOrDefault(emptyList())
                .filter { Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
                .map { "${type.name.substringAfterLast('.')}.${it.name}" to read(it, null) }
        }.toMap()

    private fun fields(type: Class<*>): List<Field> =
        generateSequence<Class<*>>(type) { it.superclass }.takeWhile { !foreign(it.name) }
            .flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }.toList()

    private fun read(field: Field, from: Any?): Any? = runCatching {
        field.isAccessible = true
        field.get(from)
    }.getOrNull()

    private fun foreign(name: String) = FOREIGN.any(name::startsWith)

    private companion object {
        const val NAME_SIGNS = 80
        const val TRIES = 5
        val FOREIGN = listOf(
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "android.", "com.android.", "dalvik.",
            "libcore.", "org.robolectric.", "org.junit."
        )
    }
}
