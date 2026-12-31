package io.github.yyan115.opentune

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The files of preferences on a device that takes long for one write that is waited for, the first
 * one after [slow] was set. It goes on when [written] is open, and after [seconds] without that.
 */
internal class SlowStorage(context: Context, private val seconds: Long = 2) :
    ContextWrapper(context) {
    val writing = CountDownLatch(1)
    val written = CountDownLatch(1)

    /** Set when the write was waited for longer than the test lets it take. */
    @Volatile var waitedFor = false

    @Volatile var slow = false

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        storage(super.getSharedPreferences(name, mode)) {
            if (slow) {
                slow = false
                writing.countDown()
                waitedFor = !written.await(seconds, TimeUnit.SECONDS)
            }
            true
        }
}

/** The preferences [real], whose commit writes only when [mayWrite] says so. */
internal fun storage(real: SharedPreferences, mayWrite: () -> Boolean): SharedPreferences =
    object : SharedPreferences by real {
        override fun edit(): SharedPreferences.Editor {
            val editor = real.edit()
            return Proxy.newProxyInstance(
                SlowStorage::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, arguments ->
                if (method.name == "commit") {
                    mayWrite() && editor.commit()
                } else {
                    method.invoke(editor, *arguments.orEmpty())
                    proxy
                }
            } as SharedPreferences.Editor
        }
    }
