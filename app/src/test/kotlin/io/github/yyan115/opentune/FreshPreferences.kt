package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The preferences of the app as the next start reads them after a kill: from the file, by an object
 * that has not seen the writes. What the app wrote but did not hand to the disk is not in them.
 */
object FreshPreferences {
    /** The preferences with the name, read from their file. */
    fun of(application: Application, name: String): SharedPreferences {
        ReflectionHelpers.callStaticMethod<Any?>(
            Class.forName("android.app.QueuedWork"),
            "waitToFinish"
        )
        val file = File(application.dataDir, "shared_prefs/$name.xml")
        return ReflectionHelpers.callConstructor(
            Class.forName("android.app.SharedPreferencesImpl"),
            ClassParameter.from(File::class.java, file),
            ClassParameter.from(Int::class.javaPrimitiveType!!, Context.MODE_PRIVATE)
        ) as SharedPreferences
    }

    /** A context whose preferences are all read from their files. */
    fun context(application: Application): Context = object : ContextWrapper(application) {
        override fun getSharedPreferences(name: String, mode: Int) = of(application, name)
    }
}
