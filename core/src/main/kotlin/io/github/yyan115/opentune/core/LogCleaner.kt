package io.github.yyan115.opentune.core

/** Takes out of a line of the debug log what could name the listener, their files or their account. */
object LogCleaner {
    private val rules = listOf(
        // Sign-in values, whatever their length.
        Regex("(?i)(bearer|token|code|secret|password|authorization)([=: ]+)[^\\s&,;]+") to "$1$2<removed>",
        Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}") to "<email>",
        // The files and folders of the listener.
        Regex("(?i)(content|file):/+[^\\s\"']+") to "<file>",
        Regex("(/storage|/sdcard|/data|/mnt)(/[^\\n\"':]*)+") to "<file>",
        // The address of a request keeps its host. Its path and parameters can hold identifiers.
        Regex("(?i)\\b(https?)://([^/\\s\"']+)(/[^\\s\"']*)?") to "$1://$2",
        // Long runs with digits in them are keys and identifiers. The names of error codes have no digits.
        Regex("(?=(?:[A-Za-z_-]*[0-9]){2})[A-Za-z0-9_-]{32,}") to "<removed>",
    )

    fun clean(line: String): String = rules.fold(line) { text, (pattern, replacement) -> pattern.replace(text, replacement) }
}
