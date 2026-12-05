package com.yutakobayashi.yosuga.ui.home

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.ImageProgress
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AC13: 設定未完了なら設定へ誘導する。解析ボタン自体はレビュー画面にあり、ReviewScreenTest で確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// 一般的なスマホの画面。Robolectric の既定（320x470dp）では画面外になる要素がある。
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class HomeScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private fun string(id: Int) = composeTestRule.activity.getString(id)

  @Test
  fun incompleteSettingsGuidesToSettings() {
    var settingsOpened = 0
    composeTestRule.setContent {
      YosugaTheme { HomeScreen(isSettingsComplete = false, onOpenSettings = { settingsOpened++ }) }
    }

    composeTestRule.onNodeWithTag(HomeTestTags.SETTINGS_REQUIRED_NOTICE).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.settings_required_title)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.settings_required_action)).performClick()
    assertEquals(1, settingsOpened)
  }

  @Test
  fun completingSettingsHidesNotice() {
    var complete by mutableStateOf(false)
    composeTestRule.setContent { YosugaTheme { HomeScreen(isSettingsComplete = complete, onOpenSettings = {}) } }
    composeTestRule.onNodeWithTag(HomeTestTags.SETTINGS_REQUIRED_NOTICE).assertIsDisplayed()

    complete = true

    composeTestRule.onNodeWithTag(HomeTestTags.SETTINGS_REQUIRED_NOTICE).assertDoesNotExist()
  }

  /** ADR 0014: 両面の名刺の表にだけ「両面」の印を出す。 */
  @Test
  fun twoSidedFrontIsMarked() {
    val front = FolderImage("content://tree/document/front.jpg", "front.jpg", 2, 1, ImageProgress.Unprocessed, isTwoSided = true)
    val single = FolderImage("content://tree/document/single.jpg", "single.jpg", 1, 1, ImageProgress.Unprocessed)
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(isSettingsComplete = true, onOpenSettings = {}, folder = FolderUiState.Loaded("名刺", listOf(front, single)))
      }
    }

    composeTestRule.onAllNodesWithTag(HomeTestTags.TWO_SIDED_BADGE, useUnmergedTree = true).assertCountEquals(1)
    composeTestRule
      .onNodeWithContentDescription("front.jpg、${string(R.string.progress_unprocessed)}、${string(R.string.home_two_sided)}")
      .assertExists()
  }

  @Test
  fun analyzingAllAsksForTheNumberOfImagesBeforeSending() {
    // 未処理の画像だけを数える。確認で枚数を示し、確かめてから解析を始める。
    val images =
      listOf(
        FolderImage("content://tree/document/a.jpg", "a.jpg", 3, 1, ImageProgress.Unprocessed),
        FolderImage("content://tree/document/b.jpg", "b.jpg", 2, 1, ImageProgress.Unprocessed),
        FolderImage("content://tree/document/c.jpg", "c.jpg", 1, 1, ImageProgress.Completed),
      )
    var started = 0
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(
          isSettingsComplete = true,
          onOpenSettings = {},
          folder = FolderUiState.Loaded("名刺", images),
          onAnalyzeAll = { started++ },
        )
      }
    }

    composeTestRule.onNodeWithText("未処理の 2 枚を解析").performClick()
    assertEquals(0, started)
    composeTestRule.onNodeWithTag(HomeTestTags.ANALYZE_ALL_CONFIRM).assertIsDisplayed()
    composeTestRule.onNodeWithText("2 枚を解析しますか？").assertIsDisplayed()
    composeTestRule.onNodeWithTag(HomeTestTags.ANALYZE_ALL_CONFIRM_ACTION).performClick()

    assertEquals(1, started)
    composeTestRule.onNodeWithTag(HomeTestTags.ANALYZE_ALL_CONFIRM).assertDoesNotExist()
  }

  @Test
  fun analysisInProgressOffersToCancelInsteadOfAnalyzingAll() {
    val image = FolderImage("content://tree/document/a.jpg", "a.jpg", 1, 1, ImageProgress.Unprocessed)
    var cancelled = 0
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(
          isSettingsComplete = true,
          onOpenSettings = {},
          folder = FolderUiState.Loaded("名刺", listOf(image)),
          analyzingCount = 3,
          onCancelAnalysis = { cancelled++ },
        )
      }
    }

    composeTestRule.onNodeWithTag(HomeTestTags.ANALYZE_ALL).assertDoesNotExist()
    composeTestRule.onNodeWithTag(HomeTestTags.ANALYSIS_CANCEL).performClick()
    assertEquals(1, cancelled)
  }

  @Test
  fun queueThatStoppedTellsWhyAndThatTheRestWasNotSent() {
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(
          isSettingsComplete = true,
          onOpenSettings = {},
          halted = QueuedAnalysisFailure.Analysis(AnalysisFailure.UsageLimitReached),
        )
      }
    }

    composeTestRule.onNodeWithTag(HomeTestTags.ANALYSIS_HALTED).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.review_failed_usage_limit)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.home_analysis_halted_rest)).assertIsDisplayed()
  }

  @Test
  fun tappingAnImageOpensIt() {
    val image = FolderImage("content://tree/document/card-a.jpg", "card-a.jpg", 1, 1, ImageProgress.Unprocessed)
    val opened = mutableListOf<FolderImage>()
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(
          isSettingsComplete = true,
          onOpenSettings = {},
          onOpenImage = { opened += it },
          folder = FolderUiState.Loaded("名刺", listOf(image)),
        )
      }
    }

    composeTestRule.onNodeWithContentDescription("card-a.jpg", substring = true).performClick()

    assertEquals(listOf(image), opened)
  }

  @Test
  fun captureIsHiddenWhenScannerIsUnavailable() {
    composeTestRule.setContent {
      YosugaTheme { HomeScreen(isSettingsComplete = true, onOpenSettings = {}, canCapture = false) }
    }

    composeTestRule.onNodeWithTag(HomeTestTags.CAPTURE).assertDoesNotExist()
    composeTestRule.onNodeWithText(string(R.string.capture_action)).assertDoesNotExist()
  }

  @Test
  fun captureIsShownWhenScannerIsAvailable() {
    var requested = 0
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(isSettingsComplete = true, onOpenSettings = {}, canCapture = true, onCapture = { requested++ })
      }
    }

    composeTestRule.onNodeWithText(string(R.string.capture_action)).assertIsDisplayed().performClick()
    assertEquals(1, requested)
  }

  @Test
  fun readOnlyFolderShowsGuidanceToReselect() {
    var repicked = 0
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(
          isSettingsComplete = true,
          onOpenSettings = {},
          canCapture = true,
          capture = CaptureUiState.WriteNotPermitted,
          onRepickFolderForCapture = { repicked++ },
        )
      }
    }

    composeTestRule.onNodeWithText(string(R.string.capture_write_not_permitted_body)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(HomeTestTags.CAPTURE_REPICK).performClick()
    assertEquals(1, repicked)
  }

  @Test
  fun savingShowsABusyDialogOverTheScreen() {
    // 保存中に別の画面へ移ると、戻ったときにスキャナが不意に開く。保存が終わるまでダイアログで覆う。
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(isSettingsComplete = true, onOpenSettings = {}, canCapture = true, capture = CaptureUiState.Saving)
      }
    }

    composeTestRule.onNodeWithTag(HomeTestTags.CAPTURE_BUSY).assertIsDisplayed()
  }

  @Test
  fun scannerThatCouldNotOpenIsNotReportedAsASaveFailure() {
    composeTestRule.setContent {
      YosugaTheme {
        HomeScreen(isSettingsComplete = true, onOpenSettings = {}, canCapture = true, capture = CaptureUiState.ScanFailed)
      }
    }

    composeTestRule.onNodeWithText(string(R.string.capture_scan_failed)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.capture_failed)).assertDoesNotExist()
  }

  @Test
  fun analyzingNoticeShowsHowManyCardsAreInTheQueue() {
    // ADR 0015: 連続撮影で、何枚が解析中かと、撮影の終え方を示す。
    composeTestRule.setContent {
      YosugaTheme { HomeScreen(isSettingsComplete = true, onOpenSettings = {}, analyzingCount = 2) }
    }

    composeTestRule.onNodeWithTag(HomeTestTags.ANALYZING_NOTICE).assertIsDisplayed()
  }

  @Test
  fun analyzingNoticeIsHiddenWhenTheQueueIsEmpty() {
    composeTestRule.setContent { YosugaTheme { HomeScreen(isSettingsComplete = true, onOpenSettings = {}) } }

    composeTestRule.onNodeWithTag(HomeTestTags.ANALYZING_NOTICE).assertDoesNotExist()
  }
}
