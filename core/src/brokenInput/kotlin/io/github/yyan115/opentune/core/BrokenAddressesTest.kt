package io.github.yyan115.opentune.core

import io.kotest.property.Arb
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Addresses that other apps hand to this one. An address that is no link of TIDAL is refused, and no address stops the app. */
class BrokenAddressesTest {
    private val links =
        arrayOf(
            "https://tidal.com/browse/track/77646169",
            "https://listen.tidal.com/album/77646168/track/77646169",
            "http://www.tidal.com/artist/7804/u",
            "https://tidal.com/playlist/1b418bb8-90a7-4f87-901d-707993838346",
            "https://tidal.com/mix/0013a4b5c6d7e8f9",
            "https://tidal.com/browse/video/1234?play=true#top"
        )

    @Test fun aLinkIsReadOrRefused() = runBlocking<Unit> {
        checkAll(
            Generated.cases(4_000),
            Arb.choice(Broken.texts(*links), Arb.string(0, 80))
        ) { address ->
            val link = try {
                TidalLink.parse(address)
            } catch (
                error: Throwable
            ) {
                throw AssertionError("${error.javaClass.name} for $address", error)
            }
            // What is read is a link again when it is written in the plain form, so the number holds nothing but the number.
            if (link !=
                null
            ) {
                assertEquals(
                    link,
                    TidalLink.parse(
                        "https://tidal.com/${link.type.name.lowercase()}/${link.id}"
                    )
                )
            }
        }
    }

    @Test fun aLinkOfAnotherSiteIsNeverRead() = runBlocking<Unit> {
        checkAll(Generated.cases(1_000), Arb.string(1, 30)) { text ->
            val host = text.filter { it.isLetterOrDigit() }
            assertNull(TidalLink.parse("https://tidal.com.x$host/track/1"))
            assertNull(TidalLink.parse("https://tidal.com@$host.example/track/1"))
        }
    }

    @Test fun aSignInCallbackIsReadOrRefused() = runBlocking<Unit> {
        checkAll(
            Generated.cases(4_000),
            Arb.choice(
                Broken.texts(
                    "tidal://login/auth?code=abc&state=def",
                    "tidal://login/auth?error=access_denied&state=def"
                ),
                Arb.string(0, 80)
            )
        ) { address ->
            try {
                if (SignInCallback.supported(address)) SignInCallback.parameters(address)
            } catch (
                error: Throwable
            ) {
                throw AssertionError("${error.javaClass.name} for $address", error)
            }
        }
    }
}
