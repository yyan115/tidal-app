package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.SignOutNote
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.playback.WidgetState
import java.io.File
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.util.ReflectionHelpers

/**
 * The states in which the app can meet a listener, with what becomes of each kind of data. A
 * listener never loses something of their own, and nobody sees what the TIDAL account of another
 * listener left. The library of each state is the file that a release left, see
 * UpgradeFromReleasesTest, and the app starts on it anew.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ListenerStatesTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private var app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val base: Context = app.baseContext
    private val tidal = TwoListeners()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private var service: ServiceController<PlaybackService>? = null

    private val versions = 2..8

    private enum class Data(val what: String) {
        DOWNLOADS("the downloads"),
        FILES("the own files"),
        PLAYLISTS("the playlists of the phone"),
        HISTORY("the history"),
        STATISTICS("the statistics"),
        SETTINGS("the settings"),
        FILE_HEART("the heart on an own file"),
        OWN_IN_QUEUE("the songs of the phone in the queue"),
        LYRICS("the kept lyrics"),
        LOGIN("the ListenBrainz login"),
        SENDING("the sending of listens"),
        LISTENS("the listens that wait"),
        DOWNLOAD_HEART("the heart on a download"),
        STREAM_HEART("the heart on a song of TIDAL"),
        STREAM_IN_QUEUE("the songs of TIDAL in the queue"),
        SEARCHES("the recent searches"),
        LISTS("the kept lists of an account"),
        WAITING_DOWNLOADS("the downloads that wait"),
        WIDGET("the widget")
    }

    /**
     * One row of the table. [setUp] makes the state, and [meet] is what happens then. Of what was
     * there before, [gone] is forgotten, each for its reason. Everything else is kept, for the
     * reason [kept].
     */
    private class State(
        val name: String,
        val kept: String,
        val gone: Map<Data, String>,
        val setUp: () -> Unit,
        val meet: () -> Unit
    )

    private val showsTheAccount = mapOf(
        Data.STREAM_HEART to "it shows what the account saved",
        Data.DOWNLOAD_HEART to "it shows what the account saved",
        Data.STREAM_IN_QUEUE to "it shows what the account played",
        Data.SEARCHES to "it shows what the account looked for",
        Data.LISTS to "it is the library of the account",
        Data.WAITING_DOWNLOADS to "it shows what the account asked for",
        Data.WIDGET to "it names what the account played last"
    )

    private val nobodyCanSay = showsTheAccount +
        (Data.SENDING to "nobody can say whose login it is, so it waits, switched off")

    private val anotherListener = showsTheAccount +
        listOf(Data.SENDING, Data.LOGIN, Data.LISTENS)
            .associateWith { "it is the login of the listener before" }

    private val own = Track("local:own-1", "Own one", "Me", localUri = "file:///own-1.flac")
    private val second = Track("local:own-2", "Own two", "Me", localUri = "file:///own-2.flac")
    private val download = Track("9000001", "Download", "A", localUri = "file:///d.flac")
    private val saved = Track("9000002", "Saved", "A")
    private val played = Track("9000004", "Played", "A")

    private fun preferences(name: String) = base.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun signIn(number: String) = onTheSide("the sign-in of $number") {
        tidal.signIn(number)
    }

    private fun opened(number: String) = onTheSide("the start with the session") {
        app.account.opened(number)
    }

    private fun queue(vararg songs: Track) {
        SavedQueueFiles(base).newQueue(
            QueueSnapshot(songs.map(JsonCodec::storeTrack), songs.map { false }, 0, 0, false, 0)
        ).commit()
    }

    /** What any listener can have on the phone. */
    private fun thePhone() {
        app.library.save(own)
        app.library.save(second)
        app.library.setFavorite(own, true)
        app.library.recordPlay(own, 60_000)
        app.library.played(own)
        app.library.addToPlaylist(app.library.createPlaylist("Road").id, own)
        app.library.queueScrobble(5, """{"listened_at":5}""")
        app.settings.update {
            it.copy(
                welcomeDone = true,
                scrobble = true,
                scrobbleServer = "https://my.listens.invalid",
                equalizer = true,
                equalizerLevels = listOf(100, 200, 300),
                autoplay = false
            )
        }
        app.sessions.setScrobbleToken("my-token")
        preferences("search").edit().putString("recent", "[\"a search\"]").commit()
        queue(own, second)
    }

    /** Songs of TIDAL that a restored backup brings. */
    private fun aBackup() {
        app.library.recordPlay(played, 60_000)
        app.library.played(played)
        app.library.addToPlaylist(app.library.createPlaylist("From the backup").id, played)
    }

    /**
     * A song of a backup that version 0.8.5 or earlier restored. It wrote the address of each
     * download into the file and stored it at the restore, also one that this phone cannot read.
     */
    private fun aBackupOfAnotherPhone(address: String) {
        val song = Track("9000006", "From another phone", "A", localUri = address)
        app.library.recordPlay(song, 60_000)
        app.library.played(song)
    }

    private fun inTheFolderOfTheApp(name: String) =
        File(File(app.filesDir, "downloads").apply { mkdirs() }, name)

    /** A download with a heart and one that waits, as they were before the records of files. */
    private fun aDownloadWithoutARecord(address: String) {
        val song = download.copy(localUri = address)
        app.library.save(song)
        app.library.setFavorite(song, true)
        val _ = app.downloads.list.add(listOf(Download(Track("9000005", "Waits", "A"))))
    }

    /** What a heart does without an account, on a song of the backup. */
    private fun aHeartWithoutAnAccount() {
        app.library.setFavorite(played, true)
        app.library.queueFavorite("", played.id, true)
    }

    /** What a signed-in listener leaves, without what only the session or a sign-out leaves. */
    private fun ofTheAccount(withDownload: Boolean = true) {
        aBackup()
        if (withDownload) {
            app.library.saveDownload(download, "download")
            app.library.setFavorite(download, true)
            val _ = app.downloads.list.add(listOf(Download(Track("9000005", "Waits", "A"))))
        }
        queue(*listOfNotNull(own, played, second, download.takeIf { withDownload }).toTypedArray())
        WidgetState.write(app, WidgetState.Snapshot(played.title, "A", false))
    }

    private fun keptLists() {
        app.library.cache("1", "albums", "[]")
        app.library.cache("1", "favorites", JsonCodec.encodeTracks(listOf(saved, download)))
    }

    private fun lyrics() = app.library.cache("shared", "lyrics:${played.id}", "words")

    private fun signOutLine() = app.debugLog.add(DebugLog.Category.APP, "signed out of TIDAL")

    private fun signedInListener() {
        thePhone()
        ofTheAccount()
        // A heart that TIDAL has not taken yet is marked on the phone.
        app.library.setFavorite(saved, true)
        keptLists()
        lyrics()
    }

    /** What a sign-out in version 0.8.5 leaves: no session and no kept lists. */
    private fun signedOutInAnEarlierVersion(
        withDownload: Boolean = true,
        withLyrics: Boolean = false,
        inTheLog: Boolean = false
    ) {
        thePhone()
        ofTheAccount(withDownload)
        if (withLyrics) lyrics()
        if (inTheLog) signOutLine()
    }

    private fun signedOutByThisVersion() {
        signedInListener()
        opened("1")
        signIn("1")
        val job = app.account.signOut(listOf(download))
        runUntil("the sign-out") { job.isCompleted }
    }

    private fun startPlayer() {
        val started = Robolectric.buildService(PlaybackService::class.java).create()
        service = started
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            started.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        )
    }

    private fun neverSignedIn(): List<State> {
        val why = "no account was ever here"
        fun row(name: String, setUp: () -> Unit) = State(name, why, emptyMap(), {
            thePhone()
            setUp()
        }, { signIn("1") })
        return listOf(
            row("never signed in, files of the phone") {},
            row("never signed in, a backup was restored") { aBackup() },
            row("never signed in, a backup of 0.8.5 named a picked folder") {
                aBackupOfAnotherPhone(
                    "content://com.android.externalstorage.documents/tree/primary%3AMusic/" +
                        "document/primary%3AMusic%2FSong.flac"
                )
            },
            row("never signed in, a backup of 0.8.5 named a memory card") {
                aBackupOfAnotherPhone(
                    "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMusic/" +
                        "document/1A2B-3C4D%3AMusic%2FSong.flac"
                )
            },
            row("never signed in, a backup of 0.8.5 named a file of the app") {
                aBackupOfAnotherPhone("file:///data/user/0/io.github.yyan115.opentune/a.flac")
            },
            row("never signed in, a backup of 0.7.0 named its segments") {
                aBackupOfAnotherPhone("opentune-offline:9000006")
            },
            row("never signed in, a backup of 0.8.5 named a download that is not here") {
                val missing = inTheFolderOfTheApp("9000006.flac")
                aBackupOfAnotherPhone(Uri.fromFile(missing).toString())
            },
            row("never signed in, a song of the backup has a heart") {
                aBackup()
                aHeartWithoutAnAccount()
            },
            row("0.7.0 without an account, closed at the permissions page") {
                aBackup()
                aHeartWithoutAnAccount()
                app.settings.update { it.copy(setupPending = true) }
            },
            row("0.7.0 without an account, the permissions page shown after the update") {
                aBackup()
                app.settings.update { it.copy(setupShown = true) }
            }
        )
    }

    private fun signedInDuringTheUpdate(): List<State> {
        val same = "the listener is the same"
        return listOf(
            State("signed in during the update", same, emptyMap(), ::signedInListener) {
                opened("1")
            },
            State(
                "session ended by TIDAL, the same listener signs in again",
                same,
                emptyMap(),
                ::signedInListener
            ) {
                opened("1")
                signIn("1")
            },
            State(
                "session lost with the update, the same listener",
                "the kept lists name the same account",
                emptyMap(),
                ::signedInListener
            ) { signIn("1") },
            State(
                "session lost with the update, another listener",
                "it belongs to nobody in particular",
                nobodyCanSay,
                ::signedInListener
            ) { signIn("2") },
            State(
                "session lost with the update, a download waits and nothing else",
                "a download that waits is no sign of a sign-in",
                emptyMap(),
                {
                    thePhone()
                    ofTheAccount(withDownload = false)
                    val _ = app.downloads.list.add(listOf(Download(Track("9000005", "W", "A"))))
                }
            ) { signIn("1") },
            State(
                "session lost with the update, a heart waits and no list is kept",
                "a change that waits does not prove who was last",
                nobodyCanSay - Data.LISTS - Data.STREAM_HEART,
                {
                    signedOutInAnEarlierVersion()
                    app.library.queueFavorite("1", saved.id, true)
                }
            ) { signIn("1") },
            State(
                "the start with the session of another account than the last one",
                "it is the account before",
                anotherListener,
                {
                    signedInListener()
                    opened("1")
                }
            ) { opened("2") },
            State(
                "the library cannot say who signed in",
                "a library that cannot be read forgets nothing",
                emptyMap(),
                {
                    signedOutInAnEarlierVersion()
                    app.library.writableDatabase.execSQL(
                        "INSERT INTO cloud_cache(account,kind,payload) " +
                            "VALUES('shared','listener',x'31')"
                    )
                }
            ) { signIn("1") }
        )
    }

    private fun signedOutEarlier(): List<State> {
        val why = "it belongs to nobody in particular"
        // A sign-out of an earlier version removed the kept lists, and it left no heart on a song
        // that is not downloaded.
        val withDownload = nobodyCanSay - Data.LISTS - Data.STREAM_HEART
        val without = withDownload - Data.DOWNLOAD_HEART - Data.WAITING_DOWNLOADS
        fun row(name: String, number: String, gone: Map<Data, String>, setUp: () -> Unit) =
            State(name, why, gone, setUp) { signIn(number) }
        return listOf(
            row("signed out in 0.8.5 with a download, the same listener", "1", withDownload) {
                signedOutInAnEarlierVersion()
            },
            row("signed out in 0.8.5 with a download, another listener", "2", withDownload) {
                signedOutInAnEarlierVersion()
            },
            row("signed out without a download, lyrics were opened", "2", without) {
                signedOutInAnEarlierVersion(withDownload = false, withLyrics = true)
            },
            row("signed out in 0.8.5 without a download, the log holds it", "2", without) {
                signedOutInAnEarlierVersion(withDownload = false, inTheLog = true)
            },
            row("signed out, a download of 0.7.0 kept as segments", "2", withDownload) {
                signedOutInAnEarlierVersion(withDownload = false)
                aDownloadWithoutARecord("opentune-offline:${download.id}")
                app.sources.offlineFile(download.id).writeText("{}")
            },
            row("signed out, a download of 0.6.4 kept as one file", "2", withDownload) {
                signedOutInAnEarlierVersion(withDownload = false)
                val audio = inTheFolderOfTheApp("${download.id}.flac").apply { writeText("audio") }
                aDownloadWithoutARecord(Uri.fromFile(audio).toString())
            },
            row("signed out in 0.8.5, the player has not read the saved queue", "1", withDownload) {
                signedOutInAnEarlierVersion()
                startPlayer()
            },
            State(
                "signed out before 0.8.3 with no download and no lyrics, another signs in",
                "nothing on the phone shows that anybody was signed in",
                emptyMap(),
                { signedOutInAnEarlierVersion(withDownload = false) }
            ) { signIn("2") }
        )
    }

    private fun signedOutHere(): List<State> = listOf(
        State(
            "signed out by this version, the same listener",
            "the listener is the same",
            emptyMap(),
            ::signedOutByThisVersion
        ) { signIn("1") },
        State(
            "signed out by this version, another listener",
            "it belongs to nobody in particular",
            anotherListener.filterKeys {
                it in setOf(Data.SENDING, Data.LOGIN, Data.LISTENS, Data.DOWNLOAD_HEART)
            },
            ::signedOutByThisVersion
        ) { signIn("2") },
        State(
            "a sign-out that the end of the app cut off, the next start",
            "the sign-out keeps it",
            showsTheAccount - Data.DOWNLOAD_HEART,
            {
                signedInListener()
                opened("1")
                SignOutNote(app).write("1")
            }
        ) { app = startedAgain(app, base, prepare = ::ofTheTest) }
    )

    /** What there is, by its kind. An empty text stands for nothing. */
    private fun read(): Map<Data, String> {
        val local = app.library.localTracks()
        val hearts = app.library.favorites().map(Track::id)
        val queued = preferences("playback").getString("queue", null)
            ?.let { JsonCodec.decodeTracks(it).map(Track::id) }.orEmpty()
        val onPhone = setOf(own.id, second.id, download.id)
        val settings = app.settings.state.value
        fun text(ids: List<String>) = ids.sorted().joinToString()
        val token = app.sessions.scrobbleToken()
        return mapOf(
            Data.DOWNLOADS to text(local.filterNot(Track::isFile).map(Track::id)),
            Data.FILES to text(local.filter(Track::isFile).map(Track::id)),
            Data.PLAYLISTS to app.library.playlists()
                .map { it.title + " " + app.library.playlistTracks(it.id).size }.sorted()
                .joinToString(),
            Data.HISTORY to text(app.library.recent().map(Track::id)),
            Data.STATISTICS to app.library.exportPlays().size.takeIf { it > 0 }?.toString()
                .orEmpty(),
            Data.SETTINGS to listOf(
                settings.equalizer,
                settings.equalizerLevels,
                settings.autoplay,
                settings.welcomeDone
            ).joinToString(),
            Data.FILE_HEART to text(hearts.filter { it == own.id }),
            Data.OWN_IN_QUEUE to text(queued.filter(onPhone::contains)),
            Data.LYRICS to app.library.cache("shared", "lyrics:${played.id}").orEmpty(),
            Data.LOGIN to token?.let { "$it at ${settings.scrobbleServer}" }.orEmpty(),
            Data.SENDING to if (settings.scrobble && token != null) "on" else "",
            Data.LISTENS to app.library.pendingScrobbles(500).size.takeIf { it > 0 }
                ?.toString().orEmpty(),
            Data.DOWNLOAD_HEART to text(hearts.filter { it == download.id }),
            Data.STREAM_HEART to text(hearts.filter { it == saved.id || it == played.id }),
            Data.STREAM_IN_QUEUE to text(queued.filterNot(onPhone::contains)),
            Data.SEARCHES to preferences("search").getString("recent", null).orEmpty(),
            Data.LISTS to (app.library.cache("1", "albums")).orEmpty(),
            Data.WAITING_DOWNLOADS to text(app.downloads.list.rows(0, 10).map { it.track.id }),
            Data.WIDGET to WidgetState.read(app)?.title.orEmpty()
        )
    }

    /** A phone with the library of the release with the database version [version], as new. */
    private fun freshPhone(version: Int) {
        service?.destroy()
        service = null
        app = startedAgain(app, base, meanwhile = {
            val names = listOf(
                "settings",
                "search",
                "playback",
                "playback_place",
                "private_session",
                "widget"
            )
            for (name in names) preferences(name).edit().clear().commit()
            File(base.filesDir, "debug/events.log").delete()
            base.deleteDatabase("library.db")
            val target = base.getDatabasePath("library.db")
            File("src/androidTest/assets/upgrade/library-v$version.db").copyTo(target, true)
        }, prepare = ::ofTheTest)
    }

    private fun ofTheTest(next: OpenTuneApp) {
        val store = SecureSessionStore(next) { key }
        ReflectionHelpers.setField(next, "sessions\$delegate", lazyOf(store))
        next.replaceTidal(tidal.client)
    }

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
    }

    @After fun close() {
        service?.destroy()
        app.replaceTidal(null)
    }

    /** What differs from the row [state] on the library of [version]. */
    private fun differences(state: State, version: Int): List<String> {
        freshPhone(version)
        tidal.loseSession()
        state.setUp()
        val before = read()
        state.meet()
        val after = read()
        return Data.entries.mapNotNull { data ->
            val was = before.getValue(data)
            val goes = state.gone[data]
            val wanted = if (goes == null) was else ""
            val found = after.getValue(data)
            val row = "${state.name}, version $version: ${data.what}"
            when {
                goes != null && was.isEmpty() -> "$row is not there to be forgotten"
                found == wanted -> null
                goes == null -> "$row is kept because ${state.kept}, but is [$found] for [$was]"
                else -> "$row is forgotten because $goes, but is still [$found]"
            }
        }
    }

    /** Each state keeps and forgets what its row says. */
    private fun assertRowsHold(states: List<State>) {
        val differences = states.flatMap { state ->
            versions.flatMap { differences(state, it) }
        }
        assertEquals("Rows that differ", "", differences.joinToString("\n"))
    }

    // One test for each group of states, so that the parts of the many runs share them.
    @Test fun aListenerWhoNeverSignedInKeepsEverything() = assertRowsHold(neverSignedIn())

    @Test fun anUpdateWhileSignedInForgetsWhatItsRowSays() = assertRowsHold(
        signedInDuringTheUpdate()
    )

    @Test fun aSignOutOfAnEarlierVersionForgetsWhatItsRowSays() = assertRowsHold(signedOutEarlier())

    @Test fun aSignOutOfThisVersionForgetsWhatItsRowSays() = assertRowsHold(signedOutHere())
}
