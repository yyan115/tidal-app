package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import coil3.SingletonImageLoader
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.TidalLink
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.AccountData
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.playback.BrowseTree
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import io.github.yyan115.opentune.ui.PlaylistHome
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.time.Duration
import java.util.Random
import java.util.concurrent.Executors
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf

/**
 * The app with its models and without its player, on a [MarkedTidal] with two accounts. It does what
 * a listener does, and it finds every mark of an account in the memory of the app, on the device
 * and in what was sent.
 */
@UnstableApi
class TwoAccounts {
    var app: OpenTuneApp = ApplicationProvider.getApplicationContext()
        private set
    val tidal = MarkedTidal(listOf(MarkedAccount.first, MarkedAccount.second), app.sessions) {
        File("../core/src/test/resources/fixtures", it).readText()
    }
    private val base: Context = app.baseContext
    private var store = ViewModelStore()
    private val provider get() =
        ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))
    val model: MainViewModel get() = provider[MainViewModel::class.java]
    val pages: PagesViewModel get() = provider[PagesViewModel::class.java]

    fun open() {
        // The playback service does not run here, and the app takes that as a player that is not
        // reachable.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        KeysOfTheTest.install()
        forgetWorkManager()
        // The jobs of the app are kept in their library and never run here.
        val jobs = Configuration.Builder().setExecutor { }.setTaskExecutor(taskThread).build()
        WorkManager.initialize(app, jobs)
        app.replaceTidal(tidal.client)
    }

    private val taskThread = Executors.newSingleThreadExecutor {
        Thread(it, "kept jobs").apply { isDaemon = true }
    }

    /** The library for the jobs keeps itself for the whole process, over the end of a test. */
    private fun forgetWorkManager() = listOf("sDelegatedInstance", "sDefaultInstance").forEach {
        WorkManagerImpl::class.java.getDeclaredField(it).apply { isAccessible = true }
            .set(null, null)
    }

    fun close() {
        tidal.before = {}
        store.clear()
        app.replaceTidal(null)
        forgetWorkManager()
        taskThread.shutdown()
        KeysOfTheTest.remove()
    }

    /** Runs the main thread until [condition] holds. */
    fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!condition()) {
            assertTrue("After $seconds s: $what", System.nanoTime() < end)
            turn()
        }
    }

    fun turn() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TURN_MS))
        Thread.sleep(2)
    }

    /** Runs the main thread until nothing is asked for and nothing is loaded for a while. */
    fun rest() {
        var calm = 0
        until("the app has nothing to do") {
            calm = if (tidal.quiet && !model.state.value.syncing) calm + 1 else 0
            calm > CALM_TURNS
        }
    }

    /** Signs in while the main thread runs. A sign-in can wait for the end of a sign-out. */
    fun signIn(account: MarkedAccount) {
        val failure = trySignIn(account)
        if (failure != null) throw AssertionError("The sign-in of ${account.word}", failure)
        rest()
    }

    /** Signs in, also over an account that is there, and gives why that failed, if it did. */
    fun trySignIn(account: MarkedAccount): Throwable? {
        val signIn = CoroutineScope(Dispatchers.IO).async { runCatching { tidal.signIn(account) } }
        until("the sign-in of ${account.word}") { signIn.isCompleted }
        val failure = runBlocking { signIn.await() }.exceptionOrNull()
        if (failure == null) model.sync()
        return failure
    }

    /** What the screens show of [account] now, without the songs that the device keeps. */
    fun shown(account: MarkedAccount): List<String> {
        val stays = WhatStays(songsOfTheDevice(), another = true)
        return HeldTexts(stays::allows)
            .find(mapOf("shown" to model.state.value, "shown pages" to pages.state.value)) {
                account.find(it)
            }
    }

    /** Lets the texts pass that wait for a moment, such as one that is typed into the search. */
    fun passTheWaits() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(WAITS_MS))

    /** Waits until no sign-out runs. */
    fun settle() {
        val settled = CoroutineScope(Dispatchers.IO).async { app.account.settled() }
        until("the sign-out") { settled.isCompleted }
    }

    fun signOut() {
        val before = app.account.forgotten.value
        model.signOut()
        until("the sign-out") { app.account.forgotten.value > before }
        rest()
    }

    // The end of the app.

    /**
     * Ends the app as Android does, without a word to it, and starts it again on what it kept.
     * The work of the old one stops where it stands.
     */
    fun killAndStartAgain() {
        val old = app
        cancel(AccountData::class.java, old.account)
        cancel(Downloads::class.java, old.downloads)
        old.background.cancel()
        store.clear()
        old.replaceTidal(null)
        val next = OpenTuneApp()
        val itself = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = next
        }
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }.invoke(next, itself)
        app = next
        tidal.startAgain(app.sessions)
        app.replaceTidal(tidal.client)
        app.onCreate()
        store = ViewModelStore()
    }

    private fun cancel(type: Class<*>, owner: Any) = (
        type.getDeclaredField("scope").apply { isAccessible = true }.get(owner) as CoroutineScope
        ).cancel()

    /** Runs up to [tasks] tasks of the main thread, each once it is there. */
    fun runTasks(tasks: Int, until: () -> Boolean): Boolean {
        repeat(tasks) {
            if (until()) return true
            shadowOf(Looper.getMainLooper()).runOneTask()
            Thread.sleep(2)
        }
        return until()
    }

    // What a listener does.

    /** Calls one function of the model that [random] chooses, with things of [account]. */
    fun useSomething(random: Random, account: MarkedAccount): String {
        val function = functions().let { it[random.nextInt(it.size)] }
        val arguments = choices(function, account).let { it[random.nextInt(it.size)] }
        function.invoke(model, *arguments.toTypedArray())
        return "${function.name}(${arguments.joinToString { it.toString().take(ARGUMENT_SIGNS) }})"
    }

    /** The pages that a listener opens. */
    fun routes(account: MarkedAccount) = listOf(
        PageRoute.ForYou,
        PageRoute.Home,
        PageRoute.Explore,
        PageRoute.Mixes,
        PageRoute.artist(account.id(1).toString()),
        PageRoute.album(account.id(1).toString()),
        PageRoute.mix("mix-${account.word}")
    )

    /**
     * Calls every function of the models once for each kind of thing that it takes, with things of
     * [account]. A function that is new is called as well.
     */
    fun useEverything(account: MarkedAccount) {
        val routes = routes(account)
        routes.forEach { pages.load(it) }
        rest()
        pages.state.value.forEach { (key, shown) ->
            shown.page?.modules.orEmpty().forEach { pages.loadMore(key, it) }
        }
        rest()
        functions().forEach { function ->
            choices(function, account).forEach { arguments ->
                function.invoke(model, *arguments.toTypedArray())
                turn()
            }
        }
        rest()
        keepOnTheDevice(account)
        // A list is on the screen, with a text in the field of the search, when the account goes.
        model.closeAll()
        model.open(tidal.release(account, ReleaseType.PLAYLIST))
        model.search("last text ${account.word}")
        model.rememberSearch("last text ${account.word}")
        routes.forEach { pages.load(it, force = true) }
        rest()
    }

    /** One song of the account is played, one is downloaded, and one failed to download. */
    private fun keepOnTheDevice(account: MarkedAccount) {
        val (played, downloaded, failed) = (PLAYED..PLAYED + 2).map { tidal.track(account, it) }
        val passing = tidal.track(account, PLAYED + 3)
        model.favorite(passing)
        for (song in listOf(played, passing)) {
            app.library.cache("shared", "lyrics:${song.id}", "words ${account.word}")
        }
        listOfNotNull(played.artwork, tidal.release(account, ReleaseType.ALBUM).artwork)
            .forEach { cover -> keepPicture(cover, account) }
        drive()
        app.library.played(played)
        app.library.recordPlay(played, LISTENED_MS)
        val file = File(app.filesDir, "song.flac").apply { writeText("audio") }
        app.library.saveDownload(downloaded.copy(localUri = Uri.fromFile(file).toString()), "file")
        app.downloads.list.add(listOf(Download(failed, failed = true, error = "gone")))
    }

    /** Puts a picture into the store of the picture library, as a cover that was loaded. */
    private fun keepPicture(address: String, account: MarkedAccount) {
        val disk = checkNotNull(SingletonImageLoader.get(app).diskCache)
        val editor = checkNotNull(disk.openEditor(address))
        editor.metadata.toFile().writeText("headers")
        editor.data.toFile().writeText("the picture of $address for ${account.word}")
        editor.commit()
    }

    /** Opens every list that a car shows, with the lists in them, and searches from the car. */
    private fun drive() {
        val tree = BrowseTree(app)
        val driving = CoroutineScope(Dispatchers.IO).async {
            val lists = tree.children(BrowseTree.ROOT).flatMap {
                listOf(it) +
                    tree.children(it.mediaId)
            }
            lists.filter { tree.isFolder(it.mediaId) }.forEach { tree.children(it.mediaId) }
            tree.search("S").size
        }
        until("the car has its lists") { driving.isCompleted }
        assertTrue("The car finds no song", runBlocking { driving.await() } > 0)
    }

    private fun functions(): List<Method> = MainViewModel::class.java.declaredMethods
        .filter { Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) }
        .filter { '$' !in it.name && it.name !in LEFT_ALONE && !it.name.startsWith("get") }
        .filter { function -> function.genericParameterTypes.none(::isFile) }
        .sortedBy { it.name + it.parameterTypes.joinToString { type -> type.name } }

    /** A function that takes the address of a file or of a folder is a matter of the device. */
    private fun isFile(type: java.lang.reflect.Type): Boolean = type == Uri::class.java ||
        (type as? ParameterizedType)?.actualTypeArguments?.any(::isFile) == true

    /** The arguments for one call of [function] after the other. */
    private fun choices(function: Method, account: MarkedAccount): List<List<Any?>> {
        val kinds = function.parameterTypes.map { things(it, account) }.toMutableList()
        // The first text of this one is a word of the app and none of the listener.
        if (function.name == "showCredits") kinds[0] = listOf("album", "track")
        return List(kinds.maxOfOrNull { it.size } ?: 1) { turn ->
            kinds.map { it[turn % it.size] }
        }
    }

    private fun things(type: Class<*>, account: MarkedAccount): List<Any?> = when (type) {
        String::class.java -> listOf("typed ${account.word}", account.id(1).toString())

        Track::class.java -> listOf(tidal.track(account, 1), tidal.track(account, 2))

        List::class.java -> listOf(
            listOf(tidal.track(account, 1)),
            (1..4).map { tidal.track(account, it) }
        )

        Release::class.java -> ReleaseType.entries.map { tidal.release(account, it) }

        LocalPlaylist::class.java -> listOf(app.library.createPlaylist("Made on the device"))

        PageRoute::class.java -> listOf(PageRoute.artist(account.id(1).toString()))

        TidalLink::class.java -> TidalLink.Type.entries.map {
            TidalLink(it, account.id(1).toString())
        }

        PlaylistHome::class.java -> PlaylistHome.entries

        Function1::class.java -> listOf({ value: Any? -> value })

        Continuation::class.java -> listOf(Continuation<Any?>(EmptyCoroutineContext) {})

        Boolean::class.javaPrimitiveType -> listOf(true, false)

        Int::class.javaPrimitiveType -> listOf(0, 1)

        Long::class.javaPrimitiveType -> listOf(0L)

        else -> listOf(null)
    }

    // What is found of an account.

    private val classes by lazy {
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val name = file.relativeTo(File("src/main/kotlin")).path.removeSuffix(".kt")
                .replace('/', '.')
            val declared = Regex("""(?m)^(?:\w+ )*(?:class|object) (\w+)""")
                .findAll(file.readText()).map { it.groupValues[1] }
            declared.flatMap { listOf(it, "$it\$Companion") }
                .map { name.substringBeforeLast('.') + "." + it } + (name + "Kt")
        }.toList()
    }

    /**
     * Every place that holds a mark of [account] and is not named as staying: in the memory of the
     * app, on the device, and in the requests after the first [sent] ones. [another] says that
     * another listener has signed in after that account.
     */
    fun places(account: MarkedAccount, sent: Int, another: Boolean): List<String> {
        val stays = WhatStays(songsOfTheDevice(), another)
        val held = HeldTexts { it === tidal || stays.allows(it) }
        val loader = checkNotNull(OpenTuneApp::class.java.classLoader)
        val roots = mapOf("app" to app, "model" to model, "pages" to pages) +
            held.ofClasses(classes, loader)
        val inMemory = held.find(roots, account::find).filterNot(stays::allowsPath)
        assertTrue("The search reads ${held.count} objects", held.count > ENOUGH)
        val onTheDevice = KeptPlaces(app, ::secret).all()
            .mapNotNull { kept -> account.find(stays.rest(kept))?.let { "${kept.place}: $it" } }
        val inRequests = tidal.sent.drop(sent)
            .mapNotNull { request -> account.find(request.text)?.let { "${request.path}: $it" } }
        return inMemory.map { "In memory: $it" } + onTheDevice.map { "On the device: $it" } +
            inRequests.map { "Sent: $it" }
    }

    /** The songs that a file, a play or a playlist of the device names. */
    private fun songsOfTheDevice(): List<Track> = app.library.localTracks() +
        app.library.recent() + app.library.exportPlays().map { it.track } +
        app.library.playlists().flatMap { app.library.playlistTracks(it.id) }

    /** The app reads its secrets one by one, and this reads any of them by its name. */
    private fun secret(name: String): String? = SecureSessionStore::class.java
        .getDeclaredMethod("readEncrypted", String::class.java).apply { isAccessible = true }
        .invoke(app.sessions, name) as String?

    companion object {
        private const val TURN_MS = 10L
        private const val CALM_TURNS = 45
        private const val WAITS_MS = 400L
        private const val PLAYED = 11
        private const val LISTENED_MS = 200_000L
        private const val ENOUGH = 500
        private const val ARGUMENT_SIGNS = 40

        /** The functions of the model that the tests call by themselves, and one that is a theme. */
        private val LEFT_ALONE = setOf("signOut", "completeBrowserLogin", "previewTheme")
    }
}
