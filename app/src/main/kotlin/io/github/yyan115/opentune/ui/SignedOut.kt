package io.github.yyan115.opentune.ui

/**
 * The state of the screens after the listener signed out. It is a new state that takes over only
 * what belongs to the device, by name. A new part of [AppState] is therefore forgotten at a
 * sign-out, unless it is named here.
 */
internal fun AppState.signedOut() = AppState(
    settings = settings,
    local = local,
    recent = recent,
    localPlaylists = localPlaylists,
    deviceFolders = deviceFolders,
    folderFiles = folderFiles,
    scans = scans,
    library = LibraryState(read = library.read),
    downloads = downloads,
    playback = playback,
    playingTrackQueued = playingTrackQueued,
    sleepEndsAt = sleepEndsAt,
    sleepAtTrackEnd = sleepAtTrackEnd,
    update = update
)
