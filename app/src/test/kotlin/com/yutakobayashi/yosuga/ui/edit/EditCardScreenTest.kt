package com.yutakobayashi.yosuga.ui.edit

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class EditCardScreenTest {
  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private var state by mutableStateOf<EditCardUiState>(EditCardUiState.Editing(CardForm(fn = "山田 太郎", org = "サンプル商亊")))
  private var saves = 0

  private fun show() {
    composeTestRule.setContent {
      YosugaTheme {
        EditCardScreen(
          state = state,
          onBack = {},
          onChange = { state = EditCardUiState.Editing(it) },
          onSave = { saves++ },
        )
      }
    }
  }

  @Test
  fun typedValueIsPassedOnAndCanBeSaved() {
    show()

    composeTestRule.onNodeWithTag(EditCardTestTags.field("ORG")).performTextReplacement("株式会社サンプル商事")
    composeTestRule.onNodeWithTag(EditCardTestTags.SAVE).performScrollTo().assertIsEnabled().performClick()

    assertEquals("株式会社サンプル商事", (state as EditCardUiState.Editing).form.org)
    assertEquals(1, saves)
  }

  @Test
  fun cardWithoutANameCannotBeSaved() {
    show()

    composeTestRule.onNodeWithTag(EditCardTestTags.field("FN")).performTextReplacement("")

    composeTestRule.onNodeWithTag(EditCardTestTags.FN_REQUIRED).assertIsDisplayed()
    composeTestRule.onNodeWithTag(EditCardTestTags.SAVE).performScrollTo().assertIsNotEnabled()
  }

  @Test
  fun missingCardSaysSo() {
    state = EditCardUiState.Missing
    show()

    composeTestRule.onNodeWithTag(EditCardTestTags.MISSING).assertIsDisplayed()
  }
}
