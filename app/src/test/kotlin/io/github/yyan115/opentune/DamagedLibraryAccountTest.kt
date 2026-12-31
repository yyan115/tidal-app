package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.Downloads
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.REPAIR_PAUSE_MS
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

/** Two listeners on a phone whose library is damaged. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DamagedLibraryAccountTest {
    private val phone = DamagedPhone()
    private val storage get() = phone.storage
    private val library get() = phone.library

    /** A song of TIDAL that is on the phone as a download. */
    private val downloaded = DamagedPhone.song(3).copy(localUri = "content://downloads/3")

    @Before fun open() {
        WorkManagerTestInitHelper
            .initializeTestWorkManager(phone.app, Configuration.Builder().build())
        phone.startOver()
    }

    @After fun close() = phone.close()

    /** What the library holds of an account, and the hearts that need none. */
    private data class Held(val hearts: List<String>, val downloads: Int, val answer: String?)

    private fun held(library: LibraryStore = this.library, app: OpenTuneApp = phone.app) = Held(
        library.favorites().map { it.id }.sorted(),
        app.downloads.list.waiting() + app.downloads.list.failed(),
        library.cache("1", "albums")
    )

    /** The first listener uses the app, and then the library is damaged. */
    private fun damaged(app: OpenTuneApp = phone.app) {
        assertTrue(phone.signIn("1"))
        library.setFavorite(DamagedPhone.song(1), true)
        library.setFavorite(downloaded, true)
        library.save(DamagedPhone.own)
        library.setFavorite(DamagedPhone.own, true)
        library.cache("1", "albums", "[]")
        val _ = app.downloads.list.add((1..3).map { Download(DamagedPhone.song(it)) })
        app.downloads.list.fail("2", "network")
        library.close()
        DamagedLibraries.waits(phone.path)
        phone.restart()
    }

    private fun full() {
        storage.room = 0
    }

    private fun room() {
        storage.room = null
        storage.time += REPAIR_PAUSE_MS
    }

    private val afterASignOut = Held(listOf("3", DamagedPhone.own.id), 0, null)

    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (table): Library deleted without a message when its file is damaged
    @Test fun aSignOutIsWholeWheneverTheLibraryIsRepaired() {
        for (atTheSignOut in listOf(false, true)) {
            for (ends in listOf(false, true)) {
                phone.startOver()
                full()
                damaged()
                if (atTheSignOut) room()
                phone.signOut()
                if (ends) phone.restart()
                room()
                val _ = runCatching { library.playlists() }
                phone.settle()
                assertEquals("Repaired $atTheSignOut, ended $ends", afterASignOut, held())
            }
        }
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun nobodyElseSignsInWhileTheLibraryWaits() {
        full()
        damaged()
        phone.signOut()
        assertFalse("Another account is in", phone.signIn("2"))
        assertEquals("", phone.account)
        room()
        assertTrue(phone.signIn("2"))
        phone.settle()
        assertEquals(Held(listOf(DamagedPhone.own.id), 0, null), held())
    }

    /** A session that was lost is no sign-out, and leaves everything in the library. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun nothingReachesAnotherAccountAfterALostSession() {
        full()
        damaged()
        phone.loseSession()
        assertFalse("Another account is in", phone.signIn("2"))
        room()
        assertTrue(phone.signIn("2"))
        phone.settle()
        assertEquals(Held(listOf(DamagedPhone.own.id), 0, null), held())
    }

    @Test fun theListenerWhoIsBackKeepsWhatIsTheirs() {
        full()
        damaged()
        phone.signOut()
        assertFalse(phone.signIn("1"))
        room()
        assertTrue(phone.signIn("1"))
        phone.settle()
        assertEquals(Held(listOf("1", "3", DamagedPhone.own.id), 3, "[]"), held())
    }

    @Test fun theDownloadsGoOnAfterTheRepair() {
        full()
        damaged()
        fun jobs() = WorkManager.getInstance(phone.app).getWorkInfosForUniqueWork(Downloads.WORK)
            .get().count { !it.state.isFinished }
        val _ = WorkManager.getInstance(phone.app).cancelUniqueWork(Downloads.WORK).result.get()
        assertEquals(0, jobs())
        room()
        val _ = library.playlists()
        runUntil("the job of the downloads") { jobs() == 1 }
    }

    /** The changes that wait for TIDAL are those of the listener, and not older ones. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aHeartThatWasTakenAwayStaysAway() {
        assertTrue(phone.signIn("1"))
        library.setFavorite(DamagedPhone.song(1), true)
        library.queueFavorite("1", "1", true)
        library.setFavorite(DamagedPhone.song(1), false)
        library.queueFavorite("1", "1", false)
        full()
        library.close()
        DamagedLibraries.waits(phone.path)
        phone.restart()
        val change = runCatching { library.setFavorite(DamagedPhone.song(1), true) }
        assertTrue("A library that waits took a change", change.isFailure)
        room()
        assertFalse(library.isFavorite("1"))
        assertEquals(mapOf("1" to false), library.pendingFavorites("1"))
    }

    /** A file that nobody could read can hold something of the account. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aSignOutRemovesTheFilesThatGaveNothing() {
        assertTrue(phone.signIn("1"))
        repeat(2) {
            val _ = DamagedLibraries.damageHead(library)
            assertEquals(0, library.playlists().size)
        }
        assertEquals(2, DamagedLibraries.kept(phone.path).size)
        phone.signOut()
        assertEquals(0, DamagedLibraries.kept(phone.path).size)
    }

    /** The queue knows its songs, so the music needs no library. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theMusicGoesOnWhileTheLibraryWaits() {
        full()
        damaged()
        val item = onTheSide("the song") { phone.app.sources.resolve(DamagedPhone.own) }
        assertTrue(library.waits)
        assertEquals(DamagedPhone.own.localUri, item.localConfiguration?.uri.toString())
    }

    /** The app itself goes on with a sign-out when its library is in use again. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theAppFinishesASignOutAfterTheRepair() {
        val base: Context = phone.app.baseContext
        damaged()
        phone.app.library.close()
        DamagedLibraries.waits(phone.path)
        full()
        val app = startedAgain(phone.app, base) {
            it.replaceTidal(TwoListeners().client)
            val damage = ReflectionHelpers.getField<LibraryDamage>(it.library, "damage")
            ReflectionHelpers.setField(damage, "storage", storage)
        }
        val job = app.account.signOut(emptyList())
        runUntil("the sign-out") { job.isCompleted }
        assertTrue(app.library.waits)
        room()
        val _ = app.library.playlists()
        runUntil("the sign-out that goes on") { app.library.favorites().size == 2 }
        app.library.close()
        app.replaceTidal(null)
    }
}
