package com.yutakobayashi.yosuga.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** `yosuga.siwc` が無効なビルドだけで走る。認証方式の登録は実際の配線を使う。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// 一般的なスマホの画面。Robolectric の既定（320x470dp）では画面外になる要素がある。
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class FlaggedAuthMethodScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun settings_showOnlyByoWithoutAuthMethodChoice() {
    val selection = composeTestRule.activity.appContainer.authMethodSelection
    assertEquals(listOf("byo"), selection.methods.map { it.id })

    composeTestRule.setContent {
      val selected by selection.selectedId.collectAsState()
      YosugaTheme {
        SettingsScreen(
          uiState = SettingsUiState(),
          onBack = {},
          onBaseUrlChange = {},
          onModelChange = {},
          onApiKeyChange = {},
          onSave = {},
          onCheckConnection = {},
          authMethods = selection.methods.map { it.id },
          selectedAuthMethod = selected,
          onSelectAuthMethod = selection::select,
        )
      }
    }

    composeTestRule.onNodeWithTag(SettingsTestTags.AUTH_METHOD).assertDoesNotExist()
    composeTestRule.onNodeWithTag(SettingsTestTags.BASE_URL).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SettingsTestTags.API_KEY).assertIsDisplayed()
  }
}
