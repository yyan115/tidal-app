package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.CarouselLayout
import io.github.yyan115.opentune.core.CarouselModule
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import java.io.IOException
import java.time.Duration
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** What the debug log says about a page that did not load. It never says which one it was. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PageFaultLinesTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val sessions = object : SessionStore {
        override fun read() = Session("token", "r", Long.MAX_VALUE, "1", "US")
        override fun write(session: Session) = Unit
        override fun clear() = Unit
    }

    @Before fun theConnectionIsLost() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        val lost = OkHttpClient.Builder().addInterceptor { throw IOException("Connection reset") }
        app.replaceTidal(TidalClient({ ClientIdentity("", "") }, sessions, lost.build()))
    }

    @After fun close() = app.replaceTidal(null)

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!condition()) {
            assertTrue("After 20 s: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
        }
    }

    private fun faults() = app.debugLog.entries().filter { it.category == Category.ERROR }

    // Fixes: Number of a mix, artist or album in the debug log
    // Fixes the kind (table): Number of a mix, artist or album in the debug log
    @Test fun noLineAboutAPageHoldsItsNumber() {
        val numbers = listOf("000677013868a58ee74f90daf2dfd6", "4061234", "90061234")
        val routes = listOf(
            PageRoute.mix(numbers[0]) to "pages/mix",
            PageRoute.artist(numbers[1]) to "pages/artist",
            PageRoute.album(numbers[2]) to "pages/album",
            PageRoute.path("pages/data/${numbers[1]}") to "pages/data/{id}",
            PageRoute.Home to PageRoute.Home.path
        )
        val pages = PagesViewModel(app)
        val row = CarouselModule(
            "row",
            "Row",
            CarouselLayout.ALBUMS,
            emptyList(),
            dataPath = "pages/data/row",
            total = 9
        )
        for ((route, name) in routes) {
            val before = faults().size
            // The kept page is damaged, the page does not load, and neither does more of a row.
            app.library.cache("1", "page:${route.key}", "{damaged")
            pages.load(route)
            until("the page ${route.key}") { pages.state.value[route.key]?.loading == false }
            pages.loadMore(route.key, row)
            until("three faults of ${route.key}") { faults().size >= before + 3 }
            val lines = faults().drop(before).map { it.text }
            assertEquals("$lines", emptyList<String>(), numbers.filter { it in "$lines" })
            assertTrue("$name in $lines", lines.all { name in it })
        }
    }
}
