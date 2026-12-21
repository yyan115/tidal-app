package io.github.yyan115.opentune.ui

import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver

/** The video overlay at one moment: the position of the video in milliseconds, and if it plays. */
data class VideoState(val position: Long, val playing: Boolean)

/**
 * The state of the video overlay, for device tests. Android gives only the properties that it
 * knows, such as stateDescription, to a screen reader, so a screen reader says nothing of this
 * one. A value that only a test needs goes into a key of this kind and never into a spoken
 * property.
 */
val VideoStateKey = SemanticsPropertyKey<VideoState>("VideoState")

var SemanticsPropertyReceiver.videoState by VideoStateKey
