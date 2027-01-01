package io.github.yyan115.opentune.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.PkceLogin
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.random.Random
import org.json.JSONObject

/**
 * Keeps the account session and other secrets encrypted with a key of the Android Keystore.
 * [keySource] replaces the key of the keystore in a test.
 */
class SecureSessionStore(context: Context, private val keySource: (() -> SecretKey)? = null) :
    SessionStore {
    private val preferences = context.getSharedPreferences("private_session", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext
    private val alias = "opentune.session.v1"
    private val session = CachedSession(object : CachedSession.Storage {
        override fun load() = loadSession()

        override fun save(session: Session) = saveSession(session)

        override fun remove() = preferences.edit().remove("session").apply()
    })

    @Synchronized private fun key(): SecretKey {
        keySource?.let { return it() }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(
                        KeyProperties.BLOCK_MODE_GCM
                    ).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build()
            )
        }.generateKey()
    }

    /** Writes [value], and with it in the same step what [with] changes. */
    @Synchronized private fun writeEncrypted(
        name: String,
        value: String,
        with: SharedPreferences.Editor.() -> Unit = {}
    ) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key())
        }
        val result = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val change = preferences.edit()
        change.putString(name, Base64.encodeToString(result, Base64.NO_WRAP))
        change.with()
        check(change.commit()) { "The account session could not be saved." }
    }

    /** A stored value: its text, nothing stored, or a value that cannot be read at the moment. */
    private sealed interface Stored {
        class Value(val text: String) : Stored
        data object Missing : Stored
        data object Unavailable : Stored
    }

    /**
     * Reads and decrypts a stored value. A value that is damaged, or that was encrypted with a key
     * that no longer exists, can never be read, so it is removed. Any other failure, such as a
     * keystore that is busy, can pass. The value then stays, and a later read tries again.
     */
    @Synchronized private fun load(name: String): Stored {
        val stored = preferences.getString(name, null) ?: return Stored.Missing
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            }
            Stored.Value(cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8))
        } catch (error: Exception) {
            // A failure of the keystore or of the cipher names no secret, so its message goes into
            // the log.
            appContext.logFault(
                Fault.SESSION_UNREADABLE,
                "$name, ${if (unreadableForGood(error)) "removed" else "read again later"}",
                error
            )
            if (!unreadableForGood(error)) return Stored.Unavailable
            preferences.edit().remove(name).apply()
            Stored.Missing
        }
    }

    private fun readEncrypted(name: String): String? = (load(name) as? Stored.Value)?.text

    override fun read(): Session? = session.read()

    /** Whether a session is stored, also one that cannot be read at the moment. */
    val storesSession get() = preferences.contains("session")

    override fun write(session: Session) = this.session.write(session)

    override fun clear() = session.clear()

    /** The stored session, or null after a failure that can pass. */
    private fun loadSession(): CachedSession.Stored? {
        val stored = load("session")
        if (stored == Stored.Unavailable) return null
        val session = (stored as? Stored.Value)?.text?.let { text ->
            try {
                val value = JSONObject(text)
                Session(
                    value.getString("accessToken"),
                    value.getString("refreshToken"),
                    value.getLong("expiresAt"),
                    value.optString("userId"),
                    value.optString("country", "US")
                )
            } catch (error: Exception) {
                // The message of a JSON failure can quote the text, which holds the tokens, so only
                // the kind of the failure is written.
                appContext.logFault(
                    Fault.SESSION_UNREADABLE,
                    "session fields: ${error.javaClass.simpleName}"
                )
                null
            }
        }
        return CachedSession.Stored(session)
    }

    private fun saveSession(session: Session) = writeEncrypted(
        "session",
        JSONObject().apply {
            put("accessToken", session.accessToken)
            put("refreshToken", session.refreshToken)
            put("expiresAt", session.expiresAt)
            put("userId", session.userId)
            put("country", session.country)
        }.toString()
    )

    fun savePkce(login: PkceLogin) = writeEncrypted(
        "pending_pkce",
        JSONObject().apply {
            put("url", login.authorizationUrl)
            put("verifier", login.verifier)
            put("state", login.state)
            put("unique", login.uniqueKey)
            put("expiresAt", login.expiresAt)
        }.toString()
    )

    fun pendingPkce(): PkceLogin? = readEncrypted("pending_pkce")?.let { text ->
        runCatching {
            val json = JSONObject(text)
            PkceLogin(
                json.getString("url"),
                json.getString("verifier"),
                json.getString("state"),
                json.getString("unique"),
                json.getLong("expiresAt")
            )
                .takeIf { it.expiresAt > System.currentTimeMillis() }
        }.onFailure {
            appContext.logFault(
                Fault.SESSION_UNREADABLE,
                "pending sign-in: ${it.javaClass.simpleName}"
            )
        }.getOrNull()
    }

    fun clearPkce() {
        preferences.edit().remove("pending_pkce").apply()
    }

    /** The note of a sign-out that has not come to its end, see SignOutNote, or null. */
    fun signOutNote(): String? = preferences.getString("sign_out", null)

    /** Keeps the note of a sign-out, or removes it for null. False when the storage refuses. */
    fun noteSignOut(note: String?): Boolean {
        val change = preferences.edit()
        if (note == null) change.remove("sign_out") else change.putString("sign_out", note)
        return change.commit()
    }

    /** The number of the last sign-in, see SignOutNote, or 0 when there is none. */
    fun signInNumber(): Long = preferences.getLong("sign_in", 0)

    /** Gives a sign-in that begins a number of its own. False when the storage refuses. */
    fun numberSignIn(): Boolean {
        val before = signInNumber()
        val number = Random.nextLong(1, Long.MAX_VALUE)
        val written = preferences.edit().putLong("sign_in", number).commit()
        // Android keeps the new number in memory although its write failed.
        if (!written) preferences.edit().putLong("sign_in", before).apply()
        return written
    }

    /**
     * The ListenBrainz login that waits, switched off, because nobody can say whose it is, or null.
     * It tells that login from another, see Scrobbler.hold.
     */
    var heldLogin: String?
        get() = preferences.getString("scrobble_held", null)
        set(login) {
            val change = preferences.edit()
            if (login == null) {
                change.remove("scrobble_held")
            } else {
                change.putString("scrobble_held", login)
            }
            change.apply()
        }

    /** Whether a login waits, see [heldLogin]. */
    val loginHeld: Boolean get() = heldLogin != null

    /** Whether a ListenBrainz token is stored, also one that cannot be read at the moment. */
    val storesScrobbleToken: Boolean get() = preferences.contains("scrobble_token")

    /** The ListenBrainz user token. It is stored encrypted like the TIDAL session. */
    fun scrobbleToken(): String? = readEncrypted("scrobble_token")?.takeIf(String::isNotBlank)

    /**
     * The server that the ListenBrainz token was entered for, or null for a token of an earlier
     * version, whose server is in the settings.
     */
    val scrobbleServer: String? get() = preferences.getString("scrobble_server", null)

    /**
     * Stores the token and the server that it was entered for in one step, so that a token never
     * meets the server before it. Without a token both go.
     */
    fun setScrobbleToken(token: String, server: String? = null) {
        if (token.isBlank()) {
            preferences.edit().remove("scrobble_token").remove("scrobble_server").apply()
        } else {
            writeEncrypted("scrobble_token", token.trim()) {
                if (server == null) {
                    remove("scrobble_server")
                } else {
                    putString("scrobble_server", server)
                }
            }
        }
    }

    companion object {
        /**
         * Whether a stored value can never be read: its text is damaged, or its key is gone or no
         * longer valid.
         */
        internal fun unreadableForGood(error: Exception): Boolean =
            error is IllegalArgumentException || error is AEADBadTagException ||
                error is KeyPermanentlyInvalidatedException
    }

    fun identity(): ClientIdentity {
        fun decode(value: String) = String(Base64.decode(value, Base64.DEFAULT), Charsets.UTF_8)
        return ClientIdentity(
            decode(decode("TmtKRVUxSmtjRXM=") + decode("NWFIRkZRbFJuVlE9PQ==")),
            decode(
                decode("ZUdWMVVHMVpOMjVpY0ZvNVNVbGlURUZqVVQ=") +
                    decode("a3pjMmhyWVRGV1RtaGxWVUZ4VGpaSlkzTjZhbFJIT0QwPQ==")
            )
        )
    }
}
