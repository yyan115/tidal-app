package io.github.yyan115.opentune

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * One listener signs out in Settings, and another one signs in through the browser on the same
 * phone, against the fake TIDAL. The second one finds an app without anything of the first.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AnotherAccountTest {
    private val fake = FakeTidal()
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(fake).around(LibraryCleanup())
        .around(EmptyDownloadQueue()).around(EmptyPlayer()).around(screen)

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val pages get() = ViewModelProvider(screen.activity)[PagesViewModel::class.java]
    private val accounts = listOf("9", "10")

    private fun text(id: Int) = screen.activity.getString(id)

    @Before fun theFirstListenerHasALibrary() {
        fill(accounts[0], "Secret plans")
        screen.runOnIdle {
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    setupPending = false,
                    setupShown = true
                )
            }
            model.clearSearches()
        }
        // The app loads the library by itself when the screen starts, before the lists are filled.
        screen.waitUntil(30_000) {
            fake.log.any { "favorites/artists" in it } && !model.state.value.syncing &&
                model.state.value.playback.known
        }
        screen.runOnIdle { model.sync() }
        waitForTheLibrary(accounts[0])
    }

    @After fun clean() {
        app.sessions.clearPkce()
        app.sessions.heldLogin = null
        app.library.clearScrobbles()
        app.library.clearFavorites(app.library.favorites().map(Track::id))
        accounts.forEach(app.library::clearCache)
        app.sessions.setScrobbleToken("")
        app.settings.update { it.copy(scrobble = false) }
        // The other tests use the first account, so it is the one that signed in last.
        app.library.changeListener(accounts[0], another = true)
        screen.runOnIdle { model.clearSearches() }
    }

    /** Puts the library of the account [user] into the fake, with a playlist folder [folder]. */
    private fun fill(user: String, folder: String) {
        val number = user.toInt()
        fake.userId = user
        listOf(fake.tracks, fake.albums, fake.artists).forEach { list ->
            list.clear()
            list.add(number * 100)
        }
        fake.playlists.clear()
        fake.playlists.add("list-of-$user")
        fake.folders.clear()
        fake.folders["folder-of-$user"] = folder
        fake.pages = { path, _ -> """{"id":"$path","title":"Page of $user","rows":[]}""" }
    }

    private fun waitForTheLibrary(user: String) = screen.waitUntil(30_000) {
        val state = model.state.value
        val number = (user.toInt() * 100).toString()
        !state.syncing && state.favorites.map(Track::id) == listOf(number) &&
            state.artists.map { it.id } == listOf(number)
    }

    private fun loadHome(user: String) {
        screen.runOnIdle { pages.load(PageRoute.Home) }
        screen.waitUntil(30_000) { titleOfHome() == "Page of $user" }
    }

    private fun titleOfHome() = pages.state.value[PageRoute.Home.key]?.page?.title

    private fun signOutInSettings() {
        screen.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
        signOutHere()
    }

    private fun signOutHere() {
        screen.onNode(hasText(text(R.string.settings_connected)) and hasClickAction())
            .performClick()
        screen.waitUntilDisplayed(hasText(text(R.string.signout_confirm)))
        screen.onNodeWithText(text(R.string.signout_confirm)).performClick()
        screen.waitUntil(30_000) { !model.state.value.signedIn }
        screen.waitForIdle()
    }

    private fun signIn() {
        val login = screen.runOnIdle { model.beginBrowserLogin() }
        screen.runOnIdle {
            model.completeBrowserLogin("tidal://login/auth?code=abc&state=${login.state}")
        }
    }

    private fun shown(words: String) =
        screen.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty()

    // Fixes: Library folder of the previous TIDAL account open for the next one
    // Fixes: Home of the previous TIDAL account shown to the next one
    // Fixes: Searches of the previous TIDAL account shown to the next one
    @Test fun theNextListenerFindsNothingOfTheFirst() {
        loadHome(accounts[0])
        screen.runOnIdle {
            model.search("gift")
            model.rememberSearch("gift")
        }
        screen.onNodeWithTag("nav-library").performClick()
        screen.onNode(hasText(text(R.string.label_playlists)) and hasClickAction()).performClick()
        screen.waitUntil(10_000) { shown("Secret plans") }
        screen.onNodeWithText("Secret plans").performClick()
        screen.waitUntil(10_000) { !shown("Playlist list-of-9") }

        signOutInSettings()
        assertEquals("No page is left", null, titleOfHome())
        fill(accounts[1], "Own things")
        signIn()
        waitForTheLibrary(accounts[1])
        screen.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        screen.waitUntil(10_000) { shown("Own things") }
        assertEquals("The folder of the first listener", false, shown("Secret plans"))
        val state = model.state.value
        assertEquals("", state.searchQuery)
        assertEquals(emptyList<String>(), state.recentSearches)
        loadHome(accounts[1])
        val stored = app.library.readableDatabase.rawQuery(
            "SELECT DISTINCT account FROM cloud_cache WHERE account IN ('9', '10')",
            null
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
        assertEquals("The answers that are stored", listOf(accounts[1]), stored)
    }

    /** Gives each song of the fake TIDAL a stream that plays. */
    private fun letSongsPlay() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val stream = FlacStream(assets.open("night-walk.flac").use { it.readBytes() })
        fake.manifestFor = { stream.manifest("${fake.audioAddress}$it/") }
        stream.files().forEach { (name, content) -> fake.audio[name] = content }
    }

    /** Whether one of the players that Android keeps for its panel names [words]. */
    private fun thePanelNames(words: String) = words in ScreenOverride.shell(
        "dumpsys activity service com.android.systemui/.SystemUIService MediaDataManager"
    )

    /** Lets the test read the windows of the system, once for all reads of them. */
    private fun readTheWindowsOfTheSystem() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
    }

    /** Every node of the windows of the system, the open panel of Android among them. */
    private fun panelNodes(): List<AccessibilityNodeInfo> {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val nodes = automation.windows.mapNotNull { it.root }.toMutableList()
        var read = 0
        while (read < nodes.size) {
            val node = nodes[read++]
            for (child in 0 until node.childCount) node.getChild(child)?.let(nodes::add)
        }
        return nodes.filter { it.packageName == "com.android.systemui" }
    }

    /** The words of the panel that name the app, which its player shows. */
    private fun wordsOfTheApp(): List<String> {
        val label = app.applicationInfo.loadLabel(app.packageManager)
        return panelNodes().flatMap { listOfNotNull(it.text, it.contentDescription) }
            .map { it.toString() }.filter { label in it }
    }

    /** The button of play of the panel. Android calls it Resume on a player that has no song. */
    private fun playInThePanel() = panelNodes().firstOrNull {
        it.contentDescription?.toString() in listOf("Play", "Resume")
    }

    private fun presses() = app.debugLog.entries().count {
        it.text.startsWith("play or pause from")
    }

    // Android 11 and later keep the player of an app among the quick settings.
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    @Test
    fun thePanelOfAndroidNamesNoSongAfterASignOut() {
        letSongsPlay()
        val title = "Song of the first listener"
        screen.runOnIdle {
            model.play(listOf(Track("2600312", title, "Panel Artist", durationMs = 30_000)))
        }
        screen.waitUntil(30_000) { model.state.value.playback.playing }
        screen.waitUntil("Android has a player of the song", 20_000) { thePanelNames(title) }

        signOutInSettings()
        screen.waitUntil(20_000) { model.state.value.playback.queue.isEmpty() }
        readTheWindowsOfTheSystem()
        try {
            screen.waitUntil("The panel shows the player of the app", 20_000) {
                // On some versions the first call opens the notifications alone, and only the
                // next one the quick settings, which hold the player of an app with no song.
                ScreenOverride.shell("cmd statusbar expand-settings")
                wordsOfTheApp().isNotEmpty() && playInThePanel() != null
            }
            val named = thePanelNames(title) || thePanelNames("Panel Artist")
            assertFalse("The song of the account that signed out", named)
            val spoken = wordsOfTheApp()
            assertTrue("A screen reader hears $spoken", spoken.none { "null" in it })
            // A press there may do nothing. The app goes on running, with no error and no song.
            val before = presses()
            val play = checkNotNull(playInThePanel())
            assertTrue(play.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            screen.waitUntil("The app hears the press", 20_000) { presses() > before }
        } finally {
            ScreenOverride.shell("cmd statusbar collapse")
        }
        screen.waitForIdle()
        assertEquals(null, model.state.value.playback.error)
        assertTrue("A song came back", model.state.value.playback.queue.isEmpty())
    }

    // Fixes: Library folder of the previous TIDAL account open after a change of theme or text size
    @Test fun theFolderOfTheFirstListenerIsGoneAlsoWhenTheScreenWasBuiltAgain() {
        screen.onNodeWithTag("nav-library").performClick()
        screen.onNode(hasText(text(R.string.label_playlists)) and hasClickAction()).performClick()
        screen.waitUntil("The folder of the first listener is listed", 10_000) {
            shown("Secret plans")
        }
        screen.onNodeWithText("Secret plans").performClick()
        screen.waitUntil("The folder of the first listener is open", 10_000) {
            !shown("Playlist list-of-9")
        }
        screen.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
        // Android does this for another theme or text size.
        screen.activityRule.scenario.recreate()
        screen.waitForIdle()
        signOutHere()
        fill(accounts[1], "Own things")
        signIn()
        waitForTheLibrary(accounts[1])
        screen.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        screen.waitUntil(
            "After the step back the next listener sees their own folders, not the open one of before",
            10_000
        ) { shown("Own things") }
        assertEquals("The folder of the first listener", false, shown("Secret plans"))
    }

    // Fixes: Plays sent to the ListenBrainz account of the previous listener
    // Fixes: Songs saved by the previous TIDAL account shown as saved for the next
    @Test fun theLoginForListenBrainzIsThereForTheSameListenerOnly() {
        val heart = Track("230401", "Saved here", "Artist", localUri = songFile())
        app.library.setFavorite(heart, true)
        app.sessions.setScrobbleToken("token-of-the-first")
        app.settings.update { it.copy(scrobble = true) }
        fun login() = app.settings.state.value.scrobble to app.sessions.scrobbleToken()
        screen.runOnIdle { model.signOut() }
        screen.waitUntil(30_000) { !model.state.value.signedIn }
        signIn()
        screen.waitUntil(30_000) { model.state.value.signedIn }
        assertEquals("The same listener", true to "token-of-the-first", login())
        screen.waitUntil(30_000) { !model.state.value.syncing }
        screen.runOnIdle { model.signOut() }
        screen.waitUntil(30_000) { !model.state.value.signedIn }
        app.library.setFavorite(heart, true)
        fill(accounts[1], "Own things")
        // The library of the next listener does not load, so nothing else can take the mark away.
        fake.refuse = "users/" to 503
        signIn()
        screen.waitUntil(30_000) { model.state.value.signedIn }
        assertEquals("Another listener", false to null, login())
        assertFalse(app.library.isFavorite(heart.id))
        fake.refuse = null
    }

    // Fixes: Searches, queue and ListenBrainz uploads of a TIDAL account passed on to the next one after a sign-out in 0.8.5
    @Test fun theNextListenerAfterAnUpdateSeesNothingAndSendsNothingOfTheOneBefore() {
        signOutInSettings()
        // What a sign-out in version 0.8.5 leaves. Its library does not know who signed in.
        app.library.writableDatabase.delete("cloud_cache", "kind='listener'", null)
        screen.runOnIdle { model.rememberSearch("gift") }
        app.sessions.setScrobbleToken("token-of-the-first")
        app.settings.update { it.copy(scrobble = true) }
        app.library.queueScrobble(1, "{}")
        val failed = Track("230501", "Failed", "Artist")
        val _ = app.downloads.list.add(listOf(Download(failed, failed = true, error = "gone")))
        fill(accounts[1], "Own things")
        signIn()
        waitForTheLibrary(accounts[1])
        assertEquals("The searches", emptyList<String>(), model.state.value.recentSearches)
        // Nobody can say whose login it is, so it waits with its listens, switched off.
        assertEquals("The token", "token-of-the-first", app.sessions.scrobbleToken())
        assertFalse("Scrobbling", app.settings.state.value.scrobble)
        assertEquals("Listens", 1, app.library.pendingScrobbles().size)
        assertEquals("Downloads", 0, app.downloads.list.rows(0, 10).size)
    }

    private fun songFile(): String {
        val file = File(app.filesDir, "another-account.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open("night-walk.flac")
            .use { input -> file.outputStream().use(input::copyTo) }
        return Uri.fromFile(file).toString()
    }

    private fun queue() = model.state.value.playback.queue.map(Track::id)

    private fun savedQueue() = screen.activity.getSharedPreferences("playback", 0)
        .getString("queue", null)?.let { JsonCodec.decodeTracks(it).map(Track::id) }

    /** Waits for the saved queue. A miss says what is saved and where the writers of it stand. */
    private fun awaitSavedQueue(expected: (List<String>?) -> Boolean) {
        val _ = runCatching { screen.waitUntil(20_000) { expected(savedQueue()) } }.onFailure {
            val writers = Thread.getAllStackTraces().entries
                .filter { (thread, _) ->
                    thread.name.startsWith("DefaultDispatcher") || "queued-work" in thread.name
                }
                .joinToString("\n") { (thread, stack) ->
                    "${thread.name} ${thread.state}\n" + stack.take(12).joinToString("\n")
                }
            throw AssertionError("The saved queue holds ${savedQueue()}\n$writers", it)
        }
    }

    // Fixes: Queue of the previous TIDAL account still there after a sign-out
    @Test fun onlyTheSongsOfTheDeviceStayInTheQueue() {
        val file = Track("local:another", "On the phone", "Artist", localUri = songFile())
        app.library.save(file)
        val streams = (1..3).map { Track("23020$it", "Streamed $it", "Artist") }
        screen.runOnIdle {
            model.play(listOf(file) + streams, source = "Songs for Anna", shuffle = false)
        }
        screen.waitUntil(20_000) { model.state.value.playback.playing && queue().size == 4 }
        signOutInSettings()
        screen.waitUntil(20_000) { queue() == listOf(file.id) }
        assertEquals("The file plays on", true, model.state.value.playback.playing)
        assertEquals("The name of the list", "", model.state.value.playback.source)
        awaitSavedQueue { it == listOf(file.id) }

        fill(accounts[1], "Own things")
        signIn()
        waitForTheLibrary(accounts[1])
        assertEquals("The queue of the next listener", listOf(file.id), queue())
        // Without a file of the device nothing is left, and nothing comes back at the next start.
        screen.runOnIdle { model.play(streams, source = "Songs for Ben", shuffle = false) }
        screen.waitUntil(20_000) { queue().size == streams.size }
        screen.runOnIdle { model.signOut() }
        screen.waitUntil(20_000) { model.state.value.playback.queue.isEmpty() }
        awaitSavedQueue { it.isNullOrEmpty() }
        assertEquals(false, model.state.value.playback.playing)
    }

    @Test fun aCarReadsItsListsAgainAfterASignOut() {
        val told = CopyOnWriteArrayList<String>()
        val lists = listOf(
            BrowseTree.RECENT,
            BrowseTree.FAVORITES,
            BrowseTree.ALBUMS,
            BrowseTree.PLAYLISTS,
            BrowseTree.DOWNLOADS
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val car = MediaBrowser.Builder(context, token).setListener(
            object : MediaBrowser.Listener {
                override fun onChildrenChanged(
                    browser: MediaBrowser,
                    parentId: String,
                    itemCount: Int,
                    params: MediaLibraryService.LibraryParams?
                ) {
                    told += parentId
                }
            }
        ).buildAsync().get(20, TimeUnit.SECONDS)
        fun titles(list: String): List<String> {
            val answer = screen.runOnIdle { car.getChildren(list, 0, 50, null) }
            return answer.get(20, TimeUnit.SECONDS).value.orEmpty()
                .map { it.mediaMetadata.title.toString() }
        }
        try {
            for (list in lists) {
                screen.runOnIdle { car.subscribe(list, null) }.get(20, TimeUnit.SECONDS)
            }
            val ofTheFirst = mapOf(
                BrowseTree.ALBUMS to "Album 900",
                BrowseTree.FAVORITES to "Song 900",
                BrowseTree.PLAYLISTS to "Playlist list-of-9"
            )
            for ((list, title) in ofTheFirst) assertTrue(title, title in titles(list))
            told.clear()
            signOutInSettings()
            screen.waitUntil(20_000) { told.containsAll(lists) }
            for ((list, title) in ofTheFirst) assertFalse(title, title in titles(list))
        } finally {
            screen.runOnIdle { car.release() }
        }
    }
}
