package io.github.yyan115.opentune

import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PagesViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The pages that a long visit keeps in memory. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PageMemoryTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val screens = ViewModelStore()

    @After fun close() = screens.clear()

    // Fixes: Memory of opened pages growing without a limit
    // Fixes the kind (table): Memory of opened pages growing without a limit
    @Test fun aLongVisitKeepsTheNewestPages() {
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val pages = ViewModelProvider(screens, factory)[PagesViewModel::class.java]
        val routes = (1..OPENED).flatMap {
            listOf(PageRoute.artist("$it", "Artist"), PageRoute.album("$it", "Album"))
        }
        routes.forEachIndexed { index, route ->
            pages.load(route)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(minOf(index + 1, KEPT), pages.state.value.size)
            assertTrue(route.key in pages.state.value)
        }
    }

    private companion object {
        const val KEPT = 60
        const val OPENED = 100
    }
}
