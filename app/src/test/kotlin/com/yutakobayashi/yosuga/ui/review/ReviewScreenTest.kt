package com.yutakobayashi.yosuga.ui.review

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.domain.Attention
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.QrValue
import com.yutakobayashi.yosuga.domain.ReadResultReview
import com.yutakobayashi.yosuga.ui.common.DeleteImageTestTags
import com.yutakobayashi.yosuga.ui.home.HomeTestTags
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
// 一般的なスマホの画面。Robolectric の既定（320x470dp）では画面外になる要素がある。
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class ReviewScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private fun string(id: Int, vararg args: Any) = composeTestRule.activity.getString(id, *args)

  private var state by mutableStateOf<ReviewUiState>(ReviewUiState.Loading)
  private var analyzeClicks = 0
  private var saveClicks = 0
  private var settingsOpened = 0
  private val openedUris = mutableListOf<String>()
  private val uriHandler =
    object : UriHandler {
      override fun openUri(uri: String) {
        openedUris += uri
      }
    }

  private var deleteClicks = 0

  private var addBackClicks = 0

  private fun show(
    initial: ReviewUiState,
    isSettingsComplete: Boolean = true,
    loadBackImage: ImageLoader? = null,
    canAddBack: Boolean = false,
  ) {
    state = initial
    composeTestRule.setContent {
      CompositionLocalProvider(LocalUriHandler provides uriHandler) {
      YosugaTheme {
        ReviewScreen(
          title = "card.jpg",
          state = state,
          isSettingsComplete = isSettingsComplete,
          onBack = {},
          onOpenSettings = { settingsOpened++ },
          onAnalyze = { analyzeClicks++ },
          onSelect = { index, include ->
            val current = state as ReviewUiState.Reviewing
            state = current.copy(review = current.review.select(index, include))
          },
          onSave = { saveClicks++ },
          onDeleteImage = { deleteClicks++ },
          onAddBack = if (canAddBack) ({ addBackClicks++ }) else null,
          loadBackImage = loadBackImage,
        )
      }
      }
    }
  }

  private fun candidate(fn: String?, vararg email: String) =
    Candidate.fromRaw(HASH, fn, CardDetails.fromRaw(org = "株式会社サンプル商事", email = email.toList()))

  /** ADR 0008: 併記された氏名は、あるときだけ別表記の行に出る。 */
  @Test
  fun alternateNameIsShownOnlyWhenPresent() {
    val withAlt =
      Candidate.fromRaw(HASH, "検証 花子", CardDetails.fromRaw(fnAlt = "Hanako Kensho", org = "株式会社見本システムズ"))
    show(ReviewUiState.Reviewing(ReadResultReview.of(listOf(withAlt, candidate("鈴木 一郎")))))

    composeTestRule.onNodeWithTag(ReviewTestTags.property(0, "FN_ALT"))
      .assertTextContains(string(R.string.property_fn_alt))
      .assertTextContains("Hanako Kensho")

    composeTestRule.onNodeWithTag(ReviewTestTags.PAGER).performTouchInput { swipeLeft() }
    composeTestRule.onNodeWithTag(ReviewTestTags.property(1, "FN")).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.property(1, "FN_ALT")).assertDoesNotExist()
  }

  /** ADR 0013: QR コードから読んだ値の行にだけ「QR」の印が出る。 */
  @Test
  fun valuesReadFromQrCodeAreMarked() {
    val base =
      Candidate.fromRaw(
        HASH,
        "検証 花子",
        CardDetails.fromRaw(org = "株式会社見本システムズ", email = listOf("hanako@example.com"), url = listOf("https://example.org/", "https://example.com/")),
      )
    val fromQr =
      base.copy(
        qrValues =
          setOf(
            QrValue(CardField.Email, base.details.email.single()),
            QrValue(CardField.Url, base.details.url[1]),
          )
      )
    show(ReviewUiState.Reviewing(ReadResultReview.of(listOf(fromQr))))

    val mark = string(R.string.review_from_qr)
    composeTestRule.onNodeWithTag(ReviewTestTags.property(0, "EMAIL", 0))
      .assert(hasContentDescription(mark))
    composeTestRule.onNodeWithTag(ReviewTestTags.property(0, "URL", 1)).assert(hasContentDescription(mark))
    composeTestRule.onNodeWithTag(ReviewTestTags.property(0, "URL", 0)).assert(hasContentDescription(mark).not())
    composeTestRule.onNodeWithTag(ReviewTestTags.property(0, "FN")).assert(hasContentDescription(mark).not())
    composeTestRule.onNodeWithTag(ReviewTestTags.property(0, "ORG")).assert(hasContentDescription(mark).not())
  }

  @Test
  fun malformedEmailIsYellowMissingFnIsRedAndYellowCanStillBeSaved() {
    // AC20
    show(ReviewUiState.Reviewing(ReadResultReview.of(listOf(candidate(null), candidate("鈴木 一郎", "ichiro@@example")))))

    composeTestRule.onNodeWithTag(ReviewTestTags.candidate(0, Attention.Blocking)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.blockingNotice(0)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.property(0, "FN")).assertTextContains(string(R.string.review_empty_value))
    // 赤の候補は保存対象に入れられない。
    composeTestRule.onNodeWithTag(ReviewTestTags.toggle(0)).assertIsOff().assertIsNotEnabled()

    composeTestRule.onNodeWithTag(ReviewTestTags.PAGER).performTouchInput { swipeLeft() }
    composeTestRule.onNodeWithTag(ReviewTestTags.candidate(1, Attention.Warning)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.warningNotice(1)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.property(1, "EMAIL", 0)).assertTextContains("ichiro@@example")
    composeTestRule.onNodeWithTag(ReviewTestTags.toggle(1)).assertIsOn().assertIsEnabled()

    composeTestRule.onNodeWithTag(ReviewTestTags.SAVE_BUTTON)
      .assertTextContains(string(R.string.review_save, 1))
      .assertIsEnabled()
      .performClick()
    assertEquals(1, saveClicks)
  }

  @Test
  fun everyCandidateIsOnByDefaultAndTheSecondCanBeTurnedOff() {
    // AC15・AC16
    show(ReviewUiState.Reviewing(ReadResultReview.of(listOf(candidate("山田 太郎"), candidate("Jane Doe"), candidate("佐藤 花子")))))
    composeTestRule.onNodeWithTag(ReviewTestTags.SAVE_BUTTON).assertTextContains(string(R.string.review_save, 3))
    composeTestRule.onNodeWithText(string(R.string.review_page, 1, 3)).assertIsDisplayed()

    composeTestRule.onNodeWithTag(ReviewTestTags.PAGER).performTouchInput { swipeLeft() }
    composeTestRule.onNodeWithText(string(R.string.review_page, 2, 3)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.toggle(1)).assertIsOn().performClick().assertIsOff()

    assertEquals(setOf(0, 2), (state as ReviewUiState.Reviewing).review.selected)
    composeTestRule.onNodeWithTag(ReviewTestTags.SAVE_BUTTON).assertTextContains(string(R.string.review_save, 2))
    // 候補を切り替えても画像は同じ位置に残る。
    composeTestRule.onNodeWithTag(ReviewTestTags.IMAGE).assertIsDisplayed()
  }

  @Test
  fun oneSidedImageOffersToAddABack() {
    // ADR 0016
    show(ReviewUiState.NotAnalyzed(), canAddBack = true)

    composeTestRule.onNodeWithTag(ReviewTestTags.ADD_BACK).assertIsDisplayed().performClick()

    assertEquals(1, addBackClicks)
  }

  @Test
  fun twoSidedImageDoesNotOfferToAddABack() {
    show(ReviewUiState.NotAnalyzed(), loadBackImage = { null }, canAddBack = true)

    composeTestRule.onNodeWithTag(ReviewTestTags.ADD_BACK).assertDoesNotExist()
  }

  @Test
  fun reviewOfAnotherAnalysisTellsThatSavingReplacesTheSavedCards() {
    show(ReviewUiState.Reviewing(ReadResultReview.of(listOf(candidate("山田 太郎"))), replaces = 2))

    composeTestRule
      .onNodeWithTag(ReviewTestTags.REPLACES_NOTICE)
      .assertTextContains("2", substring = true)
  }

  @Test
  fun deletingTheImageAsksForConfirmationFirst() {
    // ADR 0016: 元に戻せないので、確認してから消す。
    show(ReviewUiState.NotAnalyzed())

    composeTestRule.onNodeWithTag(DeleteImageTestTags.ACTION).performClick()
    assertEquals(0, deleteClicks)
    composeTestRule.onNodeWithText(string(R.string.image_delete_body)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(DeleteImageTestTags.CONFIRM).performClick()

    assertEquals(1, deleteClicks)
  }

  @Test
  fun imageBeingAnalyzedCannotBeDeleted() {
    show(ReviewUiState.Analyzing)

    composeTestRule.onNodeWithTag(DeleteImageTestTags.ACTION).assertIsNotEnabled()
  }

  @Test
  fun twoSidedCardShowsTheFrontAndTheBack() {
    // ADR 0014: 解析に送る表と裏を、解析の前から並べて見せる。
    show(ReviewUiState.NotAnalyzed(), loadBackImage = { null })

    composeTestRule.onNodeWithTag(ReviewTestTags.IMAGE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.BACK_IMAGE).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.detail_front)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.detail_back)).assertIsDisplayed()
  }

  @Test
  fun oneSidedCardShowsOnlyTheImage() {
    show(ReviewUiState.NotAnalyzed())

    composeTestRule.onNodeWithTag(ReviewTestTags.IMAGE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.BACK_IMAGE).assertDoesNotExist()
    composeTestRule.onNodeWithText(string(R.string.detail_back)).assertDoesNotExist()
  }

  @Test
  fun noCardsFoundShowsReasonAndIsNotAFailure() {
    // AC18
    show(ReviewUiState.Reviewing(ReadResultReview.of(emptyList())))

    composeTestRule.onNodeWithTag(ReviewTestTags.NO_CARDS_FOUND).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.review_no_cards_title)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.review_no_cards_body)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ReviewTestTags.SAVE_BUTTON).performClick()
    assertEquals(1, saveClicks)
  }

  @Test
  fun candidatesSharingFnAreWarnedAndBothStayOn() {
    // AC27
    show(ReviewUiState.Reviewing(ReadResultReview.of(listOf(candidate("山田 太郎"), candidate("山田 太郎")))))

    composeTestRule.onNodeWithTag(ReviewTestTags.sameFnNotice(0)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.toggle(0)).assertIsOn()
    composeTestRule.onNodeWithTag(ReviewTestTags.PAGER).performTouchInput { swipeLeft() }
    composeTestRule.onNodeWithTag(ReviewTestTags.sameFnNotice(1)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.toggle(1)).assertIsOn()
    // 統合しないので 2 件とも保存対象のまま。
    composeTestRule.onNodeWithTag(ReviewTestTags.SAVE_BUTTON).assertTextContains(string(R.string.review_save, 2))
  }

  @Test
  fun uniqueFnHasNoSameNameWarning() {
    show(ReviewUiState.Reviewing(ReadResultReview.of(listOf(candidate("山田 太郎"), candidate("Jane Doe")))))

    composeTestRule.onNodeWithTag(ReviewTestTags.sameFnNotice(0)).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ReviewTestTags.candidate(0, Attention.None)).assertIsDisplayed()
  }

  @Test
  fun incompleteSettingsDisableAnalysisAndGuideToSettings() {
    // AC13
    show(ReviewUiState.NotAnalyzed(), isSettingsComplete = false)

    composeTestRule.onNodeWithTag(ReviewTestTags.ANALYZE_BUTTON).assertIsNotEnabled().performClick()
    assertEquals(0, analyzeClicks)
    composeTestRule.onNodeWithTag(HomeTestTags.SETTINGS_REQUIRED_NOTICE).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.settings_required_action)).performClick()
    assertEquals(1, settingsOpened)
  }

  @Test
  fun analyzeButtonStartsAnalysisOnlyWhenTapped() {
    // AC2 の UI 側。解析は明示的なタップでだけ始まる。
    show(ReviewUiState.NotAnalyzed())
    composeTestRule.waitForIdle()
    assertEquals(0, analyzeClicks)

    composeTestRule.onNodeWithTag(ReviewTestTags.ANALYZE_BUTTON).assertIsEnabled().performClick()
    assertEquals(1, analyzeClicks)
  }

  @Test
  fun failedReanalysisOffersThePreviousResultWhenOneIsKept() {
    // ADR 0016: 裏を足した解析が失敗しても、表だけで読んだ前の結果の確認に戻れる。
    show(ReviewUiState.NotAnalyzed(Failure.Analysis(AnalysisFailure.Network), hasPreviousResult = true))

    composeTestRule.onNodeWithTag(ReviewTestTags.PREVIOUS_RESULT).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.review_previous_result_hint)).assertIsDisplayed()
  }

  @Test
  fun failureWithoutAPreviousResultDoesNotOfferOne() {
    show(ReviewUiState.NotAnalyzed(Failure.Analysis(AnalysisFailure.Network)))

    composeTestRule.onNodeWithTag(ReviewTestTags.PREVIOUS_RESULT).assertDoesNotExist()
  }

  @Test
  fun valueEditedByHandIsOfferedAgainstTheNewReading() {
    // ADR 0024: 既定は手で直した値。新しい読み取りを選ぶと、その項目だけ知らせる。
    val chosen = mutableListOf<Triple<Int, CardField, Boolean>>()
    state =
      ReviewUiState.Reviewing(
        ReadResultReview.of(listOf(candidate("山田 太郎"))),
        editConflicts = mapOf(0 to listOf(EditConflict(CardField.Org, listOf("手で直した会社"), listOf("読み取った会社")))),
      )
    composeTestRule.setContent {
      YosugaTheme {
        ReviewScreen(
          title = "card.png",
          state = state,
          isSettingsComplete = true,
          onBack = {},
          onOpenSettings = {},
          onAnalyze = {},
          onSelect = { _, _ -> },
          onSave = {},
          onChooseEdit = { index, field, useNew -> chosen += Triple(index, field, useNew) },
        )
      }
    }

    composeTestRule.onNodeWithTag(ReviewTestTags.editConflicts(0)).performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag(ReviewTestTags.editChoice(0, CardField.Org, false)).assertIsSelected()
    composeTestRule.onNodeWithTag(ReviewTestTags.editChoice(0, CardField.Org, true)).performScrollTo().performClick()

    assertEquals(listOf(Triple(0, CardField.Org, true)), chosen)
  }

  @Test
  fun failureShowsReasonAndRetry() {
    show(ReviewUiState.NotAnalyzed(Failure.Analysis(AnalysisFailure.Authentication)))

    composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.review_failed_authentication)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.review_retry)).performClick()
    assertEquals(1, analyzeClicks)
  }

  @Test
  fun siwcFailuresShowGuidanceAndOpenSettings() {
    // AC25・#62。設定で直せるか API キーに切り替えられる失敗は、案内と設定を開くボタンを出す。
    val cases =
      listOf(
        AnalysisFailure.UsageLimitReached to R.string.review_failed_usage_limit,
        AnalysisFailure.AccountNotEligible to R.string.review_failed_account_not_eligible,
        AnalysisFailure.Restricted to R.string.review_failed_restricted,
        AnalysisFailure.ReauthenticationRequired to R.string.review_failed_reauthentication,
      )
    show(ReviewUiState.NotAnalyzed())
    for ((failure, message) in cases) {
      state = ReviewUiState.NotAnalyzed(Failure.Analysis(failure))
      val before = settingsOpened

      composeTestRule.onNodeWithText(string(message)).assertIsDisplayed()
      composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE_OPEN_SETTINGS).performClick()
      assertEquals(before + 1, settingsOpened)
    }
    // 自動では再試行しない。
    assertEquals(0, analyzeClicks)
  }

  @Test
  fun usageLimitOpensChatGptUsageSettings() {
    show(ReviewUiState.NotAnalyzed(Failure.Analysis(AnalysisFailure.UsageLimitReached)))

    composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE_OPEN_USAGE).performClick()

    assertEquals(listOf("https://chatgpt.com/settings/usage"), openedUris)
    assertEquals(0, analyzeClicks)
  }

  @Test
  fun onlyUsageLimitShowsChatGptUsageButton() {
    show(ReviewUiState.NotAnalyzed())
    for (failure in AnalysisFailure.entries - AnalysisFailure.UsageLimitReached) {
      state = ReviewUiState.NotAnalyzed(Failure.Analysis(failure))

      composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE).assertIsDisplayed()
      composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE_OPEN_USAGE).assertDoesNotExist()
    }
  }

  @Test
  fun failuresFixedOutsideSettingsDoNotShowSettingsButton() {
    // 一時的に使えない（503）は、時間を置いて押し直してもらう。サインインも設定も案内しない。
    val cases =
      listOf(
        AnalysisFailure.RateLimited to R.string.review_failed_rate_limited,
        AnalysisFailure.TemporarilyUnavailable to R.string.review_failed_temporarily_unavailable,
      )
    show(ReviewUiState.NotAnalyzed())
    for ((failure, message) in cases) {
      state = ReviewUiState.NotAnalyzed(Failure.Analysis(failure))

      composeTestRule.onNodeWithText(string(message)).assertIsDisplayed()
      composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE_OPEN_SETTINGS).assertDoesNotExist()
      composeTestRule.onNodeWithText(string(R.string.review_retry)).assertIsDisplayed()
    }
  }

  private companion object {
    val HASH = ContentHash("a".repeat(64))
  }
}
