package io.github.yyan115.opentune.data

/**
 * The words for what changed between two sets of stored settings, one line for each. Every setting that is stored takes part, so a new one needs
 * nothing here. The value of a text is shown only for the texts that are choices of the app. Any other text, such as an address of a server or a
 * folder, can name the listener and is only said to have changed.
 */
object SettingsLog {
    private val choices =
        setOf(
            "quality",
            "mobileQuality",
            "theme",
            "normalization",
            "equalizerLevels",
            "equalizerCustom"
        )

    fun changes(before: Map<String, Any>, after: Map<String, Any>): List<String> =
        after.keys.filter {
            before[it] !=
                after[it]
        }.map { name ->
            val old = before[name]
            val new = after.getValue(name)
            if (new is String &&
                name !in choices
            ) {
                "$name changed"
            } else {
                "$name: ${shown(old)} to ${shown(new)}"
            }
        }

    private fun shown(value: Any?) = when {
        value == null || value == "" -> "none"
        value is Boolean -> if (value) "on" else "off"
        else -> value.toString()
    }
}
