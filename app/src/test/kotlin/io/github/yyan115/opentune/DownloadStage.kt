package io.github.yyan115.opentune

import android.content.Context
import android.database.sqlite.SQLiteException
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.google.common.util.concurrent.Futures
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.CutFileRecord
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadMigration
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.DownloadWorker
import io.github.yyan115.opentune.data.MigrateDownloadsWorker
import io.github.yyan115.opentune.data.PartialDownload
import java.io.File
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** The address of a download that an earlier version kept as segments begins with this. */
private const val SEGMENTS = "opentune-offline:"

/** The files in which the app notes the files of downloads that are not saved. */
private val notes = listOf("unsaved-download-files.txt", "cut-download-files.txt")

/** The writes that a download makes in the library. */
private val writes = listOf(
    "INSERT ON tracks",
    "UPDATE ON tracks",
    "INSERT ON download_files",
    "UPDATE ON download_queue",
    "DELETE ON download_queue"
)

/**
 * The app with one song to download, a TIDAL that answers without a network and a [FakeStorage].
 * The real worker downloads the song, and the stage stops it on the way. The places where it can be
 * stopped are the calls that the download makes to the outside and the changes that it shows: each
 * request, each call to the storage, each percent and each change of the library and of the queue.
 * What the app writes into its own files lies between two of these places.
 */
