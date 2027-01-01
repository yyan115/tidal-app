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
    library = LibraryState(read = library.read, failed = library.failed),
    downloads = downloads,
    // The songs of TIDAL leave the queue in the player. The name of the list that plays goes here.
    playback = playback.copy(source = ""),
    playingTrackQueued = playingTrackQueued,
    sleepEndsAt = sleepEndsAt,
    sleepAtTrackEnd = sleepAtTrackEnd,
    // A question about a list of the account goes with the account.
    questions = OpenQuestions(update = questions.update)
)
