package io.github.yyan115.opentune

import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/**
 * Lets every thread of the test do what it was told so far. The player and Android hand work to
 * threads of their own, which no time of the test waits for.
 */
fun idleEveryThread() = ShadowLooper.getAllLoopers().filter { it.thread.isAlive }
    .forEach { shadowOf(it).idle() }
