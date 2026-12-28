package io.github.yyan115.opentune

import android.content.Context
import java.io.File
import org.robolectric.util.ReflectionHelpers

/** The file of the preferences [name] of [app]. */
internal fun preferenceFile(app: Context, name: String) =
    File(File(app.dataDir, "shared_prefs"), "$name.xml")

/**
 * Makes a file of preferences one that cannot be written, as Android leaves it then. The app has
 * read the file by then, as a full storage still lets it.
 */
internal fun fill(app: Context, name: String) {
    val _ = app.getSharedPreferences(name, Context.MODE_PRIVATE).all
    val file = preferenceFile(app, name)
    val copy = File(file.path + ".bak")
    // Without a copy, Android would take the folder for it and write the file beside it.
    if (file.exists()) check(file.renameTo(copy)) else copy.writeText("<map />")
    check(file.mkdirs() && File(file, "x").createNewFile())
}

/** There is room again. The next start takes the copy, as Android does. */
internal fun makeRoom(app: Context, name: String) {
    val file = preferenceFile(app, name)
    val copy = File(file.path + ".bak")
    check(file.deleteRecursively() && (!copy.exists() || copy.renameTo(file)))
}

/**
 * Lets the next look at a file of preferences read it from the disk, as a new process does. What
 * still waits to be written is written first, so that it cannot land on the disk later.
 */
internal fun forgetReadPreferences() {
    ReflectionHelpers.callStaticMethod<Unit>(
        Class.forName("android.app.QueuedWork"),
        "waitToFinish"
    )
    ReflectionHelpers.setStaticField(
        Class.forName("android.app.ContextImpl"),
        "sSharedPrefsCache",
        null
    )
}
