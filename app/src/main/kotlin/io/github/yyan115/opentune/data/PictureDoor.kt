package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.core.PictureAddress

/**
 * Whether the app may load the picture at [address]. The screens, the notification, the widget, the
 * controllers and the export of a song all ask here. The tests of a debug build have their picture
 * server on the phone itself.
 */
fun mayLoadPicture(address: String): Boolean =
    PictureAddress.allowed(address) || (BuildConfig.DEBUG && PictureAddress.ofThisPhone(address))
