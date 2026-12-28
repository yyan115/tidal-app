package io.github.yyan115.opentune

import android.os.Handler
import android.os.Looper
import android.view.View
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.OnBackInvokedDefaultInput
import androidx.navigationevent.OnBackInvokedInput
import androidx.navigationevent.OnBackInvokedOverlayInput
import androidx.test.filters.SdkSuppress
import io.github.yyan115.opentune.ui.AppDialog
import io.github.yyan115.opentune.ui.AppMenu
import io.github.yyan115.opentune.ui.AppSheet
import io.github.yyan115.opentune.ui.OpenTuneTheme
import java.util.function.BooleanSupplier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * Android sends the start, the progress and the end of a back swipe to a window as messages of the
 * main thread. A window can close between any two of them, and a menu takes its input out of the
 * back dispatcher when it does. The messages that are still on their way must then be ignored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
@SdkSuppress(minSdkVersion = 34)
class BackSwipeOnAClosedWindowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var shown by mutableStateOf<Kind?>(null)
    private var inside: View? = null

    // Android 16 turns this on for an app that targets it. Robolectric leaves it off, and no
    // window then takes a callback of the app.
    @Before fun handBackSwipesToTheApp() {
        ReflectionHelpers.callInstanceMethod<Any?>(
            compose.activity.applicationInfo,
            "setEnableOnBackInvokedCallback",
            ClassParameter(Boolean::class.javaPrimitiveType, true)
        )
    }

    /** The windows of the app. */
    private enum class Kind { Menu, Dialog, Sheet }

    /** The moment at which a window closes, as seen from the swipe. */
    private enum class Closes { BeforeTheStart, DuringTheSwipe }

    @Test fun aWindowThatClosesAsASwipeBackArrivesIgnoresTheSwipe() {
        compose.setContent { OpenTuneTheme("dark") { Windows() } }
        val failures = mutableListOf<String>()
        for (kind in Kind.entries) {
            for (closes in Closes.entries) {
                runCatching { swipeAsItCloses(kind, closes) }
                    .onFailure { failures += "$kind, $closes: ${it.message}" }
                compose.runOnIdle { shown = null }
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    private fun swipeAsItCloses(kind: Kind, closes: Closes) {
        val swipe = open(kind)
        if (closes == Closes.DuringTheSwipe) swipe.start()
        close()
        if (closes == Closes.BeforeTheStart) swipe.start()
        swipe.end()
    }

    /** The messages of the test above reach the window: a whole swipe on it closes it. */
    @Test fun aSwipeBackOnAnOpenWindowClosesIt() {
        compose.setContent { OpenTuneTheme("dark") { Windows() } }
        for (kind in Kind.entries) {
            val swipe = open(kind)
            swipe.start()
            swipe.end()
            compose.waitUntil(5_000) { shown == null }
        }
    }

    @Composable private fun Windows() {
        val close = { shown = null }
        AppMenu(shown == Kind.Menu, close) {
            KeepTheView()
            DropdownMenuItem(text = { Text("Item") }, onClick = {})
        }
        if (shown == Kind.Dialog) AppDialog(close, title = { KeepTheView() })
        if (shown == Kind.Sheet) AppSheet(close) { KeepTheView() }
    }

    @Composable private fun KeepTheView() {
        val view = LocalView.current
        SideEffect { inside = view }
    }

    private fun open(kind: Kind): Swipe {
        inside = null
        compose.runOnIdle { shown = kind }
        compose.waitForIdle()
        return compose.runOnIdle { Swipe(checkNotNull(inside) { "$kind did not open" }) }
    }

    private fun close() {
        compose.runOnIdle { shown = null }
        compose.waitForIdle()
        compose.runOnIdle { assertFalse(checkNotNull(inside).isAttachedToWindow) }
    }

    /**
     * A swipe on the window around [view], sent the way the window manager sends it: to the object
     * that Android makes for the callback of the window, which posts each step to the main thread.
     */
    private inner class Swipe(view: View) {
        private val dispatcher: Any = ReflectionHelpers.callInstanceMethod(
            ReflectionHelpers.callInstanceMethod<Any>(view, "getViewRootImpl"),
            "getOnBackInvokedDispatcher"
        )

        // The test holds the callback, so that it is there for as long as the messages arrive.
        private val callback: OnBackInvokedCallback =
            checkNotNull(ReflectionHelpers.callInstanceMethod(dispatcher, "getTopCallback"))
        private val receiver = receiverOf(dispatcher, callback)

        init {
            val name = callback.javaClass.name
            assertTrue("The window has $name", name.startsWith("androidx.navigationevent."))
        }

        fun start() {
            val tracker: Any = ReflectionHelpers.getField(dispatcher, "mTouchTracker")
            val eventClass = Class.forName("android.window.BackMotionEvent")
            val targetClass = Class.forName("android.view.RemoteAnimationTarget")
            val event: Any = ReflectionHelpers.callInstanceMethod(
                tracker,
                "createStartEvent",
                ClassParameter(targetClass, null)
            )
            send("onBackStarted", ClassParameter(eventClass, event))
        }

        fun end() = send("onBackInvoked")

        private fun send(step: String, vararg parameters: ClassParameter<*>) =
            compose.runOnUiThread {
                ReflectionHelpers.callInstanceMethod<Any?>(receiver, step, *parameters)
                shadowOf(Looper.getMainLooper()).idle()
            }
    }

    private fun receiverOf(dispatcher: Any, callback: OnBackInvokedCallback): Any {
        val constructor = Class.forName(
            "android.window.WindowOnBackInvokedDispatcher\$OnBackInvokedCallbackWrapper"
        ).declaredConstructors
            .single { OnBackInvokedCallback::class.java in it.parameterTypes }
            .apply { isAccessible = true }
        val arguments = constructor.parameterTypes.map { type ->
            when {
                type == OnBackInvokedCallback::class.java -> callback

                type == Handler::class.java -> ReflectionHelpers.getField(dispatcher, "mHandler")

                type == BooleanSupplier::class.java -> BooleanSupplier { false }

                type == Runnable::class.java -> Runnable {}

                type == Boolean::class.javaPrimitiveType -> false

                type.simpleName == "BackTouchTracker" ->
                    ReflectionHelpers.getField(dispatcher, "mTouchTracker")

                type.simpleName == "BackProgressAnimator" ->
                    ReflectionHelpers.getField(dispatcher, "mProgressAnimator")

                else -> error("Android asks for $type")
            }
        }
        return constructor.newInstance(*arguments.toTypedArray())
    }

    /** One message of Android to the callback that the library registers. */
    private enum class Step { Start, Progress, Cancel, Invoke }

    /** Every order in which Android sends them, with no more than two steps of progress. */
    private val orders: List<List<Step>> = buildList {
        add(listOf(Step.Invoke))
        add(listOf(Step.Cancel))
        for (progress in 0..2) {
            for (end in listOf(Step.Cancel, Step.Invoke)) {
                add(listOf(Step.Start) + List(progress) { Step.Progress } + end)
            }
        }
    }

    @Test fun noMessageOfASwipeClosesTheAppAfterItsInputIsGone() {
        val inputs = listOf<(OnBackInvokedDispatcher) -> OnBackInvokedInput>(
            ::OnBackInvokedDefaultInput,
            ::OnBackInvokedOverlayInput
        )
        val failures = mutableListOf<String>()
        for ((number, input) in inputs.withIndex()) {
            for (order in orders) {
                for (delivered in order.indices) {
                    for (dispose in listOf(false, true)) {
                        val case = "input $number, $order, closed after $delivered, $dispose"
                        runCatching { Library(input).closeDuring(order, delivered, dispose) }
                            .onFailure { failures += "$case: ${it.message}" }
                    }
                }
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    /** The messages of the test above reach a handler while the input is there. */
    @Test fun everyMessageOfASwipeReachesTheHandlerWhileTheInputIsThere() {
        for (order in orders) {
            val library = Library(::OnBackInvokedOverlayInput)
            order.forEach(library::send)
            assertEquals("$order", order, library.heard)
        }
    }

    /**
     * The input of the library on a window that keeps the callback that it registers. As on a
     * phone, a callback that is taken out while a swipe is under way hears that it is cancelled.
     */
    private class Library(makeInput: (OnBackInvokedDispatcher) -> OnBackInvokedInput) :
        OnBackInvokedDispatcher {
        val heard = mutableListOf<Step>()
        private var callback: OnBackInvokedCallback? = null
        private var swiping = false
        private val dispatcher = NavigationEventDispatcher()
        private val input = makeInput(this)

        init {
            dispatcher.addHandler(handler())
            dispatcher.addInput(input)
        }

        /** Closes the window after [delivered] messages, and sends the rest of the [order]. */
        fun closeDuring(order: List<Step>, delivered: Int, dispose: Boolean) {
            order.take(delivered).forEach(::send)
            if (dispose) dispatcher.dispose() else dispatcher.removeInput(input)
            val before = heard.toList()
            order.drop(delivered).forEach(::send)
            assertEquals("The handler heard of a swipe after the window closed", before, heard)
        }

        fun send(step: Step) {
            val receiver = checkNotNull(callback) as OnBackAnimationCallback
            val event = BackEvent(0f, 0f, 0f, BackEvent.EDGE_LEFT)
            swiping = step == Step.Start || step == Step.Progress
            when (step) {
                Step.Start -> receiver.onBackStarted(event)
                Step.Progress -> receiver.onBackProgressed(event)
                Step.Cancel -> receiver.onBackCancelled()
                Step.Invoke -> receiver.onBackInvoked()
            }
        }

        override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
            this.callback = callback
        }

        override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
            if (!swiping) return
            swiping = false
            (callback as OnBackAnimationCallback).onBackCancelled()
        }

        private fun handler() = object : NavigationEventHandler<NavigationEventInfo>(
            initialInfo = NavigationEventInfo.None,
            isBackEnabled = true
        ) {
            override fun onBackStarted(event: NavigationEvent) {
                heard += Step.Start
            }

            override fun onBackProgressed(event: NavigationEvent) {
                heard += Step.Progress
            }

            override fun onBackCancelled() {
                heard += Step.Cancel
            }

            override fun onBackCompleted() {
                heard += Step.Invoke
            }
        }
    }
}
