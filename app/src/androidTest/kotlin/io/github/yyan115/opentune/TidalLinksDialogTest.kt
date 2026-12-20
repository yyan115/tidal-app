package io.github.yyan115.opentune

import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import io.github.yyan115.opentune.ui.AppLinks
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.OptionalPermissions
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The way to the links of TIDAL while TIDAL's own app has them. The two things of Android that it needs are replaced: who has the links, and the pages that open. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class TidalLinksDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val opened = mutableListOf<String>()
    private var held = true

    private fun show() = compose.setContent {
        OpenTuneTheme("light") {
            OptionalPermissions(openPage = { opened += it.data.toString() }, tidalHolds = { held })
        }
    }

    private fun text(id: Int) = compose.activity.getString(id)

    /** Leaves the app as a page of Android does, and comes back. */
    private fun leaveAndComeBack() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private val tidalPage get() = AppLinks.settings(AppLinks.TIDAL_APP).data.toString()
    private val ownPage get() = AppLinks.settings(compose.activity.packageName).data.toString()

    @Test fun theDialogNamesTheControlOfThisVersionOfAndroid() {
        show()
        compose.onNodeWithTag("setup-links").performClick()
        compose.onNodeWithText(
            text(
                if (Build.VERSION.SDK_INT >=
                    36
                ) {
                    R.string.links_owned_text_choice
                } else {
                    R.string.links_owned_text_switch
                }
            )
        ).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_cancel)).performClick()
        compose.runOnIdle { assertEquals("Cancel opens no page", emptyList<String>(), opened) }
    }

    @Test fun afterTidalGaveUpTheLinksThePageOfThisAppOpens() {
        show()
        compose.onNodeWithTag("setup-links").performClick()
        compose.onNodeWithText(text(R.string.links_owned_open)).performClick()
        held = false
        leaveAndComeBack()
        compose.runOnIdle { assertEquals(listOf(tidalPage, ownPage), opened) }
        leaveAndComeBack()
        compose.runOnIdle {
            assertEquals("The page opens once", listOf(tidalPage, ownPage), opened)
        }
    }

    @Test fun whileTidalStillHasTheLinksNoOtherPageOpens() {
        show()
        compose.onNodeWithTag("setup-links").performClick()
        compose.onNodeWithText(text(R.string.links_owned_open)).performClick()
        leaveAndComeBack()
        compose.runOnIdle { assertEquals(listOf(tidalPage), opened) }
    }
}
