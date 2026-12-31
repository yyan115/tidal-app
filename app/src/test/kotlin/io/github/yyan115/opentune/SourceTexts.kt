package io.github.yyan115.opentune

import java.io.File

/** The Kotlin files of the screens, each with its text. */
internal fun screenSources(): Map<String, String> =
    File("src/main/kotlin/io/github/yyan115/opentune").walkTopDown()
        .filter { it.extension == "kt" }
        .associate { it.name to it.readText() }
