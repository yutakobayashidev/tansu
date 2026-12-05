package com.yutakobayashi.yosuga.ui.common

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class NamePartsTest {
  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun componentsAreShownWithTheirNamesAndEmptyOnesAreLeftOut() {
    composeTestRule.setContent { Text(nameParts("山田;太郎;;;")) }

    composeTestRule.onNodeWithText("姓 山田 / 名 太郎").assertIsDisplayed()
  }

  @Test
  fun valueThatIsNotSplitIsShownAsItIs() {
    // 前の指示文で読んだ名刺には、区切りの無い値が残っている。
    composeTestRule.setContent { Text(nameParts("山田 太郎")) }

    composeTestRule.onNodeWithText("山田 太郎").assertIsDisplayed()
  }
}
