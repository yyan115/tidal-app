package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.companion.PickerActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Picks folders and files of another app in the screen of [scenario], so that Android grants the
 * access to them as after a pick of the listener. The access lasts as long as that screen does,
 * unless the app keeps it.
 */
class OutsidePicker(private val scenario: ActivityScenario<MainActivity>) {
    /** A folder named [name] with [songs] songs. */
    fun folder(name: String, songs: Int = 0): Uri = checkNotNull(pick(name, songs).data)

    /** [count] files. */
    fun files(count: Int): List<Uri> {
        val clip = checkNotNull(pick(null, count).clipData)
        return (0 until clip.itemCount).map { clip.getItemAt(it).uri }
    }

    private fun pick(folder: String?, songs: Int): Intent {
        val test = InstrumentationRegistry.getInstrumentation().context.packageName
        val intent = Intent()
            .setComponent(ComponentName(test, PickerActivity::class.java.name))
            .putExtra(PickerActivity.SONGS, songs)
        folder?.let { intent.putExtra(PickerActivity.FOLDER, it) }
        val answered = CountDownLatch(1)
        var answer: ActivityResult? = null
        scenario.onActivity { screen ->
            screen.activityResultRegistry.register(
                "outside-${picks.incrementAndGet()}",
                StartActivityForResult()
            ) {
                answer = it
                answered.countDown()
            }.launch(intent)
        }
        check(answered.await(60, TimeUnit.SECONDS)) { "The picker did not answer" }
        return checkNotNull(answer?.data) { "The picker answered nothing" }
    }

    private companion object {
        val picks = AtomicInteger()
    }
}
