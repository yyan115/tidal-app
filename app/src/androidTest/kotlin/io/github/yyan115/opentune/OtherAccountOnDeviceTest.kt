package io.github.yyan115.opentune

import android.app.NotificationManager
import android.app.UiAutomation
import android.content.ComponentName
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Nothing of one account of TIDAL is left for the next listener on a phone: on the screens, in the
 * player and its notification, in a car, in the memory of the app and in its files. Everything that
 * the fake TIDAL sends for an account carries a mark of it, also the covers and the audio, and the
 * test looks for the marks of the first account everywhere after it signed out.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OtherAccountOnDeviceTest {
    private val first = MarkedAccount.first
    private val second = MarkedAccount.second
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val tidal = MarkedTidal(listOf(first, second), app.sessions) { name ->
        instrumentation.context.assets.open(name).bufferedReader().use { it.readText() }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    /** Puts the fake TIDAL and the rest of an internet with marks in place for the app. */
    private val world = object : ExternalResource() {
        private val before = mutableListOf<() -> Unit>()

        override fun before() {
            val audio = instrumentation.context.assets.open("music-clip.flac")
                .use { it.readBytes() }
            val internet = app.http.newBuilder().addInterceptor { chain ->
                val request = chain.request()
                tidal.keep(request)
                val address = request.url.toString()
                val body = when (request.url.host) {
                    "audio.invalid" -> audio
                    "resources.tidal.com" -> picture(address)
                    "listens.invalid" -> "{}".toByteArray()
                    else -> null
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(if (body == null) 404 else 200).message("Answer")
                    .body((body ?: ByteArray(0)).toResponseBody(null)).build()
            }.build()
            replace(app, "http", internet)
            replace(app.sources, "streamingHttp", internet)
            replace(
                app.sources,
                "upstream",
                DefaultDataSource.Factory(app, OkHttpDataSource.Factory(internet))
            )
            SingletonImageLoader.setUnsafe(
                ImageLoader.Builder(app).components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { internet }))
                }.build()
            )
            app.replaceTidal(tidal.client)
            app.settings.update {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    setupShown = true,
                    downloadOnWifi = false
                )
            }
            runBlocking { tidal.signIn(first) }
        }

        /** Gives a part that the app makes when it first needs it another [value]. */
        private fun replace(owner: Any, name: String, value: Any) {
            val field = owner.javaClass.getDeclaredField("$name\$delegate")
            field.isAccessible = true
            val present = field.get(owner)
            field.set(owner, lazyOf(value))
            before += { field.set(owner, present) }
        }

        /** A picture whose bytes name its address behind the picture itself. */
        private fun picture(address: String): ByteArray {
            val bytes = ByteArrayOutputStream()
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, bytes)
            return bytes.toByteArray() + address.toByteArray()
        }

        override fun after() {
            before.forEach { it() }
            app.replaceTidal(null)
            app.sessions.clear()
            app.sessions.clearPkce()
            app.sessions.setScrobbleToken("")
            app.settings.update { it.copy(scrobble = false) }
            app.library.clearHistory()
            app.library.changeListener("9")
            SingletonImageLoader.get(app).diskCache?.clear()
            SingletonImageLoader.reset()
        }
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(LibraryCleanup())
        .around(EmptyDownloadQueue()).around(EmptyPlayer()).around(world).around(screen)

    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val pages get() = ViewModelProvider(screen.activity)[PagesViewModel::class.java]

    private fun text(id: Int) = screen.activity.getString(id)

    // What the first listener does.

    private fun useTheApp(account: MarkedAccount) {
        val songs = (1..3).map { tidal.track(account, it) }
        waitForTheLibrary(account)
        screen.runOnIdle {
            model.search("gift ${account.word}")
            model.rememberSearch("gift ${account.word}")
            model.saveScrobbling(true, "https://listens.invalid", "token-${account.word}")
            pages.load(PageRoute.artist(account.id(1).toString()))
            model.play(songs, source = "List of ${account.word}", shuffle = false)
            model.download(tidal.track(account, 4))
        }
        screen.waitUntil(20_000) { model.state.value.playback.playing }
        screen.runOnIdle {
            model.loadLyrics()
            model.showCredits("track", songs[0].id, songs[0].title)
        }
        screen.waitUntil(20_000) { model.state.value.lyrics != null }
        screen.runOnIdle { model.dismissCredits() }
        screen.waitUntil(30_000) { app.library.get(tidal.track(account, 4).id)?.onDevice == true }
        drive()
    }

    private fun waitForTheLibrary(account: MarkedAccount) = screen.waitUntil(30_000) {
        val state = model.state.value
        !state.syncing && state.artists.any { account.find(it.title) != null }
    }

    /** Opens the main screens and gives everything that each of them shows or says. */
    private fun tour(): Map<String, List<String>> = buildMap {
        if (screen.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()) {
            screen.onNodeWithContentDescription(text(R.string.action_back)).performClick()
            screen.waitForIdle()
        }
        for (place in listOf("home", "search", "library", "device")) {
            screen.onNodeWithTag("nav-$place").performClick()
            screen.waitForIdle()
            put(place, shown())
        }
        screen.onNodeWithTag("nav-library").performClick()
        val filters =
            listOf(R.string.label_albums, R.string.label_artists, R.string.label_playlists)
        for (filter in filters.map(::text)) {
            screen.onAllNodes(hasText(filter) and hasClickAction()).onFirst().performClick()
            screen.waitForIdle()
            put("library, $filter", shown())
        }
        if (screen.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()) {
            screen.onNodeWithTag("mini-player").performClick()
            screen.waitUntilDisplayed(androidx.compose.ui.test.hasTestTag("player-title"))
            put("player", shown())
            screen.onNodeWithContentDescription(text(R.string.player_close)).performClick()
            screen.waitForIdle()
        }
    }

    /** Every property of every node of every window of the app, such as its text and its name. */
    private fun shown(): List<String> = buildList {
        fun walk(node: SemanticsNode) {
            node.config.forEach { (key, value) -> add("${key.name}: $value") }
            node.children.forEach(::walk)
        }
        screen.onAllNodes(isRoot()).fetchSemanticsNodes().forEach(::walk)
    }

    private fun signOutInSettings() {
        screen.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
        screen.onNode(hasText(text(R.string.settings_connected)) and hasClickAction())
            .performClick()
        screen.waitUntilDisplayed(hasText(text(R.string.signout_confirm)))
        val before = app.account.forgotten.value
        screen.onNodeWithText(text(R.string.signout_confirm)).performClick()
        screen.waitUntil(30_000) { app.account.forgotten.value > before }
        screen.waitForIdle()
    }

    private fun signIn(account: MarkedAccount) {
        val login = screen.runOnIdle { model.beginBrowserLogin() }
        screen.runOnIdle {
            model.completeBrowserLogin(
                "tidal://login/auth?code=${account.word}&state=${login.state}"
            )
        }
        waitForTheLibrary(account)
    }

    // Where the marks can be.

    /** The lists that a car reads, with the lists in them, and what it holds of the player. */
    private fun drive(): List<String> {
        val context = instrumentation.targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val car = MediaBrowser.Builder(context, token).buildAsync().get(20, TimeUnit.SECONDS)
        fun children(list: String) = screen.runOnIdle { car.getChildren(list, 0, 50, null) }
            .get(20, TimeUnit.SECONDS).value.orEmpty()
        return try {
            val lists = BrowseTree.LISTS.flatMap(::children)
            val inside = lists.filter { it.mediaMetadata.isBrowsable == true }
                .flatMap { children(it.mediaId) }
            val titles = (lists + inside).map { "${it.mediaId} ${it.mediaMetadata.title}" }
            titles + HeldTexts().find(mapOf("the player" to told(car))) { it }
        } finally {
            screen.runOnIdle { car.release() }
        }
    }

    /**
     * Everything that the player tells the car, which is more than a car shows. The car of this
     * test runs in the process of the app, so the rest of its objects belong to the player.
     */
    private fun told(car: MediaBrowser): Any? {
        var found: Any? = car
        for (name in listOf("impl", "playerInfo")) {
            val owner = checkNotNull(found)
            found = generateSequence<Class<*>>(owner.javaClass) { it.superclass }
                .firstNotNullOf { type ->
                    type.declaredFields.firstOrNull { it.name == name }
                }.apply { isAccessible = true }.get(owner)
        }
        return found
    }

    /** What Android shows of the app outside of it, and what it keeps of the player. */
    private fun outside(): List<String> {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or
                android.accessibilityservice.AccessibilityServiceInfo
                    .FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val notifications = app.getSystemService(NotificationManager::class.java)
            .activeNotifications.map { mapOf("extras" to it.notification.extras) }
        shell(automation, "cmd statusbar expand-notifications")
        Thread.sleep(SHADE_MS)
        val shade = buildList {
            fun walk(node: AccessibilityNodeInfo?) {
                if (node == null) return
                add("${node.packageName}: ${node.text} ${node.contentDescription}")
                for (place in 0 until node.childCount) walk(node.getChild(place))
            }
            automation.windows.forEach { walk(it.root) }
        }
        shell(automation, "cmd statusbar collapse")
        Thread.sleep(SHADE_MS)
        assertTrue("The shade is not read: $shade", shade.any { "com.android.systemui" in it })
        return HeldTexts().find(mapOf("notifications" to notifications)) { it } + shade +
            shell(automation, "dumpsys media_session").lines()
    }

    private fun shell(automation: UiAutomation, command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private val classes by lazy {
        @Suppress("DEPRECATION")
        dalvik.system.DexFile(app.packageCodePath).entries().asSequence()
            .filter { it.startsWith("io.github.yyan115.opentune.") }.toList()
    }

    /** The marks of [account] in the memory of the app, without what stays for [songs]. */
    private fun inMemory(account: MarkedAccount, songs: List<Track>): List<String> {
        val stays = WhatStays(songs, another = true)
        val held = HeldTexts { isOfTheTest(it) || stays.allows(it) }
        val roots = mapOf("app" to app, "model" to model, "pages" to pages) +
            held.ofClasses(classes, app.classLoader)
        return held.find(roots, account::find)
    }

    /** The marks of [account] in the files of the app and in what it sent after [sent] requests. */
    private fun inFiles(account: MarkedAccount, songs: List<Track>, sent: Int): List<String> {
        val stays = WhatStays(songs, another = true)
        return KeptPlaces(app, ::secret).all()
            .mapNotNull { kept -> account.find(stays.rest(kept))?.let { "${kept.place}: $it" } } +
            tidal.sent.drop(sent)
                .mapNotNull { request -> account.find(request.text)?.let { "sent: $it" } }
    }

    private fun isOfTheTest(value: Any) =
        value === this || value === tidal || value === world || value is MarkedAccount

    private fun secret(name: String): String? = SecureSessionStore::class.java
        .getDeclaredMethod("readEncrypted", String::class.java).apply { isAccessible = true }
        .invoke(app.sessions, name) as String?

    private fun songsOfTheDevice(): List<Track> = app.library.localTracks() +
        app.library.recent() + app.library.exportPlays().map { it.track }

    private fun assertNoMark(where: String, account: MarkedAccount, texts: List<String>) =
        assertEquals(
            "Marks of the account that is gone: $where",
            "",
            texts.mapNotNull(account::find).distinct().take(MOST).joinToString("\n")
        )

    private fun assertGone(where: String, found: List<String>) = assertEquals(
        "Marks of the account that is gone: $where",
        "",
        found.map { if (it.length > 400) it.take(200) + " ... " + it.takeLast(200) else it }
            .distinct().take(MOST).joinToString("\n")
    )

    @Test fun theNextListenerSeesAndHearsNothingOfTheFirst() {
        useTheApp(first)
        val seen = tour()
        for (place in listOf("home", "library", "player")) {
            assertTrue(
                "Nothing is found on $place",
                seen.getValue(place).any {
                    first.find(it) !=
                        null
                }
            )
        }
        assertTrue("Nothing is found outside", outside().any { first.find(it) != null })
        signOutInSettings()
        val sent = tidal.sent.size
        signIn(second)
        assertGone("in memory", inMemory(first, songsOfTheDevice()))
        assertGone("in files", inFiles(first, songsOfTheDevice(), sent))
        // The other answer to what stays: the listener clears the plays and removes the download.
        screen.runOnIdle {
            model.clearListeningHistory()
            app.library.localTracks().filter { first.find(it.id) != null }
                .forEach { model.removeLocal(it) }
        }
        screen.waitUntil(20_000) {
            model.state.value.recent.isEmpty() &&
                model.state.value.local.none { first.find(it.id) != null }
        }
        for ((place, texts) in tour()) assertNoMark("on $place", first, texts)
        assertNoMark("in a car", first, drive())
        assertNoMark("outside of the app", first, outside())
        assertGone("in files without its plays", inFiles(first, emptyList(), sent))
    }

    private companion object {
        const val MOST = 40
        const val SHADE_MS = 1_500L
    }
}
