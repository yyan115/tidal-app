package io.github.yyan115.opentune.pictures

import androidx.media3.common.util.UnstableApi
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pictures of a phone on its side, the first part of the screens. */
@UnstableApi
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w852dp-h393dp-land-xhdpi")
class TurnedNormalScreenPicturesTest(screen: String) : ScreenPicturesTest(screen, "turned normal") {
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
@Config(qualifiers = "w852dp-h393dp-land-xhdpi")
class TurnedNormalScreenPicturesSecondTest(screen: String) :
    ScreenPicturesTest(screen, "turned normal") {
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
@Config(qualifiers = "w852dp-h393dp-land-xhdpi")
class TurnedNormalScreenPicturesThirdTest(screen: String) :
    ScreenPicturesTest(screen, "turned normal") {
    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun screens() = screensOf(2)
    }
}

/** The pictures of a tablet on its side, the first part of the screens. */
@UnstableApi
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h600dp-land-xhdpi")
class TurnedWideScreenPicturesTest(screen: String) : ScreenPicturesTest(screen, "turned wide") {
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
@Config(qualifiers = "w960dp-h600dp-land-xhdpi")
class TurnedWideScreenPicturesSecondTest(screen: String) :
    ScreenPicturesTest(screen, "turned wide") {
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
@Config(qualifiers = "w960dp-h600dp-land-xhdpi")
class TurnedWideScreenPicturesThirdTest(screen: String) :
    ScreenPicturesTest(screen, "turned wide") {
    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun screens() = screensOf(2)
    }
}
