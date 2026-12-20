package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault

/**
 * Waits for the line of [fault] that the app wrote since [since], a time of the clock, and returns its words. A test of a fault causes it in the
 * real app and reads its line: the app writes every fault, and no test writes one itself, see `FaultCoverageRulesTest`. The app works on its own while a
 * test runs, and what it does can fail in the same way for another reason. [holds] then names the line that the test caused.
 */
@UnstableApi
fun OpenTuneApp.faultLine(
    fault: Fault,
    since: Long,
    timeoutMs: Long = 25_000,
    holds: (String) -> Boolean = { true }
): String {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        debugLog.entries().lastOrNull {
            it.at >= since && it.category == DebugLog.Category.ERROR &&
                (it.text == fault.text || it.text.startsWith("${fault.text}: ")) &&
                holds(it.text)
        }
            ?.let { return it.text }
        Thread.sleep(100)
    }
    val written = debugLog.entries().filter {
        it.at >= since
    }.joinToString(" | ") { "${it.category} ${it.text}" }
    throw AssertionError(
        "No line of \"${fault.text}\" since the test began. Lines since then: ${written.take(3000)}"
    )
}

/** The words of [line] after the text of its fault and before the description of its cause, such as "songs to add". */
fun detailOf(fault: Fault, line: String): String = line.removePrefix("${fault.text}: ")
