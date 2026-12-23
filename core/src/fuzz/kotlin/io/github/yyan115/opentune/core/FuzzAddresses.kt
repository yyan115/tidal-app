package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.DictionaryEntries
import com.code_intelligence.jazzer.junit.FuzzTest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * The addresses that other apps and the system hand to this one, and the address of a server that a
 * backup names. The readers refuse an address that they cannot use and declare no failure.
 */
class FuzzAddresses {
    @DictionaryEntries(
        "https://",
        "http://",
        "tidal.com",
        "listen.tidal.com",
        "/browse",
        "/track/",
        "/album/",
        "/artist/",
        "/playlist/",
        "/mix/",
        "/video/",
        "?",
        "#",
        "@",
        "%",
        "[",
        "/u"
    )
    @FuzzTest
    fun tidalLink(address: ByteArray?) = Reader.readingText(address) {
        val link = TidalLink.parse(it)
        // A link that was read is a link again in the plain form, so its number holds only the
        // number.
        if (link != null) {
            assertEquals(
                link,
                TidalLink.parse("https://tidal.com/${link.type.name.lowercase()}/${link.id}")
            )
        }
    }

    @DictionaryEntries(
        "tidal://login/auth",
        "?code=",
        "&state=",
        "error=",
        "#",
        "@",
        "%"
    )
    @FuzzTest
    fun signInCallback(address: ByteArray?) = Reader.readingText(address) {
        if (SignInCallback.supported(it)) SignInCallback.parameters(it) else null
    }

    @DictionaryEntries(
        "http://",
        "https://",
        "[",
        "]",
        ":",
        "@",
        "%",
        "/"
    )
    @FuzzTest
    fun scrobbleServer(text: ByteArray?) = Reader.readingText(text) {
        ScrobbleServer.address(it)?.let { address -> assertNotNull(address.toHttpUrlOrNull()) }
        ScrobbleServer.restored(ScrobbleServer.DEFAULT, it)
    }

    @DictionaryEntries(
        "content://",
        "/tree/",
        "/document/",
        "%3A",
        "%2F",
        "+",
        "%",
        ":"
    )
    @FuzzTest
    fun documentKey(uri: ByteArray?) = Reader.readingText(uri) {
        val _ = DocumentKey.of(it)
        val _ = DocumentKey.treeLocation(it)
        val _ = DocumentKey.location(it)
        DocumentKey.fromPath("primary", it, it)
    }
}
