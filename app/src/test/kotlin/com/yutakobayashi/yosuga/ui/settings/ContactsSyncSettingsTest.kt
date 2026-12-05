package com.yutakobayashi.yosuga.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.yutakobayashi.yosuga.data.contacts.AddressBook
import com.yutakobayashi.yosuga.data.contacts.ContactsAccess
import com.yutakobayashi.yosuga.data.contacts.ContactsSyncStatus
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 連絡先との同期（ADR 0018）の設定の表示を確かめる。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class ContactsSyncSettingsTest {
  @get:Rule val composeTestRule = createComposeRule()

  private val book = AddressBook("Experiment (tester) #1", ContactsAccess.DAVX5_ADDRESS_BOOK)
  private var chooseClicks = 0
  private var selected: MutableList<AddressBook?> = mutableListOf()
  private var overwriteClicks = 0

  private fun show(
    addressBook: AddressBook? = null,
    status: ContactsSyncStatus = ContactsSyncStatus.Disabled,
    choice: AddressBookChoice = AddressBookChoice.Hidden,
  ) {
    composeTestRule.setContent {
      YosugaTheme {
        ContactsSyncSettings(
          addressBook = addressBook,
          status = status,
          choice = choice,
          isWorking = false,
          onChoose = { chooseClicks++ },
          onSelect = { selected += it },
          onDismissChoice = {},
          onSyncNow = {},
          onOverwriteEdited = { overwriteClicks++ },
        )
      }
    }
  }

  @Test
  fun `同期先を選んでいなければ、選ぶボタンだけを出す`() {
    show()

    composeTestRule.onNodeWithTag(ContactsSyncTestTags.CHOOSE).assertIsDisplayed().performClick()
    composeTestRule.onNodeWithTag(ContactsSyncTestTags.SYNC_NOW).assertDoesNotExist()
    assertEquals(1, chooseClicks)
  }

  @Test
  fun `アドレス帳を選べる`() {
    show(choice = AddressBookChoice.Choose(listOf(book)))

    composeTestRule.onNodeWithTag(ContactsSyncTestTags.book(book.name)).performClick()

    assertEquals(listOf<AddressBook?>(book), selected)
  }

  @Test
  fun `選べるアドレス帳が無ければ、同期アプリの用意を案内する`() {
    show(choice = AddressBookChoice.NoneAvailable)

    composeTestRule.onNodeWithTag(ContactsSyncTestTags.NONE_AVAILABLE).assertIsDisplayed()
  }

  @Test
  fun `同期の結果と、編集された連絡先の上書きを出す`() {
    show(
      addressBook = book,
      status = ContactsSyncStatus.Done(synced = 3, edited = 1, removed = 0, editedNames = listOf("山田 太郎")),
    )

    composeTestRule.onNodeWithTag(ContactsSyncTestTags.TARGET).assertTextContains(book.name, substring = true)
    composeTestRule.onNodeWithTag(ContactsSyncTestTags.STATUS).assertTextContains("3", substring = true)
    // どの連絡先を上書きするのかが分かるよう、氏名を出す。
    composeTestRule.onNodeWithTag(ContactsSyncTestTags.STATUS).assertTextContains("山田 太郎", substring = true)
    composeTestRule.onNodeWithTag(ContactsSyncTestTags.OVERWRITE).performClick()
    assertEquals(1, overwriteClicks)
  }

  @Test
  fun `編集された連絡先が無ければ、上書きのボタンは出さない`() {
    show(addressBook = book, status = ContactsSyncStatus.Done(synced = 3, edited = 0, removed = 0))

    composeTestRule.onNodeWithTag(ContactsSyncTestTags.OVERWRITE).assertDoesNotExist()
  }

  @Test
  fun `同期をやめられる`() {
    show(addressBook = book, status = ContactsSyncStatus.Idle)

    composeTestRule.onNodeWithTag(ContactsSyncTestTags.STOP).performClick()

    assertEquals(listOf<AddressBook?>(null), selected)
  }
}
