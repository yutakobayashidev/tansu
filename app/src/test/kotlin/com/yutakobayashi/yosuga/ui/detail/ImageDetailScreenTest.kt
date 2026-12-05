package com.yutakobayashi.yosuga.ui.detail

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.Uid
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import java.io.File
import java.util.UUID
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
class ImageDetailScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private fun string(id: Int, vararg args: Any) = composeTestRule.activity.getString(id, *args)

  private val deleted = mutableListOf<Uid>()
  private var shares = 0

  private fun show(state: ImageDetailUiState) {
    composeTestRule.setContent {
      YosugaTheme {
        ImageDetailScreen(state = state, onBack = {}, onShare = { shares++ }, onDelete = { deleted += it })
      }
    }
  }

  @Test
  fun listsEverySavedCardOfTheImage() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA, SATO)))

    composeTestRule.onNodeWithTag(ImageDetailTestTags.CARD_COUNT).assertTextContains(string(R.string.detail_cards, 2))
    composeTestRule.onNodeWithTag(ImageDetailTestTags.card(0)).assertIsDisplayed()
    composeTestRule.onNodeWithText("山田 太郎").assertIsDisplayed()
    composeTestRule.onNodeWithText("株式会社サンプル商事").assertIsDisplayed()
    composeTestRule.onNodeWithText("佐藤 花子").assertIsDisplayed()
  }

  /** ADR 0014: 両面の名刺は表と裏の両方を見出し付きで出し、どちらも全画面で開ける。 */
  @Test
  fun twoSidedCardShowsTheFrontAndTheBack() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA), backFile = File("back")))

    composeTestRule.onNodeWithText(string(R.string.detail_front)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.detail_back)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ImageDetailTestTags.IMAGE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ImageDetailTestTags.BACK_IMAGE).assertIsDisplayed().performClick()
    composeTestRule.onNodeWithTag(ImageDetailTestTags.FULL_SCREEN).assertIsDisplayed()
  }

  @Test
  fun oneSidedImageHasNoSideHeadings() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA)))

    composeTestRule.onNodeWithTag(ImageDetailTestTags.BACK_IMAGE).assertDoesNotExist()
    composeTestRule.onNodeWithText(string(R.string.detail_front)).assertDoesNotExist()
  }

  /** ADR 0008: 併記された氏名は、ある名刺にだけ別表記の行として出る。 */
  @Test
  fun alternateNameIsShownOnlyForCardsThatHaveOne() {
    val kensho =
      Card.of(Uid(UUID(0, 3)), PropertyValue.of("検証 花子")!!, CardDetails.fromRaw(fnAlt = "Hanako Kensho"))
    show(ImageDetailUiState.Loaded(FILE, listOf(kensho, SATO)))

    composeTestRule.onNodeWithText("Hanako Kensho").assertIsDisplayed()
    composeTestRule.onAllNodesWithText(string(R.string.property_fn_alt)).assertCountEquals(1)
  }

  /** ADR 0010: 部署・携帯・FAX は、値がある名刺にだけそれぞれの行として出る。 */
  @Test
  fun orgUnitAndPhoneKindsAreShownWithTheirLabels() {
    val typed =
      Card.of(
        Uid(UUID(0, 4)),
        PropertyValue.of("山田 次郎")!!,
        CardDetails.fromRaw(orgUnit = "営業部", telCell = listOf("090-0000-0000"), fax = listOf("03-0000-0001")),
      )
    show(ImageDetailUiState.Loaded(FILE, listOf(typed)))

    composeTestRule.onNodeWithText(string(R.string.property_org_unit)).assertIsDisplayed()
    composeTestRule.onNodeWithText("営業部").assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.property_tel_cell)).assertIsDisplayed()
    composeTestRule.onNodeWithText("090-0000-0000").assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.property_fax)).assertIsDisplayed()
    composeTestRule.onNodeWithText("03-0000-0001").assertIsDisplayed()
  }

  @Test
  fun deletingAsksFirstAndSaysTheOriginalStays() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA, SATO)))

    composeTestRule.onNodeWithTag(ImageDetailTestTags.delete(1)).performClick()

    composeTestRule.onNodeWithText(string(R.string.detail_delete_title, "佐藤 花子")).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.detail_delete_body)).assertIsDisplayed()
    assertEquals(emptyList<Uid>(), deleted)
    composeTestRule.onNodeWithTag(ImageDetailTestTags.DELETE_CONFIRM).performClick()
    assertEquals(listOf(SATO.uid), deleted)
  }

  @Test
  fun deletingTheLastCardWarnsThatTheCopyIsDeletedToo() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA)))

    composeTestRule.onNodeWithTag(ImageDetailTestTags.delete(0)).performClick()

    composeTestRule.onNodeWithText(string(R.string.detail_delete_body_last)).assertIsDisplayed()
  }

  @Test
  fun cancellingKeepsTheCard() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA)))

    composeTestRule.onNodeWithTag(ImageDetailTestTags.delete(0)).performClick()
    composeTestRule.onNodeWithTag(ImageDetailTestTags.DELETE_CANCEL).performClick()

    composeTestRule.onNodeWithTag(ImageDetailTestTags.DELETE_DIALOG).assertDoesNotExist()
    assertEquals(emptyList<Uid>(), deleted)
  }

  @Test
  fun deletingInProgressDisablesFurtherDeletesAndSharing() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA, SATO), isDeleting = true))

    composeTestRule.onNodeWithTag(ImageDetailTestTags.delete(0)).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(ImageDetailTestTags.SHARE).assertIsNotEnabled()
  }

  @Test
  fun shareAndFullScreenAreReachable() {
    show(ImageDetailUiState.Loaded(FILE, listOf(YAMADA)))

    composeTestRule.onNodeWithTag(ImageDetailTestTags.SHARE).performClick()
    composeTestRule.onNodeWithTag(ImageDetailTestTags.IMAGE).performClick()

    assertEquals(1, shares)
    composeTestRule.onNodeWithTag(ImageDetailTestTags.FULL_SCREEN).assertIsDisplayed()
  }

  private companion object {
    val FILE = File("unused")
    val YAMADA =
      Card.of(Uid(UUID(0, 1)), PropertyValue.of("山田 太郎")!!, CardDetails.fromRaw(org = "株式会社サンプル商事"))
    val SATO = Card.of(Uid(UUID(0, 2)), PropertyValue.of("佐藤 花子")!!)
  }
}
