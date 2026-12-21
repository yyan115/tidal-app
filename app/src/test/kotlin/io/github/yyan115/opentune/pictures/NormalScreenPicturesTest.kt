package io.github.yyan115.opentune.pictures

import androidx.media3.common.util.UnstableApi
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pictures of the normal screen of the matrix. */
@UnstableApi
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class NormalScreenPicturesTest(screen: String) : ScreenPicturesTest(screen, "normal")
