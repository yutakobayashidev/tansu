package com.yutakobayashi.yosuga.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// 一般的なスマホの画面。Robolectric の既定（320x470dp）では画面外になる要素がある。
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class SettingsScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private fun setContent(state: SettingsUiState) {
    composeTestRule.setContent { YosugaTheme { SettingsScreen(state, {}, {}, {}, {}, {}, {}) } }
  }

  @Test
  fun emptySettings_disableSaveAndConnectionCheck() {
    setContent(SettingsUiState())

    composeTestRule.onNodeWithTag(SettingsTestTags.SAVE).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(SettingsTestTags.CHECK_CONNECTION).assertIsNotEnabled()
    composeTestRule
      .onNodeWithText(composeTestRule.activity.getString(R.string.settings_check_requires_saved))
      .assertExists()
  }

  @Test
  fun savedSettings_enableConnectionCheckAndShowResult() {
    setContent(
      SettingsUiState(
        baseUrl = "https://api.example.com/v1",
        model = "model-a",
        hasSavedApiKey = true,
        isSavedSettingsComplete = true,
        connectionCheck =
          ConnectionCheckState.Done(com.yutakobayashi.yosuga.data.settings.ConnectionCheckResult.Unauthorized(401)),
      )
    )

    composeTestRule.onNodeWithTag(SettingsTestTags.SAVE).assertIsEnabled()
    composeTestRule.onNodeWithTag(SettingsTestTags.CHECK_CONNECTION).assertIsEnabled()
    composeTestRule
      .onNodeWithText(composeTestRule.activity.getString(R.string.settings_check_unauthorized, 401))
      .assertExists()
  }

  @Test
  fun singleAuthMethod_hidesChoice() {
    setContent(SettingsUiState())

    composeTestRule.onNodeWithTag(SettingsTestTags.AUTH_METHOD).assertDoesNotExist()
    composeTestRule.onNodeWithTag(SettingsTestTags.BASE_URL).assertExists()
  }

  @Test
  fun otherAuthMethodSelected_showsItsSettingsInsteadOfByo() {
    var selected by mutableStateOf("byo")
    composeTestRule.setContent {
      YosugaTheme {
        SettingsScreen(
          uiState = SettingsUiState(),
          onBack = {},
          onBaseUrlChange = {},
          onModelChange = {},
          onApiKeyChange = {},
          onSave = {},
          onCheckConnection = {},
          authMethods = listOf("byo", "other"),
          selectedAuthMethod = selected,
          onSelectAuthMethod = { selected = it },
          methodSettings = { id -> Text("settings of $id") },
        )
      }
    }

    composeTestRule.onNodeWithTag(SettingsTestTags.AUTH_METHOD).assertExists()
    composeTestRule.onNodeWithTag(SettingsTestTags.BASE_URL).assertExists()

    composeTestRule.onNodeWithTag(SettingsTestTags.authMethodOption("other")).performClick()

    composeTestRule.onNodeWithTag(SettingsTestTags.authMethodOption("other")).assertIsSelected()
    composeTestRule.onNodeWithText("settings of other").assertExists()
    composeTestRule.onNodeWithTag(SettingsTestTags.BASE_URL).assertDoesNotExist()
  }
}