@UnstableApi
class DownloadStage(
    private val segments: Boolean,
    private val picked: Boolean,
    renames: Boolean,
    private val parts: List<ByteArray> = List(3) { Random(it).nextBytes(4_000) }
) : AutoCloseable {
    val song = Track("2600101", "Stop Song", "Stop Artist")
    private val first = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    var app: OpenTuneApp = first
        private set
    val storage = FakeStorage.install(first).also { it.renames = renames }

    private val whole = parts.reduce(ByteArray::plus)

    val size get() = whole.size

    /** The files that a network answers with its login page, once each. */
    val pages = CopyOnWriteArraySet<String>()

    /** The bytes of the song that TIDAL has sent. */
    @Volatile var sent = 0
        private set

    /** The places that the run has passed. */
    val places = mutableListOf<String>()

    @Volatile private var atEach: (Int) -> Unit = {}
    private var watchers = CoroutineScope(SupervisorJob())
    private var job: Job? = null
    private var worker: DownloadWorker? = null

    @Volatile private var signOut: Job? = null

    @Volatile private var passing = false

    /** The network of the phone. Every request without one fails, as on a phone. */
    @Volatile var network = PhoneNetwork.WIFI
        set(value) {
            field = value
            value.use(app)
        }

    /**
     * What TIDAL answers in the place of a good answer, as the status with the body, or null for a
     * good answer. An error is a connection that breaks.
     */
    @Volatile var trouble: (Request) -> Pair<Int, String>? = { null }

    /** How many seconds TIDAL asks to wait for with each trouble that has an answer, if it does. */
    @Volatile var retryAfter: Int? = null

    /**
     * The format that TIDAL names for a song. The audio of the stage is no FLAC, so its segments
     * make no file when TIDAL calls them that.
     */
    @Volatile var codec: (String) -> String = { "mp4a.40.2" }

    /** The picture that the picture server of TIDAL gives, or null when it has none. */
    var picture: ByteArray? = null

    /** Whether the job of the next run is one that waited until Android had room. */
    @Volatile var forRoom = false

    /** What the job of the next run was queued with, in the place of [forRoom], and its starts. */
    var input: Data? = null
    var starts = 1

    /** What the last run of the job told Android. */
    var result: ListenableWorker.Result? = null
        private set

    init {
        // The app of the test environment cleans up when it starts, on a thread of its own. The
        // stage starts apps of its own, which that must not reach.
        val start = ReflectionHelpers.getField<CoroutineScope>(first.downloads, "scope")
        runBlocking { start.coroutineContext.job.cancelAndJoin() }
        // A run that ends can queue the next job. The jobs of this WorkManager wait for a network
        // that never comes, so the stage runs them itself.
        WorkManagerTestInitHelper.initializeTestWorkManager(first)
        app = newApp()
        app.settings.update {
            it.copy(
                quality = AudioQuality.HIGH,
                downloadOnWifi = false,
                downloadFolder = if (picked) storage.tree.toString() else ""
            )
        }
        storage.step = ::reach
        clear()
    }

    private fun newApp(): OpenTuneApp = OpenTuneApp().also {
        ReflectionHelpers.callInstanceMethod<Unit>(
            it,
            "attach",
            ClassParameter.from(Context::class.java, first.baseContext)
        )
    }

    /** Ends the app, so that the next one can open its files. */
    override fun close() {
        watchers.cancel()
        flushSettings()
        app.library.close()
        app.sources.cache.release()
    }

    private fun reach(place: String) {
        if (!passing) return
        val number = synchronized(places) {
            places += place
            places.size - 1
        }
        atEach(number)
    }

    /** Puts the TIDAL of the test into the app and watches what the app shows. */
    private fun connect() {
        val http = answeringClient(::answer)
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                account(),
                http,
                apiBase = "https://api.example.test/v1/"
            )
        )
        app.downloads.waitScale = 0.0
        watchers.cancel()
        watchers = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        watch("a percent", app.downloads.transfer)
        watch("a change of the library", app.library.changes)
        watch("a change of the queue", app.downloads.list.changes)
    }

    // The flow tells an unconfined watcher in the thread that changes it, at the change.
    private fun watch(name: String, flow: Flow<*>) {
        watchers.launch { flow.collect { reach(name) } }
    }

    private fun account() = object : SessionStore {
        private var session: Session? =
            Session("access", "refresh", System.currentTimeMillis() + 86_400_000, "9", "US")

        override fun read() = session

        override fun write(session: Session) {
            this.session = session
        }

        override fun clear() {
            session = null
        }
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val name = request.url.pathSegments.last()
        reach("a request for $name")
        if (network == PhoneNetwork.NONE) throw UnknownHostException("No address: $name")
        val made = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("")
        trouble(request)?.let { (status, body) ->
            retryAfter?.let { val _ = made.header("Retry-After", "$it") }
            return made.code(status).body(body.toResponseBody()).build()
        }
        picture?.takeIf { request.url.host == "resources.tidal.com" }?.let {
            val type = "image/jpeg".toMediaType()
            return made.code(200).body(it.toResponseBody(type)).build()
        }
        ofTheSession[name]?.let { return made.code(200).body(it.toResponseBody()).build() }
        val from = request.header("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
        val audio = when (name) {
            "song.m4a" -> whole
            "init.mp4" -> parts[0]
            else -> name.removePrefix("seg").removeSuffix(".m4s").toIntOrNull()?.let(parts::get)
        }
        if (pages.remove(name)) {
            return made.code(200).header("Content-Type", "text/html")
                .body("<html>Log in</html>".toResponseBody("text/html".toMediaType())).build()
        }
        return when {
            audio == null -> made.code(200).body(stream(songOf(request)).toResponseBody())

            from != null && from >= audio.size -> made.code(416)
                .header("Content-Range", "bytes */${audio.size}").body("".toResponseBody())

            else -> {
                val rest = audio.copyOfRange(from ?: 0, audio.size)
                sent += rest.size
                made.code(if (from == null) 200 else 206)
                    .header("Content-Range", "bytes ${from ?: 0}-${audio.size - 1}/${audio.size}")
                    .body(rest.toResponseBody())
            }
        }.build()
    }

    // TIDAL gives a stream another address with each answer.
    private var address = 0

    /** What TIDAL says about the stream of a song: segments, or one file. */
    private fun stream(id: String): String {
        address++
        val manifest = if (segments) {
            """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"
            mediaPresentationDuration="PT${parts.size - 1}S" minBufferTime="PT1S"
            profiles="urn:mpeg:dash:profile:isoff-on-demand:2011"><Period><AdaptationSet
            mimeType="audio/mp4"><Representation id="1" codecs="${codec(id)}" bandwidth="320000"
            audioSamplingRate="44100"><BaseURL>https://audio.example.test/$id/$address/</BaseURL><SegmentTemplate
            timescale="1" duration="1" startNumber="1" initialization="init.mp4"
            media="seg${'$'}Number${'$'}.m4s"/></Representation></AdaptationSet></Period></MPD>"""
        } else {
            JSONObject().put("mimeType", "audio/mp4").put("codecs", "mp4a.40.2")
                .put(
                    "urls",
                    JSONArray().put("https://audio.example.test/$id/$address/song.m4a")
                ).toString()
        }
        val type = if (segments) "application/dash+xml" else "application/vnd.tidal.bts"
        return JSONObject().put("audioQuality", "HIGH").put("manifestMimeType", type)
            .put("manifest", Base64.getEncoder().encodeToString(manifest.toByteArray())).toString()
    }

    fun queue() {
        val _ = app.downloads.list.add(listOf(Download(song)))
    }

    /**
     * One run of the job, which works until nothing waits. [at] hears the number of each place in
     * the moment in which the run reaches it.
     */
    fun run(at: (Int) -> Unit = {}) {
        val running = TestListenableWorkerBuilder<DownloadWorker>(app)
            // The name of Downloads.FOR_ROOM, which the code before the fix does not have.
            .setInputData(input ?: workDataOf("for_room" to forRoom))
            .setRunAttemptCount(starts)
            .build()
        worker = running
        pass(at) {
            try {
                result = running.doWork()
            } catch (error: Exception) {
                // A job that Android stopped ends with the error of its last call, and a job whose
                // library cannot be written ends as failed.
                if (!running.isStopped && error !is SQLiteException) throw error
            }
        }
    }

    /** Runs [action] and tells [at] the number of each place that it reaches. */
    private fun pass(at: (Int) -> Unit, action: suspend () -> Unit) = runBlocking {
        places.clear()
        atEach = at
        val next = launch(Dispatchers.IO, CoroutineStart.LAZY) {
            passing = true
            try {
                action()
            } finally {
                passing = false
            }
        }
        job = next
        next.start()
        // A sign-out runs a part of its steps on the main thread, which is this one.
        while (!next.isCompleted || signOut?.isCompleted == false) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(1)
        }
        signOut = null
        atEach = {}
    }

    /**
     * Makes the song a download of an earlier version, which is the segments of the song and no
     * file of its own.
     */
    fun makeOld() {
        queue()
        run { if (places[it] == "before the new row") stopByAndroid() }
        app.downloads.list.remove(song.id)
        PartialDownload.forgetProgress(app, song.id)
        app.library.save(song.copy(localUri = "$SEGMENTS//${song.id}", quality = "AAC"))
    }

    val old get() = app.library.get(song.id)?.localUri?.startsWith(SEGMENTS) == true

    /** Moves the download of an earlier version into a file. */
    fun move(at: (Int) -> Unit = {}) = pass(at) {
        DownloadMigration(app).move(app.library.get(song.id)!!)
    }

    /**
     * Runs the job that moves downloads of earlier versions, and says what it told Android. With
     * [notificationRefused], Android lets the job show no notification, as it does from version 12
     * on for a job that starts while the app is in the background.
     */
    fun migrate(notificationRefused: Boolean = false): ListenableWorker.Result? {
        var told: ListenableWorker.Result? = null
        val builder = TestListenableWorkerBuilder<MigrateDownloadsWorker>(app)
        if (notificationRefused) {
            builder.setForegroundUpdater { _, _, _ ->
                Futures.immediateFailedFuture(
                    IllegalStateException("Not allowed to start a foreground service")
                )
            }
        }
        pass({}) { told = builder.build().doWork() }
        return told
    }

    /** The covers that the last run asked TIDAL for. */
    val covers get() = places.count { it.endsWith(".jpg") }

    /** Android stops the job, as it does when the network of its rule goes away. */
    fun stopByAndroid() {
        ReflectionHelpers.callInstanceMethod<Unit>(
            worker!!,
            "stop",
            ClassParameter.from(Int::class.javaPrimitiveType!!, 1)
        )
        job!!.cancel()
    }

    /**
     * The listener signs out, and the run stands still until the app has forgotten the account. A
     * place inside a step of the library or of the turns holds the lock that the sign-out needs,
     * so the run goes on there, and the sign-out follows after that step.
     *
     * The sign-out interrupts the thread of the download, and that is this one. The interruption is
     * for the call of the download that comes next, so it is kept for it.
     */
    fun signOut() {
        val leaving = app.account.signOut(emptyList()).also { signOut = it }
        val turns = ReflectionHelpers.getField<Any>(app.downloads, "turns")
        var interrupted = false
        while (!leaving.isCompleted && !Thread.holdsLock(app.library) && !Thread.holdsLock(turns) &&
            !app.library.writableDatabase.inTransaction()
        ) {
            try {
                Thread.sleep(1)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    /** Every write to the storage, to the notes of the app and to the library fails from now on. */
    fun fill() {
        storage.full = true
        // A note is written under another name first. A folder with that name stands in its way.
        notes.forEach { File(app.filesDir, "$it.new").mkdirs() }
        writes.forEachIndexed { number, write ->
            app.library.writableDatabase.execSQL(
                "CREATE TRIGGER IF NOT EXISTS full_$number BEFORE $write BEGIN " +
                    "SELECT RAISE(ABORT, 'database or disk is full'); END"
            )
        }
    }

    fun makeRoom() {
        storage.full = false
        notes.forEach { File(app.filesDir, "$it.new").delete() }
        writes.indices.forEach {
            app.library.writableDatabase.execSQL("DROP TRIGGER IF EXISTS full_$it")
        }
    }

    /** The app without any song, as after its installation. */
    fun clear() {
        makeRoom()
        app.downloads.list.removeWaiting()
        app.downloads.list.removeFailed()
        listOf("tracks", "download_files").forEach {
            app.library.writableDatabase.delete(it, null, null)
        }
        PartialDownload(app, song.id).drop()
        DownloadRetry.forget(song.id)
        notes.forEach { File(app.filesDir, it).delete() }
        storage.clear()
        sent = 0
        network = PhoneNetwork.WIFI
        trouble = { null }
        retryAfter = null
        forRoom = false
        input = null
        starts = 1
        codec = { "mp4a.40.2" }
        connect()
    }

    /** What the app wrote about its downloads, for the message of a test that fails. */
    fun log(): List<String> = app.debugLog.entries().filter {
        it.category in setOf(DebugLog.Category.DL, DebugLog.Category.ERROR)
    }.map { it.text }.takeLast(5)

    val saved get() = app.library.get(song.id)?.onDevice == true
    val waits get() = app.downloads.list.waits(song.id)

    /**
     * What the device holds and the lists of the app do not say, and the other way round: a file
     * without its song, a song without its file or with a cut one, a note of a file that is gone,
     * and what a try kept of a song that does not wait.
     */
    fun wrong(): List<String> = wrongFiles() + wrongNotes()

    fun wrongFiles(): List<String> = buildList {
        val files = storage.files()
        val songs = app.library.localTracks().map { it.localUri.orEmpty() }
            .filterNot { it.startsWith(SEGMENTS) }
        files.filter { it.uri !in songs }.forEach { add("the file ${it.name} has no song") }
        songs.filter { uri -> files.none { it.uri == uri } }.forEach { add("a song has no file") }
        files.filter { it.uri in songs && (it.hidden || !it.bytes.contentEquals(whole)) }
            .forEach { add("the file ${it.name} of a song is not whole") }
        if (saved && waits) add("the song is saved and still waits")
    }

    private fun wrongNotes(): List<String> = buildList {
        if (app.downloads.unsaved.entries().isNotEmpty()) add("a file is still noted as unsaved")
        if (CutFileRecord(File(app.filesDir, notes[1])).entries().isNotEmpty()) {
            add("a file is still on record as cut")
        }
        if (!waits && !old) {
            if (PartialDownload.kept(app).isNotEmpty()) add("a percentage is kept")
            File(app.filesDir, "downloads").list().orEmpty().forEach {
                add("${it.take(4)} is kept")
            }
            if (app.sources.cache.keys.isNotEmpty()) add("segments are kept")
        }
    }

    // What a stop of the whole app leaves is what is on the storage of the device at that moment.
    private val kept get() = listOf("files", "databases", "shared_prefs").map {
        File(app.dataDir, it)
    }

    private fun flushSettings() {
        val _ = ReflectionHelpers.callStaticMethod<Any?>(
            Class.forName("android.app.QueuedWork"),
            "waitToFinish"
        )
    }

    // The log of the app has a thread of its own that can write at any time, so it is left out.
    private fun parts(folder: File) = folder.listFiles().orEmpty().filter { it.name != "debug" }

    // Each copy has the time of its original, by which the app knows some files.
    private fun copy(from: File, to: File) {
        parts(to).forEach { it.deleteRecursively() }
        parts(from).flatMap { it.walk() }.forEach {
            val target = File(to, it.relativeTo(from).path)
            if (it.isDirectory) target.mkdirs() else it.copyTo(target)
            target.setLastModified(it.lastModified())
        }
    }

    /** Copies what the device would hold if the app were stopped now, and gives the folder. */
    fun photograph(name: String): File {
        flushSettings()
        val photo = File(app.cacheDir, "stops/$name")
        kept.forEach { copy(it, File(photo, it.name)) }
        return photo
    }

    /** Starts the app again on the device as [photograph] found it. */
    fun startFrom(photo: File) {
        close()
        kept.forEach { copy(File(photo, it.name), it) }
        // Android keeps the settings of a process in memory, and the new process reads the files.
        ReflectionHelpers.setStaticField(
            Class.forName("android.app.ContextImpl"),
            "sSharedPrefsCache",
            null
        )
        app = newApp()
        DownloadRetry.forget(song.id)
        sent = 0
        connect()
    }

    /** The clean-up that each start of the app and each run of the job begin with. */
    fun cleanUp() = app.downloads.cleanUp()
}

/** The answers to a renewal of the session and to a sign-in. */
private val ofTheSession = mapOf(
    "token" to """{"access_token":"new","refresh_token":"new","expires_in":3600}""",
    "sessions" to """{"userId":"9","countryCode":"US"}"""
)

/** The song that a request for a stream or for the audio of a stream is about. */
fun songOf(request: Request): String = request.url.pathSegments.let { parts ->
    parts.getOrNull(parts.indexOf("tracks") + 1).orEmpty()
}
