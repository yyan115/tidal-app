package io.github.yyan115.opentune.core

import java.text.Normalizer

/**
 * Whether one of [fields] holds [query], as a search of the songs on the device asks it. Capital
 * letters, the accents of Latin letters and spaces around the query make no difference, so that
 * what a keyboard types finds the name as it is written.
 */
fun matchesSearch(query: String, vararg fields: String): Boolean {
    val wanted = query.trim()
    // Most names are found as they are, and only the others are taken apart.
    if (fields.any { it.contains(wanted, ignoreCase = true) }) return true
    val plain = plainLetters(wanted)
    return fields.any { plainLetters(it).contains(plain, ignoreCase = true) }
}

/** Letters that no rule of Unicode takes apart, as a keyboard of another language types them. */
private val PLAIN = mapOf(
    'ø' to "o",
    'Ø' to "O",
    'ł' to "l",
    'Ł' to "L",
    'đ' to "d",
    'Đ' to "D",
    'ħ' to "h",
    'Ħ' to "H",
    'ı' to "i",
    'æ' to "ae",
    'Æ' to "AE",
    'œ' to "oe",
    'Œ' to "OE",
    'ß' to "ss",
    '’' to "'"
)

/**
 * [text] without the accents of its Latin letters. A mark of another script belongs to its letter,
 * as in Japanese, and stays.
 */
private fun plainLetters(text: String): String {
    if (text.all { it.code < 128 }) return text
    val apart = Normalizer.normalize(text, Normalizer.Form.NFD)
    val kept = StringBuilder(apart.length)
    var latin = false
    for (sign in apart) {
        val mark = Character.getType(sign) == Character.NON_SPACING_MARK.toInt()
        if (!mark) latin = Character.UnicodeScript.of(sign.code) == Character.UnicodeScript.LATIN
        if (!mark || !latin) kept.append(PLAIN[sign] ?: sign)
    }
    return Normalizer.normalize(kept, Normalizer.Form.NFC)
}
