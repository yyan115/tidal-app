package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Nothing of one account of TIDAL is left for the next one. Everything that the fake TIDAL sends
 * for an account carries a mark of it. The first listener uses everything that the app offers and
 * signs out, and the search then reads everything that the app holds in memory, everything that it
 * keeps on the device and everything that it sends. It knows no list of places, so it also finds a
 * mark in a place that is new. What stays on purpose is named in [WhatStays] with its reason.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class OtherAccountSearchTest {
    @get:Rule internal val nothingThrown = NothingThrown()

    private val phone = TwoAccounts()
    private val first = MarkedAccount.first
    private val second = MarkedAccount.second

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    private fun assertGone(moment: String, found: List<String>) = assertEquals(
        "Marks of the account that is gone, $moment",
        "",
        found.map(::ends).distinct().take(MOST).joinToString("\n")
    )

    @Test fun theSearchFindsTheAccountThatIsSignedIn() {
        phone.signIn(first)
        phone.useEverything(first)
        val found = phone.places(first, 0, another = true)
        val places = listOf(
            "In memory: model > MainViewModel.cloudFavorites",
            "In memory: model > MainViewModel.query",
            "AppState.opened",
            "PageUi.page",
            "Session.accessToken",
            "On the device: the table cloud_cache",
            "On the device: the table download_queue",
            "On the device: the preferences search",
            "On the device: the preferences private_session",
            "On the device: the bytes of shared_prefs/search.xml",
            "Sent: users/"
        )
        val missed = places.filter { place -> found.none { place in it } }
        assertEquals("Places that the search missed", emptyList<String>(), missed)
        assertGone("which never signed in", phone.places(second, 0, another = true))
    }

    @Test fun nothingOfAnAccountIsLeftForTheNextOne() {
        phone.signIn(first)
        phone.useEverything(first)
        var sent = phone.tidal.sent.size
        phone.signOut()
        assertGone("after the sign-out", phone.places(first, sent, another = false))
        phone.signIn(second)
        assertGone("after the next sign-in", phone.places(first, sent, another = true))
        phone.useEverything(second)
        assertGone("while the next listener is there", phone.places(first, sent, another = true))
        sent = phone.tidal.sent.size
        phone.signOut()
        phone.signIn(first)
        phone.useEverything(first)
        assertGone("after the first one came back", phone.places(second, sent, another = true))
    }

    /** A path can be long, and its start and its end say where it is. */
    private fun ends(path: String) = if (path.length > 2 * SIGNS) {
        "${path.take(SIGNS)} ... ${path.takeLast(SIGNS)}"
    } else {
        path
    }

    private companion object {
        const val MOST = 60
        const val SIGNS = 200
    }
}
