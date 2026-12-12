package io.github.yyan115.opentune.playback

/**
 * Whether a controller that the media library calls untrusted is let in all the same, because it is an app with notification access that
 * Android hides from this app.
 *
 * Android trusts an app with notification access to control media, and that is how the app of a watch reaches the player. The media library
 * asks the same question, but it looks the app up first, and Android hides most apps from this app. The queries of the manifest show the apps
 * whose notification listener is exported. Gadgetbridge does not export its listener, so the library cannot find it and calls it untrusted.
 * Android's own check has the same limit. The list of the apps with notification access needs no lookup.
 *
 * A controller names its own app, so the name alone is not enough. An app that binds to the playback service becomes visible to this app. So
 * a caller with a visible app that names a hidden app gives a name that is not its own, and it stays out.
 *
 * @param name the app that the controller names.
 * @param withNotificationAccess the apps that have notification access.
 * @param visibleAppsOfCaller the apps of the caller that this app can see, which is none for a hidden app.
 */
internal fun isHiddenAppWithNotificationAccess(name: String, withNotificationAccess: Set<String>, visibleAppsOfCaller: List<String>): Boolean =
    name in withNotificationAccess && visibleAppsOfCaller.isEmpty()
