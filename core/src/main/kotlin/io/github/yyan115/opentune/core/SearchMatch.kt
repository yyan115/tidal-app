package io.github.yyan115.opentune.core

import java.text.Normalizer

/**
 * What the listener looks for in the names on the device, made ready once and then compared with
 * many entries. Capital letters, the accents of Latin letters and spaces around the query make no
 * difference, so that what a keyboard types finds a name as it is written.
 */
class SearchWords(query: String) {
    private val wanted = searchForm(query.trim())

    /** The query with its signs as they were typed, where that is something else. */
    private val typed = withoutCapitals(query.trim()).takeIf { it != wanted }

    /** Whether one of the names in [searchText], see [Track.searchText], holds the query. */
    fun matches(searchText: String) =
        searchText.contains(wanted) || (typed != null && searchText.contains(typed))
}

/**
 * [names] as a search compares them, one line each. A search field has one line, so that a query
 * cannot run from one name into the next. A name that is stored with its signs apart from their
 * letters, as a Mac writes a file name, stands here a second time as it is, so that a search for a
 * part of it finds it.
 */
internal fun searchText(vararg names: String): String = names.joinToString("\n") { name ->
    val plain = searchForm(name)
    if (Normalizer.isNormalized(name, Normalizer.Form.NFC)) {
        plain
    } else {
        plain + "\n" + withoutCapitals(name)
    }
}

/** [text] as it is compared: without the accents of its Latin letters and without capitals. */
private fun searchForm(text: String): String = withoutCapitals(plainLetters(text))

private fun withoutCapitals(text: String): String {
    var folded: CharArray? = null
    for (place in text.indices) {
        // As Kotlin compares two signs without their case.
        val sign = text[place].uppercaseChar().lowercaseChar()
        if (sign != text[place]) {
            val signs = folded ?: text.toCharArray().also { folded = it }
            signs[place] = sign
        }
    }
    return folded?.concatToString() ?: text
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
    'ẞ' to "SS",
    '’' to "'"
)

/** Signs that belong to the letter before them or join it, by their category. */
private val MARKS = setOf(
    CharCategory.NON_SPACING_MARK,
    CharCategory.COMBINING_SPACING_MARK,
    CharCategory.ENCLOSING_MARK
)

/** The parts of a Korean syllable, which join into one sign. */
private val KOREAN_PARTS = listOf(0x1100..0x11FF, 0xA960..0xA97F, 0xD7B0..0xD7FF)

/**
 * The plain form of each sign that stands alone, by its code, once it has been asked for. It is
 * empty for a sign that joins or belongs to the signs around it.
 */
private val PLAIN_SIGNS = arrayOfNulls<String>(Char.MAX_VALUE.code + 1)

private fun joins(sign: Char) =
    sign.isSurrogate() || sign.category in MARKS || KOREAN_PARTS.any { sign.code in it }

private fun plainSign(sign: Char): String = PLAIN_SIGNS[sign.code]
    ?: (if (joins(sign)) "" else plainTogether(sign.toString()))
        .also { PLAIN_SIGNS[sign.code] = it }

/**
 * [text] without the accents of its Latin letters, and [text] itself when that changes nothing. A
 * search of thousands of songs asks this for every name at every key, so a sign is worked out once
 * and a name is read once. Only a text with signs that join or belong to each other is worked out
 * as a whole.
 */
internal fun plainLetters(text: String): String {
    var changed: StringBuilder? = null
    for (place in text.indices) {
        val sign = text[place]
        val plain = plainSign(sign)
        if (plain.isEmpty()) return plainTogether(text).let { if (it == text) text else it }
        if (changed == null && (plain.length != 1 || plain[0] != sign)) {
            changed = StringBuilder(text.length).append(text, 0, place)
        }
        changed?.append(plain)
    }
    return changed?.toString() ?: text
}

/**
 * [text] without the accents of its Latin letters, worked out as a whole. A mark of another script
 * belongs to its letter, as in Japanese, and stays.
 */
internal fun plainTogether(text: String): String {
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
