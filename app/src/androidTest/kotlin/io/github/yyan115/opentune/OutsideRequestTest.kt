package io.github.yyan115.opentune

import android.app.SearchManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Another app, or Android itself, opens OpenTune with a request. The request is carried out once,
 * and one that cannot be read does not close the app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OutsideRequestTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val file by lazy { File(app.filesDir, "outside-request.flac") }
    private val river by lazy { song("local:river", "River walk") }
    private val harbour by lazy { song("local:harbour", "Harbour") }

    private val songs = object : ExternalResource() {
        override fun before() {
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            app.library.save(river)
            app.library.save(harbour)
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false)
            }
        }

        override fun after() {
            val _ = file.delete()
        }
    }
    private val compose = createEmptyComposeRule()
    private val outputs = AndroidOutputs()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(outputs).around(LibraryCleanup()).around(songs).around(compose)

    private fun song(id: String, title: String) =
        Track(id, title, "Artist", localUri = Uri.fromFile(file).toString(), addedAt = 1)

    private fun spoken() = Intent(app, MainActivity::class.java)
        .setAction("android.media.action.MEDIA_PLAY_FROM_SEARCH")
        .putExtra(SearchManager.QUERY, "river")

    private fun ActivityScenario<MainActivity>.model(): MainViewModel {
        lateinit var model: MainViewModel
        onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
        return model
    }

    /** The screen of a test is drawn and acts only while the test waits for it. */
    private fun waitFor(what: String, done: () -> Boolean) = compose.waitUntil(what, 20_000, done)

    /**
     * The song plays on for three seconds of its own. A request that ran again would have put
     * another song in its place by then.
     */
    private fun assertPlaysOn(model: MainViewModel, id: String) {
        val from = model.position.value
        waitFor("the song to play on") {
            assertEquals(id, model.state.value.playback.track?.id)
            model.position.value >= from + 3_000
        }
    }

    /** The log holds the lines of earlier tests as well, and drops its oldest ones as it grows. */
    private val began = System.currentTimeMillis()

    /** How often a spoken request has been carried out in this test, as the debug log holds it. */
    private fun voiceRequests() =
        app.debugLog.entries().count { it.at >= began && "voice request:" in it.text }

    // Fixes: Spoken request starting again after a change of the theme or from recent apps
    @Test fun aSpokenRequestDoesNotStartAgainWhenTheScreenIsBuiltAgain() {
        ActivityScenario.launch<MainActivity>(spoken()).use { screen ->
            val model = screen.model()
            waitFor("the spoken request") { model.state.value.playback.track?.id == river.id }
            // The listener then plays something else, and the phone changes to its dark theme.
            screen.onActivity { model.play(listOf(harbour)) }
            waitFor("the other song") { model.state.value.playback.track?.id == harbour.id }
            screen.recreate()
            assertPlaysOn(model, harbour.id)
            assertEquals(1, voiceRequests())
        }
    }

    // Fixes: Spoken request starting again after a change of the theme or from recent apps
    @Test fun aSpokenRequestDoesNotStartAgainFromTheRecentApps() {
        val again = spoken().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ActivityScenario.launch<MainActivity>(again).use { screen ->
            val model = screen.model()
            waitFor("the player") { model.state.value.playback.known }
            // The listener then asks for a song. A request that came with the start would have been
            // carried out before this one.
            screen.onActivity { model.playFromSearch(harbour.title) }
            waitFor("the song asked for") { model.state.value.playback.track?.id == harbour.id }
            assertPlaysOn(model, harbour.id)
            assertEquals(1, voiceRequests())
        }
    }

    // Fixes: Message about an expired sign-in on every return from recent apps
    @Test fun aSignInAnswerFromTheRecentAppsIsNotUsedAgain() {
        val answer = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("tidal://login/auth?code=used&state=used"))
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        // The answer leaves the intent at once, so the screen is not followed by its intent.
        val screen = instrumentation.startActivitySync(
            answer.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            // The screen carries out what its intent holds while it is first drawn, and a sign-in
            // that it has no request for is refused at once.
            waitFor("the screen") {
                compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            var error: String? = null
            instrumentation.runOnMainSync {
                val model = ViewModelProvider(screen as MainActivity)[MainViewModel::class.java]
                error = model.state.value.error
            }
            assertNull(error)
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
        }
    }

    // Fixes: Crash when another app opens OpenTune with data that cannot be read
    @Test fun aRequestThatCannotBeReadOpensTheApp() {
        val request = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        request.replaceExtras(unreadable())
        app.startActivity(request)
        waitFor("the screen") { front() != null }
        // The second time the screen stands already, and takes the request as a new one.
        app.startActivity(request)
        assertTheAppStays()
    }

    @Test fun aMediaButtonThatCannotBeReadLeavesTheAppOpen() {
        openTheApp()
        // Android tells the last receiver of an ordered broadcast that the others are done with it.
        val handled = AtomicBoolean()
        val last = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = handled.set(true)
        }
        val button = Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(
            ComponentName(app, "androidx.media3.session.MediaButtonReceiver")
        ).replaceExtras(unreadable())
            // Android sends a media button among the foreground broadcasts. Among the other ones
            // it would wait for all before it, such as the one that tells every app of the start
            // of the phone.
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        app.sendOrderedBroadcast(button, null, last, null, 0, null, null)
        waitFor("the receiver of the media button") { handled.get() }
        assertTheAppStays()
    }

    // Fixes: Crash when another app opens OpenTune with data that cannot be read
    @Test fun aStartOfThePlayerThatCannotBeReadLeavesTheAppOpen() {
        openTheApp()
        app.startService(
            Intent(app, PlaybackService::class.java).setAction(Intent.ACTION_MEDIA_BUTTON)
                .replaceExtras(unreadable())
        )
        assertTheAppStays()
    }

    private fun openTheApp() {
        app.startActivity(
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        waitFor("the screen") { front() != null }
    }

    /**
     * A request that closes the app does so while it is handled, and takes the test with it. So the
     * app is asked for a song after it, and Android hands the two over in this order.
     */
    private fun assertTheAppStays() {
        app.startActivity(
            spoken().putExtra(SearchManager.QUERY, harbour.title)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        waitFor("the answer to the next request") {
            var playing: String? = null
            front()?.let { screen ->
                instrumentation.runOnMainSync {
                    val model = ViewModelProvider(screen)[MainViewModel::class.java]
                    playing = model.state.value.playback.track?.id
                }
            }
            // The screen names a song as soon as it asks for it, and an output plays it only when
            // the player has it. A test that ends before that leaves the request on its way, and
            // it fills the queue of the next test.
            playing == harbour.id && outputs.playedMs() > 0
        }
        val screen = checkNotNull(front())
        instrumentation.runOnMainSync { screen.finish() }
    }

    private fun front(): MainActivity? {
        var found: MainActivity? = null
        instrumentation.runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()
        }
        return found
    }

    /** Extras that hold an object of a class that no app has, as another app can send them. */
    private fun unreadable(): Bundle {
        val written = Parcel.obtain()
        Bundle().apply { putParcelable("value", ForeignValue()) }.writeToParcel(written, 0)
        val bytes = written.marshall()
        written.recycle()
        val name = ForeignValue::class.java.name
        val gone = name.replace("ForeignValue", "MissingValue")
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_8)) {
            val from = name.toByteArray(charset)
            val at = (0..bytes.size - from.size).firstOrNull { start ->
                from.indices.all { bytes[start + it] == from[it] }
            } ?: continue
            gone.toByteArray(charset).copyInto(bytes, at)
            val read = Parcel.obtain()
            read.unmarshall(bytes, 0, bytes.size)
            read.setDataPosition(0)
            return checkNotNull(read.readBundle(ForeignValue::class.java.classLoader))
        }
        error("The name of the class is not in the parcel")
    }
}

/** A value of the app that sends a request. */
class ForeignValue : Parcelable {
    override fun describeContents() = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeInt(1)

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<ForeignValue> {
            override fun createFromParcel(source: Parcel) =
                ForeignValue().also { val _ = source.readInt() }

            override fun newArray(size: Int) = arrayOfNulls<ForeignValue>(size)
        }
    }
}
