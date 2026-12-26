package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Pinned to API 36 for Robolectric 4.16.1 compatibility
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun appContext_hasExpectedAppName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("RPF Editor", context.getString(R.string.app_name))
    }

    @Test
    fun navigationTabs_renderAndSwitchCleanly() {
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("open_archive_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_browser").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("browser_empty_open_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_settings").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("theme_option_dark").assertIsDisplayed()
    }
}
