package io.github.yyan115.opentune

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The pictures of own files after the files of the phone changed, or a copy of one was cut. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class CoverChangesOnAPhoneTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val resolver get() = app.contentResolver
    private val artwork get() = File(app.filesDir, "artwork")
    private lateinit var scenario: ActivityScenario<MainActivity>

    private val model: MainViewModel
        get() {
            var found: MainViewModel? = null
            scenario.onActivity { found = ViewModelProvider(it)[MainViewModel::class.java] }
            return checkNotNull(found)
        }

    @Before fun open() {
        app.settings.update { it.copy(welcomeDone = true) }
        artwork.deleteRecursively()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun close() {
        scenario.close()
        artwork.deleteRecursively()
        for (kept in resolver.persistedUriPermissions) {
            resolver.releasePersistableUriPermission(
                kept.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    private fun asset(name: String) = instrumentation.context.assets.open(name).use {
        it.readBytes()
    }

    private fun write(tree: Uri, name: String, bytes: ByteArray) {
        val root = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        val there = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            "${DocumentsContract.getTreeDocumentId(tree)}/$name"
        )
        val exists = runCatching { resolver.openInputStream(there)?.close() }.isSuccess
        val file = if (exists) {
            there
        } else {
            checkNotNull(
                DocumentsContract.createDocument(resolver, root, "application/octet-stream", name)
            )
        }
        checkNotNull(resolver.openOutputStream(file, "wt")).use { it.write(bytes) }
    }

    /** Waits for the end of a scan, which the caller has seen begin with the job that it joined. */
    private fun scanned() {
        val end = System.currentTimeMillis() + 30_000
        while (app.folders.scans.value.isNotEmpty()) {
            check(System.currentTimeMillis() < end) { "The scan did not end" }
            Thread.sleep(100)
        }
    }

    private fun add(tree: Uri) {
        runBlocking { model.addDeviceFolder(tree).join() }
        scanned()
    }

    private fun song(tree: Uri): Track =
        app.library.localTracks().single { it.localUri.orEmpty().startsWith("$tree/") }

    private fun shown(tree: Uri) =
        File(checkNotNull(Uri.parse(song(tree).artwork).path)).readBytes()

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun aNewPictureOfAFolderIsShownAfterTheNextScan() {
        val tree = OutsidePicker(scenario).folder("covers-${System.nanoTime()}", songs = 1)
        val first = ByteArray(3_000) { (it % 251).toByte() }
        val second = ByteArray(2_000) { (it % 7).toByte() }
        write(tree, "cover.jpg", first)
        add(tree)
        assertArrayEquals(first, shown(tree))
        write(tree, "cover.jpg", second)
        val music = app.library.folders().single { it.uri == tree.toString() }
        runBlocking { model.rescanDeviceFolder(music.id).join() }
        scanned()
        assertArrayEquals("The old picture stays", second, shown(tree))
    }

    // Fixes: Changed or half-written covers of own files staying wrong
    @Test fun aPictureInsideAFileThatWasCutShortIsWrittenAgain() {
        val tree = OutsidePicker(scenario).folder("embedded-${System.nanoTime()}")
        val audio = asset("cover-a1.flac")
        write(tree, "Embedded.flac", audio)
        val source = File(app.filesDir, "embedded-probe.flac").apply { writeBytes(audio) }
        val picture = MediaMetadataRetriever().run {
            setDataSource(source.path)
            checkNotNull(embeddedPicture).also { release() }
        }
        source.delete()
        val name = MessageDigest.getInstance("SHA-256").digest(picture)
            .joinToString("") { "%02x".format(it) }.take(24)
        artwork.mkdirs()
        File(artwork, "embedded_$name.jpg").writeBytes(picture.copyOf(picture.size / 2))
        add(tree)
        assertArrayEquals("The cut picture stays", picture, shown(tree))
    }
}
