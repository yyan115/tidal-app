package io.github.yyan115.opentune

import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** A search finds a name as a keyboard types it, and does not wait for the search before it. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SearchOnThePhoneTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val file by lazy { File(app.filesDir, "search-on-the-phone.flac") }
    private val tidal = FakeTidal()

    private val start = object : ExternalResource() {
        override fun before() {
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            val sound = Uri.fromFile(file).toString()
            app.library.save(
                Track("local:halo", "Halo", "Beyoncé", localUri = sound, addedAt = 1)
            )
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false)
            }
        }

        override fun after() {
            val _ = file.delete()
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(start).around(screen)
        .around(ClosedKeyboard())

    private fun text(id: Int) = app.getString(id)

    private fun tap(label: String) {
        val button = hasText(label) and hasClickAction()
        screen.waitUntil(30_000) { screen.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        screen.onAllNodes(button).onFirst().performClick()
    }

    private fun type(more: String) = screen.onNode(hasSetTextAction()).performTextInput(more)

    private fun assertFound(title: String) = screen.waitUntil(10_000) {
        screen.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty()
    }

    // Fixes: Names with accents and searches that end in a space not found on the phone
    @Test fun theSearchPageFindsANameWithoutItsAccentAndWithASpaceAfterIt() {
        tap(text(R.string.nav_search))
        type("beyonce ")
        assertFound("Halo")
    }

    // Fixes: Names with accents and searches that end in a space not found on the phone
    @Test fun theSearchOfTheDeviceFindsANameWithoutItsAccent() {
        tap(text(R.string.nav_device))
        val model = ViewModelProvider(screen.activity)[MainViewModel::class.java]
        screen.waitUntil(20_000) { model.state.value.local.any { it.id == "local:halo" } }
        screen.onNodeWithTag("device-list")
            .performScrollToNode(hasSetTextAction())
        type("beyonce ")
        screen.onNodeWithTag("device-list").performScrollToNode(hasText("Halo"))
        assertFound("Halo")
    }

    private fun asked() = tidal.log.filter { it.startsWith("GET search?") }

    // Fixes: Search waiting for the answer to the search before it
    @Test fun whatIsTypedOnIsSearchedWithoutAWaitForTheSearchBefore() {
        // TIDAL answers no search until the test lets it.
        tidal.hold = "search"
        tap(text(R.string.nav_search))
        type("que")
        screen.waitUntil(10_000) { asked().any { "query=que" in it } }
        type("en")
        val from = SystemClock.uptimeMillis()
        screen.waitUntil(12_000) { asked().any { "query=queen" in it } }
        val took = SystemClock.uptimeMillis() - from
        assertTrue("The second search went out after $took ms", took < 8_000)
        screen.onNode(hasSetTextAction()).assertTextContains("queen")
        tidal.hold = null
    }
}
