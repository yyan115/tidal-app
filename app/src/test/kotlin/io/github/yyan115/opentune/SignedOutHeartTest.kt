package io.github.yyan115.opentune

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.FormBody
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * The heart of a downloaded song can be tapped without an account, after a sign-out. What the
 * listener did then reaches their account at the next sign-in, and no account of another one.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SignedOutHeartTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val models = ViewModelStore()
    private lateinit var model: MainViewModel
    private val song = Track("231100", "Download", "Artist", localUri = "file:///d.flac")

    /** The ids of the saved songs that TIDAL holds, by the number of the account. */
    private val saved = ConcurrentHashMap<String, MutableSet<String>>()

    private fun savedBy(number: String) = saved.getOrPut(number) { ConcurrentHashMap.newKeySet() }

    /** TIDAL as far as a sign-in and the saved songs need it. */
    private fun answer(request: Request): String {
        val path = request.url.encodedPath
        val number = request.header("Authorization")?.removePrefix("Bearer token-").orEmpty()
        val tracks = "/users/$number/favorites/tracks"
        return when {
            path.endsWith("/token") -> {
                val form = request.body as FormBody
                val code = (0 until form.size).first { form.name(it) == "code" }.let(form::value)
                """{"access_token":"token-$code","refresh_token":"r","expires_in":3600}"""
            }

            path.endsWith("/sessions") -> """{"userId":$number,"countryCode":"US"}"""

            path.endsWith(tracks) && request.method == "POST" -> {
                val form = request.body as FormBody
                savedBy(number) += form.value(0)
                "{}"
            }

            "$tracks/" in path && request.method == "DELETE" -> {
                savedBy(number) -= path.substringAfterLast('/')
                "{}"
            }

            path.endsWith(tracks) -> {
                val items = savedBy(number).joinToString {
                    """{"item":{"id":$it,"title":"Song"}}"""
                }
                """{"items":[$items],"totalNumberOfItems":${savedBy(number).size}}"""
            }

            else -> """{"items":[],"totalNumberOfItems":0}"""
        }
    }

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        ReflectionHelpers.setField(
            app,
            "sessions\$delegate",
            lazyOf(
                SecureSessionStore(app) {
                    key
                }
            )
        )
        val http = app.http.newBuilder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(answer(chain.request()).toResponseBody(null)).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        model = MainViewModel(app)
        models.put("model", model)
        shadowOf(Looper.getMainLooper()).idle()
        app.library.saveDownload(song, "key")
    }

    @After fun close() = models.clear()

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun signIn(number: String) {
        val login = model.beginBrowserLogin()
        model.completeBrowserLogin("tidal://login/auth?code=$number&state=${login.state}")
        until("account $number and its library") {
            model.state.value.signedIn && !model.state.value.signingIn &&
                !model.state.value.syncing && model.state.value.playlists.isEmpty()
        }
        until("the end of the load") { !model.state.value.syncing }
    }

    private fun signOut() {
        model.signOut()
        until("signed out") { !model.state.value.signedIn }
        val forgotten = CoroutineScope(Dispatchers.IO).launch { app.account.settled() }
        until("the account is forgotten") { forgotten.isCompleted }
    }

    /** Whether the screens show the heart of the song. */
    private val shown get() = model.state.value.favorites.any { it.id == song.id }

    private fun tapTheHeart() {
        val before = shown
        model.favorite(song)
        until("the heart") { shown != before }
    }

    // Fixes: Hearts given while signed out undone at the next sign-in
    @Test fun aHeartGivenWhileSignedOutReachesTheAccountAtTheNextSignIn() {
        signIn("1")
        signOut()
        tapTheHeart()
        signIn("1")
        until("the song is saved at TIDAL") { song.id in savedBy("1") }
        until("the heart stays") { shown }
    }

    // Fixes the kind (table): Hearts given while signed out undone at the next sign-in
    @Test fun whatTheListenerDoesWithoutAnAccountGoesToTheirAccountAlone() {
        // Whether the song is saved before, and who signs in next.
        for ((number, savedBefore) in listOf("2" to false, "3" to true)) {
            val owner = "1$number"
            savedBy(owner).apply { if (savedBefore) add(song.id) else remove(song.id) }
            signIn(owner)
            until("the heart as TIDAL has it") { shown == savedBefore }
            signOut()
            // The screens read the library again after the sign-out.
            until("the heart as the sign-out left it") { shown == savedBefore }
            tapTheHeart()
            signIn(number)
            assertEquals(
                "Account $number gets nothing",
                emptySet<String>(),
                savedBy(number).toSet()
            )
            signOut()
            signIn(owner)
            until("the change of $owner arrived") { (song.id in savedBy(owner)) != savedBefore }
            until("the heart of $owner, saved before: $savedBefore") { shown != savedBefore }
            signOut()
        }
    }
}
