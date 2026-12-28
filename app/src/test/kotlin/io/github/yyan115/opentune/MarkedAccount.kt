package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * An account of TIDAL that does not exist, for the tests of two listeners on one phone. Every
 * text, number, cover, address and token that belongs to it carries a mark that occurs nowhere
 * else, so a search for the mark finds what the app holds of the account, wherever that is.
 *
 * [word] stands in every text. Every number of an item starts with [digits] and has nine digits.
 * Every identifier of a cover or a mix starts with [hex], which are eight hexadecimal digits.
 */
class MarkedAccount(val word: String, private val digits: String, private val hex: String) {
    /** The number of the account itself. */
    val number = digits + "99999"

    private val plain = Regex("(?i)$word|(?<![0-9])$digits[0-9]{5}(?![0-9])|$hex")
    private val encoded = inBase64(word)

    // Some files are named by the hash of a number, so the hashes are marks as well.
    private val hashes: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The first mark of this account in [text] with what stands around it, or null. */
    fun find(text: String): String? {
        val found = plain.find(text) ?: encoded.firstNotNullOfOrNull { it.find(text) }
            ?: hash.findAll(text).firstOrNull { it.value in hashes }
        return found?.range?.let {
            text.substring(maxOf(0, it.first - AROUND), minOf(text.length, it.last + AROUND))
                .map { sign -> if (sign in ' '..'~') sign else '.' }.joinToString("")
        }
    }

    /** The number of the item [number] of this account. */
    fun id(number: Long): Long =
        (digits + (number % ITEMS).toString().padStart(PLACES, '0')).toLong()
            .also { hashes += hashOf(it.toString()) }

    /** A copy of the answer [value] of TIDAL in which everything that names something is marked. */
    fun mark(value: Any?, key: String = ""): Any? = when (value) {
        is JSONObject -> JSONObject().also { copy ->
            value.keys().forEach { copy.put(it, mark(value.get(it), it)) }
        }

        is JSONArray -> JSONArray().also { copy ->
            for (place in 0 until value.length()) copy.put(mark(value.get(place), key))
        }

        is Number -> if ((key == "id" || key.endsWith("Id")) && value.toLong() >= ITEM_NUMBERS) {
            id(value.toLong())
        } else {
            value
        }

        is String -> text(value, key)

        else -> value
    }

    private fun text(value: String, key: String): String = when {
        value.isBlank() || format.matches(value) -> value

        key.endsWith("Path") || uuid.containsMatchIn(value) -> identifiers.replace(value) {
            if (it.value.contains('-')) {
                hex + it.value.drop(hex.length)
            } else {
                id(it.value.takeLast(PLACES).toLong()).toString()
            }
        }

        mix.matches(value) -> hex + value.drop(hex.length)

        value.startsWith("http") -> "$value?of=$word"

        key == "id" || key.endsWith("Id") -> "$value-$word"

        else -> value.lines().joinToString("\n") { if (it.isBlank()) it else "$it $word" }
    }

    private fun json(item: JSONObject) = mark(item) as JSONObject

    /** The song [number] of this account, made from the answer [real] of TIDAL for a song. */
    fun song(number: Int, real: JSONObject): JSONObject = json(
        JSONObject(
            real.toString()
        ).put("id", ITEM_NUMBERS + number).put("title", "Song $number")
    )

    fun track(number: Int, real: JSONObject): Track = JsonCodec.track(song(number, real))

    fun release(type: ReleaseType, real: JSONObject): Release = JsonCodec.release(json(real), type)

    companion object {
        private const val PLACES = 5
        private const val ITEMS = 100_000L

        /** The numbers from here on name items. A smaller one is a count or a kind. */
        private const val ITEM_NUMBERS = 10_000L
        private const val AROUND = 60
        private const val HASH_SIGNS = 32

        private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val identifiers = Regex("${uuid.pattern}|(?<![0-9a-f-])[0-9]{5,}(?![0-9a-f-])")
        private val mix = Regex("[0-9a-f]{20,}")
        private val hash = Regex("[0-9a-f]{$HASH_SIGNS}")

        private fun hashOf(id: String) = MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(HASH_SIGNS)

        /** Names of kinds, dates and colours, which the app reads and which name nothing. */
        private val format =
            Regex("[A-Z][A-Z0-9_]*|[a-z]+(_[a-z]+)+|[0-9]{4}-[0-9]{2}-[0-9]{2}.*|#[0-9a-fA-F]{6}")

        /** The three ways in which [word] can stand inside of a text in Base64. */
        private fun inBase64(word: String): List<Regex> = (0..2).map { shift ->
            val bytes = ByteArray(shift) + word.toByteArray()
            val whole = bytes.copyOf(bytes.size / 3 * 3)
            val text = Base64.getEncoder().encodeToString(whole)
            Regex(Regex.escape(text.drop(if (shift == 0) 0 else shift + 1)))
        }

        val first = MarkedAccount("Quillfern", "7142", "7142acc1")
        val second = MarkedAccount("Zephyrock", "8353", "8353acc2")
    }
}
