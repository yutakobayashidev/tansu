package com.yutakobayashi.yosuga.data.contacts

import android.Manifest
import android.provider.ContactsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.Uid
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 実際の Contacts Provider で、書いた内容を同じ要約で読み戻せることを確かめる（ADR 0018）。
 *
 * 要約が食い違うと、利用者が編集していない連絡先を「編集された」と誤って判定し、その名刺の同期が止まる。
 * Contacts Provider は氏名や住所を自動で補うので、Robolectric では確かめられない。
 */
class AndroidContactsAccessTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val access = AndroidContactsAccess(context)

  @Before
  fun grantPermissions() {
    listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS).forEach {
      instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
    }
  }

  /** テスト用のアカウント。同期アプリが無いので、削除の印が付いた行は残り続ける。 */
  private val book = AddressBook("yosuga-test", "com.yutakobayashi.yosuga.test")

  @After
  fun tearDown() {
    // 同期アプリとして消し、削除の印ではなく行そのものを消す。
    val uri =
      ContactsContract.RawContacts.CONTENT_URI.buildUpon()
        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
        .build()
    context.contentResolver.delete(uri, "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ?", arrayOf(book.type))
  }

  private fun card(fn: String, details: CardDetails = CardDetails.EMPTY) =
    ContactData.of(Card.of(Uid(UUID.randomUUID()), PropertyValue.of(fn)!!, details))

  private val full =
    CardDetails.fromRaw(
      fnAlt = "Hanako Kensho",
      n = "検証;花子;;;",
      org = "株式会社見本システムズ",
      orgUnit = "開発部",
      title = "主任",
      tel = listOf("03-0000-0000", "03-0000-0002"),
      telCell = listOf("090-0000-0000"),
      fax = listOf("03-0000-0001"),
      email = listOf("hanako.kensho@example.com"),
      adr = "〒100-0000 東京都千代田区架空町1-2-3 見本ビル5F",
      url = listOf("https://www.example.com/a?b=1", "example.jp"),
      note = "1 行目\n2 行目",
    )

  @Test
  fun writtenContactsAreReadBackWithTheSameFingerprint() {
    val cases =
      listOf(
        card("検証 花子", full),
        // `N` が無い。Contacts Provider が表示名から姓と名を分ける。
        card("山田 太郎"),
        card("Jane Doe", CardDetails.fromRaw(email = listOf("jane.doe@example.com"))),
        // 組織名が無く、役職だけがある。
        card("佐藤 花子", CardDetails.fromRaw(title = "代表")),
        card("高橋 次郎", CardDetails.fromRaw(orgUnit = "営業部")),
      )

    for (data in cases) {
      access.insert(book, data, photo = null)

      val found = access.find(book, data.uid)
      assertNotNull(data.rows.toString(), found)
      assertEquals(data.rows.toString(), data.fingerprint, found!!.data.fingerprint)
      assertTrue(!found.isDeleted)
    }
  }

  @Test
  fun updateReplacesOnlyTheKindsThatChanged() {
    val data = card("検証 花子", full)
    access.insert(book, data, photo = null)
    // 利用者が、氏名の行にふりがなを足したことにする。表示名は変わらないので、要約は同じままである。
    val phonetic = android.content.ContentValues().apply { put(ContactsContract.CommonDataKinds.StructuredName.PHONETIC_FAMILY_NAME, "けんしょう") }
    val updatedRows =
      context.contentResolver.update(
        ContactsContract.Data.CONTENT_URI,
        phonetic,
        "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.DATA1} = ?",
        arrayOf(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, "検証 花子"),
      )
    assertEquals(1, updatedRows)

    val changed = data.copy(rows = data.rows.map { if (it.kind == ContactRow.Kind.PhoneMobile) it.copy(value = "090-1111-1111") else it })
    access.update(book, changed)

    assertEquals(changed.fingerprint, access.find(book, data.uid)!!.data.fingerprint)
    // 氏名は変わっていないので、氏名の行は入れ替えない。足されたふりがなが残る。
    context.contentResolver
      .query(
        ContactsContract.Data.CONTENT_URI,
        arrayOf(ContactsContract.CommonDataKinds.StructuredName.PHONETIC_FAMILY_NAME),
        "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.DATA1} = ?",
        arrayOf(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, "検証 花子"),
        null,
      )!!
      .use { cursor ->
        assertTrue(cursor.moveToFirst())
        assertEquals("けんしょう", cursor.getString(0))
      }
  }

  @Test
  fun deleteMarksTheContactDeletedForTheSyncAppToRemove() {
    val data = card("山田 太郎")
    access.insert(book, data, photo = null)

    access.delete(book, data.uid)

    // 同期アプリでない呼び出しの削除は、印を付けるだけである。
    assertTrue(access.find(book, data.uid)!!.isDeleted)
    assertNull(access.find(book, "00000000-0000-4000-8000-000000000000"))
  }
}
