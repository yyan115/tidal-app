package io.github.yyan115.opentune.pictures

import androidx.media3.common.util.UnstableApi
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pictures of the normal screen of the matrix, the first part of the screens. */
@UnstableApi
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class NormalScreenPicturesTest(screen: String) : ScreenPicturesTest(screen, "normal") {
    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun screens() = screensOf(0)
    }
}

/** The second part of the screens. */
@UnstableApi
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class NormalScreenPicturesSecondTest(screen: String) : ScreenPicturesTest(screen, "normal") {
    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun screens() = screensOf(1)
    }
}

/** The third part of the screens. */
@UnstableApi
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class NormalScreenPicturesThirdTest(screen: String) : ScreenPicturesTest(screen, "normal") {
    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun screens() = screensOf(2)
    }
}
