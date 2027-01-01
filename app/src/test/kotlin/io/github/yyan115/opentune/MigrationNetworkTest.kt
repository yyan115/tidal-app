package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A download of an earlier version moves into a file, and the cover for the tags of that file is
 * the one thing of it that comes over the network. It comes only over a network that downloads may
 * use, and the song stays as it is until there is one.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class MigrationNetworkTest {
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        ApplicationProvider.getApplicationContext<OpenTuneApp>()
    )

    private data class Phone(
        val network: PhoneNetwork,
        val wifiOnly: Boolean,
        val offline: Boolean = false
    )

    /**
     * Tries to move one download of an earlier version on each of [phones] in turn, and says for
     * each whether the cover was asked for and whether the song has its file then.
     */
    private fun move(codec: String, phones: List<Phone>): List<Pair<Boolean, Boolean>> {
        val parts = FragmentedSongs.parts(FragmentedSongs.bytes(FragmentedSongs.both.first()))
        return DownloadStage(segments = true, picked = false, renames = true, parts).use {
            it.codec = { codec }
            it.picture = byteArrayOf(-1, -40, -1, -32)
            it.makeOld()
            val song = checkNotNull(it.app.library.get(it.song.id))
            it.app.library.save(song.copy(artwork = COVER))
            phones.map { phone ->
                it.app.settings.update { settings ->
                    settings.copy(downloadOnWifi = phone.wifiOnly, offline = phone.offline)
                }
                it.network = phone.network
                val _ = it.migrate()
                (it.covers > 0) to !it.old
            }
        }
    }

    // Fixes: Cover of an older download fetched over mobile data with downloads set to Wi-Fi only
    // Fixes the kind (table): Cover of an older download fetched over mobile data with downloads set to Wi-Fi only
    @Test fun aDownloadOfAnEarlierVersionMovesOnlyWhenItsCoverMayBeFetched() {
        val phones = listOf(
            Phone(PhoneNetwork.MOBILE, wifiOnly = true) to (false to false),
            Phone(PhoneNetwork.WIFI, wifiOnly = false, offline = true) to (false to false),
            Phone(PhoneNetwork.WIFI, wifiOnly = true) to (true to true)
        )
        assertEquals(
            phones,
            phones.map { it.first }.zip(move("mp4a.40.2", phones.map { it.first }))
        )
    }

    // Fixes: Cover of an older download fetched over mobile data with downloads set to Wi-Fi only
    @Test fun aFlacDownloadOfAnEarlierVersionWaitsForWiFiToo() {
        val phone = Phone(PhoneNetwork.MOBILE, wifiOnly = true)
        assertEquals(listOf(false to false), move("flac", listOf(phone)))
    }

    @Test fun aJobThatMayNotShowItsNotificationMovesTheSongAllTheSame() {
        val parts = FragmentedSongs.parts(FragmentedSongs.bytes(FragmentedSongs.both.first()))
        DownloadStage(segments = true, picked = false, renames = true, parts).use {
            it.makeOld()
            val _ = it.migrate(notificationRefused = true)
            assertEquals("The song has its file", false, it.old)
        }
    }

    @Test fun theJobThatMovesThemWaitsForTheNetworkOfTheDownloads() {
        val stage = PageStage(total = 1).also { it.connect() }
        stage.app.library.save(
            Track("1", "Old", "Artist", localUri = "opentune-offline://1", artwork = COVER)
        )
        val _ = MainViewModel(stage.app)
        fun jobs() = WorkManager.getInstance(stage.app)
            .getWorkInfosForUniqueWork("migrate-downloads").get()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (jobs().isEmpty() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        assertEquals(NetworkType.UNMETERED, jobs().single().constraints.requiredNetworkType)
    }

    private companion object {
        const val COVER = "https://resources.tidal.com/images/a/b/c/320x320.jpg"
    }
}
