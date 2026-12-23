package io.github.yyan115.opentune

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/**
 * A store of keys under the name of the Android Keystore, which the unit tests do not have. With
 * it the app keeps its session and its other secrets encrypted in a file, as it does on a phone.
 * It holds the one key of the app until [install] is called again.
 */
object KeysOfTheTest {
    private const val STORE = "AndroidKeyStore"

    @Volatile private var key: SecretKey? = null

    fun install() {
        key = null
        Security.removeProvider(STORE)
        Security.addProvider(Store())
    }

    fun remove() = Security.removeProvider(STORE)

    /** Loses the key, as a phone does after some changes of its lock screen. */
    fun lose() {
        key = null
    }

    class Store : Provider(STORE, 1.0, "Keys for the unit tests") {
        init {
            put("KeyStore.$STORE", Keys::class.java.name)
            put("KeyGenerator.AES", Generator::class.java.name)
        }
    }

    class Generator : KeyGeneratorSpi() {
        override fun engineInit(random: SecureRandom?) = Unit
        override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
        override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
        override fun engineGenerateKey(): SecretKey =
            KeyGenerator.getInstance("AES", "SunJCE").generateKey().also { key = it }
    }

    class Keys : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key? = key
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String?): Certificate? = null
        override fun engineGetCreationDate(alias: String?): Date? = null
        override fun engineSetKeyEntry(
            alias: String?,
            key: Key?,
            password: CharArray?,
            chain: Array<out Certificate>?
        ) = Unit
        override fun engineSetKeyEntry(
            alias: String?,
            key: ByteArray?,
            chain: Array<out Certificate>?
        ) = Unit
        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
        override fun engineDeleteEntry(alias: String?) = Unit
        override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
        override fun engineContainsAlias(alias: String?) = key != null
        override fun engineSize() = if (key == null) 0 else 1
        override fun engineIsKeyEntry(alias: String?) = key != null
        override fun engineIsCertificateEntry(alias: String?) = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
    }
}
