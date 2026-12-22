package io.github.yyan115.opentune

/**
 * The faults of the app that the StrictMode checks of the device tests find, and that need a
 * larger change than a fix of the checks. Each entry names the frame of the app that breaks the
 * rule, the call of Android that it makes, and why the fault stays.
 *
 * The list may only shrink. A test does not fail for a violation that an entry covers. When the
 * line of the code that causes a fault is gone, a rule test fails, and the entry has to go with
 * it. A fault is fixed when the work moves off the main thread, and the entry is removed in the
 * same change.
 */
object KnownFaults {
    val all = listOf(
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.OpenTuneApp.debugLog_delegate\$lambda\$0",
            kinds = setOf("DiskReadViolation", "DiskWriteViolation"),
            line = "val debugLog by lazy { DebugLog(java.io.File(filesDir, \"debug/events." +
                "log\")) }",
            stack = listOf(
                "android.app.ContextImpl.getFilesDir(ContextImpl.java:852)",
                "io.github.yyan115.opentune.OpenTuneApp.debugLog_delegate\$lambda\$0(" +
                    "OpenTuneApp.kt:26)"
            ),
            reason = "Opens the debug log folder in Application.onCreate, on the main thread."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.LibraryStore.<init>",
            kinds = setOf("DiskReadViolation"),
            line = "private val artworkDirectory = File(context.applicationContext.filesDir, " +
                "\"artwork\")",
            stack = listOf(
                "android.app.ContextImpl.getFilesDir(ContextImpl.java:854)",
                "io.github.yyan115.opentune.data.LibraryStore.<init>(LibraryStore.kt:38)"
            ),
            reason = "Reads the folder of the app in the constructor, when the app first uses " +
                "it."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.PlaybackService.onCreate",
            kinds = setOf("DiskReadViolation"),
            line = "PreferencesStore(getSharedPreferences(\"output\", MODE_PRIVATE)),",
            stack = listOf(
                "android.app.ContextImpl.getSharedPreferences(ContextImpl.java:605)",
                "io.github.yyan115.opentune.playback.PlaybackService.onCreate(PlaybackService." +
                    "kt:225)"
            ),
            reason = "Opens the preferences of the output check in onCreate, at every start."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.PreferencesStore.read",
            kinds = setOf("DiskReadViolation"),
            line = "override fun read(): String? = preferences.getString(KEY, null)",
            stack = listOf(
                "android.app.SharedPreferencesImpl.awaitLoadedLocked(SharedPreferencesImpl." +
                    "java:283)",
                "io.github.yyan115.opentune.playback.PreferencesStore.read(OutputPolicy.kt:60)"
            ),
            reason = "Reads the saved output check in onCreate and waits for the preferences " +
                "file."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.WidgetState.preferences",
            kinds = setOf("DiskReadViolation"),
            line = "context.getSharedPreferences(FILE, Context.MODE_PRIVATE)",
            stack = listOf(
                "android.app.ContextImpl.getSharedPreferences(ContextImpl.java:605)",
                "io.github.yyan115.opentune.playback.WidgetState.preferences(NowPlayingWidget." +
                    "kt:22)"
            ),
            reason = "Opens the widget preferences when the service ends and when the song " +
                "changes."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.WidgetState.write",
            kinds = setOf("DiskReadViolation"),
            line = "preferences(context).edit().apply {",
            stack = listOf(
                "android.app.SharedPreferencesImpl.awaitLoadedLocked(SharedPreferencesImpl." +
                    "java:283)",
                "io.github.yyan115.opentune.playback.WidgetState.write(NowPlayingWidget.kt:38)"
            ),
            reason = "Writes the widget state, and the first access waits for the preferences " +
                "file."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.PlaybackService." +
                "playbackPreferences_delegate\$lambda\$0",
            kinds = setOf("DiskReadViolation"),
            line = "private val playbackPreferences by lazy { getSharedPreferences(" +
                "\"playback\", MODE_PRIVATE) }",
            stack = listOf(
                "android.app.ContextImpl.getSharedPreferences(ContextImpl.java:605)",
                "io.github.yyan115.opentune.playback.PlaybackService." +
                    "playbackPreferences_delegate\$lambda\$0(PlaybackService.kt:177)"
            ),
            reason = "Opens the preferences of the saved queue when the service first saves it."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.SecureSessionStore.<init>",
            kinds = setOf("DiskReadViolation"),
            line = "private val preferences = context.getSharedPreferences(\"private_session\", " +
                "Context.MODE_PRIVATE)",
            stack = listOf(
                "android.app.ContextImpl.getSharedPreferences(ContextImpl.java:605)",
                "io.github.yyan115.opentune.data.SecureSessionStore.<init>(SecureSessionStore." +
                    "kt:26)"
            ),
            reason = "Opens the session preferences in the constructor, when the app needs the " +
                "account."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.ui.MainViewModel.<init>",
            kinds = setOf("DiskReadViolation"),
            line = "recentSearches = application.getSharedPreferences(",
            stack = listOf(
                "android.app.ContextImpl.getSharedPreferences(ContextImpl.java:605)",
                "io.github.yyan115.opentune.ui.MainViewModel.<init>(MainViewModel.kt:177)"
            ),
            reason = "Reads the preferences of the search history and the player in the " +
                "constructor."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.SecureSessionStore.key",
            kinds = setOf("DiskReadViolation", "DiskWriteViolation"),
            line = "(store.getKey(alias, null) as? SecretKey)?.let { return it }",
            stack = listOf(
                "android.security.keystore2.AndroidKeyStoreSpi.engineGetKey(AndroidKeyStoreSpi." +
                    "java:123)",
                "io.github.yyan115.opentune.data.SecureSessionStore.key(SecureSessionStore." +
                    "kt:35)"
            ),
            reason = "Looks up or creates the Keystore key when a sign-in starts. The call " +
                "blocks."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.SecureSessionStore.writeEncrypted",
            kinds = setOf("DiskReadViolation", "DiskWriteViolation"),
            line = "init(Cipher.ENCRYPT_MODE, key())",
            stack = listOf(
                "javax.crypto.Cipher.init(Cipher.java:1162)",
                "io.github.yyan115.opentune.data.SecureSessionStore.writeEncrypted(" +
                    "SecureSessionStore.kt:52)"
            ),
            reason = "Starts a cipher with the Keystore key when a sign-in saves its state."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.SecureSessionStore.load",
            kinds = setOf("DiskReadViolation", "DiskWriteViolation"),
            line = "init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, " +
                "12)))",
            stack = listOf(
                "javax.crypto.Cipher.init(Cipher.java:1307)",
                "io.github.yyan115.opentune.data.SecureSessionStore.load(SecureSessionStore." +
                    "kt:81)"
            ),
            reason = "Starts a cipher with the Keystore key when the session is read."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.PartialDownload\$Companion.store",
            kinds = setOf("DiskReadViolation"),
            line = "context.getSharedPreferences(\"download_progress\", Context.MODE_PRIVATE)",
            stack = listOf(
                "android.app.ContextImpl.getSharedPreferences(ContextImpl.java:605)",
                "io.github.yyan115.opentune.data.PartialDownload\$Companion.store(" +
                    "PartialDownload.kt:66)"
            ),
            reason = "Opens the progress preferences while the card of a download is drawn."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.PartialDownload\$Companion.progress",
            kinds = setOf("DiskReadViolation"),
            line = "fun progress(context: Context, trackId: String): Int = store(context)." +
                "getInt(trackId, 0)",
            stack = listOf(
                "android.app.SharedPreferencesImpl.awaitLoadedLocked(SharedPreferencesImpl." +
                    "java:283)",
                "io.github.yyan115.opentune.data.PartialDownload\$Companion.progress(" +
                    "PartialDownload.kt:69)"
            ),
            reason = "Reads the saved progress of a download while its card is drawn."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.PlaybackService.saveQueue\$write",
            kinds = setOf("DiskReadViolation", "DiskWriteViolation"),
            line = "if (wait) editor.commit() else editor.apply()",
            stack = listOf(
                "android.app.SharedPreferencesImpl.-\$\$Nest\$menqueueDiskWrite(Unknown " +
                    "Source:0)",
                "io.github.yyan115.opentune.playback.PlaybackService.saveQueue\$write(" +
                    "PlaybackService.kt:1624)"
            ),
            reason = "Commits the queue in onDestroy, so that it is saved before the process " +
                "ends."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.DebugReport.storage",
            kinds = setOf("DiskReadViolation"),
            line = "StatFs(context.filesDir.path).availableBytes / 1e9",
            stack = listOf(
                "android.app.ContextImpl.getFilesDir(ContextImpl.java:854)",
                "io.github.yyan115.opentune.data.DebugReport.storage(DebugReport.kt:104)"
            ),
            reason = "Reads the free storage while the header of the debug log page is drawn."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.LibraryStore.folders",
            kinds = setOf("DiskReadViolation"),
            line = "while (cursor.moveToNext()) {",
            stack = listOf(
                "android.database.AbstractCursor.moveToPosition(AbstractCursor.java:252)",
                "io.github.yyan115.opentune.data.LibraryStore.folders(LibraryStore.kt:848)"
            ),
            reason = "Queries the music folders while the header of the debug log page is drawn."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.WidgetState.artwork",
            kinds = setOf("DiskReadViolation"),
            line = "private fun artwork(context: Context) = File(context.filesDir, " +
                "\"widget-artwork.png\")",
            stack = listOf(
                "android.app.ContextImpl.ensurePrivateDirExists(ContextImpl.java:809)",
                "io.github.yyan115.opentune.playback.WidgetState.artwork(NowPlayingWidget." +
                    "kt:23)"
            ),
            reason = "Checks the artwork file when the widget is updated, on the main thread."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.playback.WidgetState.artworkBitmap",
            kinds = setOf("DiskReadViolation"),
            line = "fun artworkBitmap(context: Context) = artwork(context).takeIf(" +
                "File::isFile)?.let {",
            stack = listOf(
                "io.github.yyan115.opentune.playback.WidgetState.artworkBitmap(" +
                    "NowPlayingWidget.kt:73)"
            ),
            reason = "Reads the artwork picture when the widget is updated, on the main thread."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.DownloadList.removeWaiting",
            kinds = setOf("DiskWriteViolation"),
            line = "library.writableDatabase.delete(\"download_queue\", \"failed=0\", null)",
            stack = listOf(
                "android.database.sqlite.SQLiteDatabase.delete(SQLiteDatabase.java:2039)",
                "io.github.yyan115.opentune.data.DownloadList.removeWaiting(DownloadList." +
                    "kt:126)"
            ),
            reason = "Deletes the waiting downloads from the database in MainViewModel.signOut."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.AppSettings.<init>",
            kinds = setOf("DiskReadViolation"),
            line = "context.getSharedPreferences(\"settings\", Context.MODE_PRIVATE)",
            stack = listOf(
                "android.content.ContextWrapper.getSharedPreferences(ContextWrapper.java:223)",
                "io.github.yyan115.opentune.data.AppSettings.<init>(AppSettings.kt:89)"
            ),
            reason = "Opens the settings preferences in the constructor, on the main thread."
        ),
        KnownFindings.Fault(
            frame = "io.github.yyan115.opentune.data.AppSettings.quality",
            kinds = setOf("DiskReadViolation"),
            line = "AudioQuality.valueOf(preferences.getString(key, fallback.name)!!)",
            stack = listOf(
                "android.app.SharedPreferencesImpl.getString(SharedPreferencesImpl.java:309)",
                "io.github.yyan115.opentune.data.AppSettings.quality(AppSettings.kt:91)"
            ),
            reason = "Reads the saved qualities in the constructor and waits for the file."
        )
    )
}
