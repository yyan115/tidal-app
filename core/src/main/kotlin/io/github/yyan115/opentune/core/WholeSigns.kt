package io.github.yyan115.opentune.core

/**
 * The first [count] chars of the text, or fewer when the cut would fall inside a pair of chars
 * that make one sign, such as an emoji. A sign is never cut into a half that is no sign.
 */
fun String.takeWholeSigns(count: Int): String {
    require(count >= 0) { "Requested char count $count is less than zero." }
    if (count >= length) return this
    val insidePair = count > 0 && this[count - 1].isHighSurrogate() && this[count].isLowSurrogate()
    return substring(0, if (insidePair) count - 1 else count)
}

/** The last [count] chars of the text, or fewer when the cut would fall inside a pair. */
fun String.takeLastWholeSigns(count: Int): String {
    require(count >= 0) { "Requested char count $count is less than zero." }
    if (count >= length) return this
    val start = length - count
    val insidePair = count > 0 && this[start].isLowSurrogate() && this[start - 1].isHighSurrogate()
    return substring(if (insidePair) start + 1 else start)
}
