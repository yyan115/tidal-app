// The file keeps its name, although it does not match the name of the class.
@file:Suppress("ktlint:standard:filename")

package io.github.yyan115.opentune.data

/**
 * Every fault that the app writes into the debug log. A fault has one fixed text, and the line that reports it adds what is known about the case,
 * so that the log alone names the cause. Each fault has a test that causes it and reads its line, see `FaultCoverageRulesTest`.
 */
enum class Fault(val text: String) {
    // Audio output
    OUTPUT_STALLED("output stalled"),
    OUTPUT_STALLED_AGAIN("output stalled again, playback paused"),
    OUTPUT_ERROR("audio output error"),
    OUTPUT_FLOAT_REJECTED("24-bit output rejected"),
    BIT_PERFECT_REFUSED("bit-perfect output refused"),
    BIT_PERFECT_FAILED("bit-perfect output failed, playback paused"),
    BIT_PERFECT_UNAVAILABLE("bit-perfect unavailable, playback paused"),
    DECODER_ERROR("decoder error"),
    EQUALIZER_FAILED("equalizer failed"),

    // Player
    PLAYBACK_ERROR("playback error"),
    PLAYER_UNREACHABLE("player service unreachable"),
    LOAD_FAILED("loading failed"),

    // App
    CRASH("crash"),
    CRASH_NATIVE("crash in native code"),
    NOT_RESPONDING("app not responding"),
    KILLED_FOR_MEMORY("closed by Android to free memory"),
    SCREEN_FROZEN("screen frozen"),
    ACTIVITY_NOT_FOUND("no app to open"),

    // TIDAL and network
    SIGN_IN_FAILED("sign-in failed"),
    SESSION_UNREADABLE("saved session unreadable"),
    LIBRARY_LOAD_FAILED("library load failed"),
    LIBRARY_SYNC_FAILED("library sync failed"),
    PAGE_LOAD_FAILED("page load failed"),
    DETAIL_LOAD_FAILED("album or playlist load failed"),
    SEARCH_FAILED("search failed"),
    LINK_FAILED("link failed"),
    AUTOPLAY_FAILED("autoplay failed"),
    TIDAL_ACTION_FAILED("TIDAL action failed"),
    LYRICS_FAILED("lyrics load failed"),
    CAR_BROWSE_FAILED("car list load failed"),
    SCROBBLE_FAILED("listen upload failed"),
    UPDATE_CHECK_FAILED("update check failed"),

    // Downloads and files
    DOWNLOAD_FAILED("download failed"),
    DOWNLOAD_MOVE_FAILED("download move failed"),
    DOWNLOAD_FOLDER_UNUSABLE("download folder unusable"),
    FILE_DELETE_FAILED("file delete failed"),
    FOLDER_SCAN_FAILED("folder scan failed"),
    IMPORT_FAILED("import failed"),
    COVER_READ_FAILED("cover read failed"),

    // Stored data
    LIBRARY_WRITE_FAILED("library write failed"),
    LIBRARY_UNREADABLE("library entry unreadable"),
    CACHE_UNREADABLE("cached data unreadable"),
    QUEUE_UNREADABLE("saved queue unreadable"),
    PLAYLIST_SAVE_FAILED("playlist save failed"),
    BACKUP_FAILED("backup failed"),
    RESTORE_FAILED("restore failed"),
    LOG_EXPORT_FAILED("debug log export failed"),
    WIDGET_FAILED("widget update failed")
}
