package io.github.yyan115.opentune

/** The name of the function that holds the character at [index] of [code]. */
internal fun functionAround(code: String, index: Int): String =
    Regex("""(?m)^(?:@?\w+ )*fun (?:\w+\.)?(\w+)\(""")
        .findAll(code.substring(0, index)).lastOrNull()?.groupValues?.get(1).orEmpty()

/** The calls whose blocks are open at [index] of [code], from the inside to the outside. */
internal fun blocksAround(code: String, index: Int): List<String> {
    val blocks = mutableListOf<String>()
    var depth = 0
    for (i in index - 1 downTo 0) {
        if (code[i] == '}') depth++
        if (code[i] == '{' && --depth < 0) {
            depth = 0
            blocks += callBefore(code, i)
        }
    }
    return blocks
}

/** A block, as [blocksAround] gives it, that runs once for each entry of something. */
internal val loopBlock =
    Regex("""^(?:(?:for|while) \(|(?:forEach|onEach|map|flatMap|repeat|times)\w*\b)""")

private val keyword = Regex("""\b(?:for|while|if|when|catch) $""")

/** The call or the keyword that the block at [open] belongs to, with what is in its brackets. */
private fun callBefore(code: String, open: Int): String {
    val end = code.substring(0, open).trimEnd().length
    var start = end
    var depth = 0
    while (start > 0) {
        val sign = code[start - 1]
        if (sign == ')') depth++
        if (sign == '(') depth--
        val inTheName = sign.isLetterOrDigit() || sign in "_()"
        if (depth < 0 || (depth == 0 && !inTheName)) break
        start--
    }
    val before = if (code.startsWith("(", start)) code.substring(0, start).takeLast(7) else ""
    return keyword.find(before)?.value.orEmpty() + code.substring(start, end)
}
