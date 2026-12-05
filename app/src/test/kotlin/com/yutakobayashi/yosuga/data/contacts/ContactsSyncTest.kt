package com.yutakobayashi.yosuga.data.contacts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.ContentHash
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 名刺と連絡先の突き合わせ（ADR 0018）を、実際の DB と偽の連絡先で確かめる。 */
@RunWith(RobolectricTestRunner::class)
class ContactsSyncTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val contacts = FakeContactsAccess()
  private val store = InMemoryContactSyncStore(FakeContactsAccess.BOOK)

  private lateinit var database: YosugaDatabase
  private lateinit var cards: CardRepository
  private lateinit var sync: ContactsSync

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    database = YosugaDatabase.build(context, DATABASE)
    cards =
      CardRepository(
        database,
        SourceImageFiles(imageDirectory),
        SharedImageFiles(File(context.cacheDir, "exports/images")),
        Dispatchers.Unconfined,
      )
    sync = ContactsSync(cards, contacts, store, ioDispatcher = Dispatchers.Unconfined)
  }

  @After
  fun tearDown() {
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
  }

  /** 画像を取り込み、[fn] と [details] の名刺を 1 件保存する。解析し直した名刺で置き換えるときも使う。 */
  private suspend fun save(fn: String, details: CardDetails = CardDetails.EMPTY, again: Boolean = false): Pair<ContentHash, Card> {
    val hash = cards.import(ByteArrayInputStream(IMAGE)).sourceImage
    cards.startAnalysis(hash, again)
    val candidate = Candidate(hash, com.yutakobayashi.yosuga.domain.PropertyValue.of(fn), details)
    cards.recordReadResult(hash, listOf(candidate))
    cards.completeReview(hash, listOf((candidate.confirm() as ConfirmationResult.Confirmed).card))
    return hash to cards.cards(hash).single()
  }

  @Test
  fun `保存した名刺を連絡先に作り、名刺の UID で対応を取る`() = runTest {
    val (_, card) = save("山田 太郎", CardDetails.fromRaw(tel = listOf("03-0000-0000")))

    val status = sync.sync()

    assertEquals(ContactsSyncStatus.Done(synced = 1, edited = 0, removed = 0), status)
    assertEquals(ContactData.of(card), contacts.contacts.getValue(card.uid.toString()).data)
    // 何度同期しても、作るのは 1 回だけ。
    sync.sync()
    assertEquals(1, contacts.inserts)
    assertEquals(0, contacts.updates)
  }

  @Test
  fun `解析し直して置き換えた名刺は、連絡先を更新する`() = runTest {
    val (_, first) = save("山田 太郎", CardDetails.fromRaw(tel = listOf("03-0000-0000")))
    sync.sync()

    val (_, replaced) = save("山田 太郎", CardDetails.fromRaw(tel = listOf("03-0000-0000"), email = listOf("taro@example.com")), again = true)
    sync.sync()

    assertEquals(first.uid, replaced.uid)
    assertEquals(1, contacts.inserts)
    assertEquals(1, contacts.updates)
    assertEquals(ContactData.of(replaced), contacts.contacts.getValue(replaced.uid.toString()).data)
  }

  @Test
  fun `連絡先の側で編集された名刺は上書きせず、選んだときだけ上書きする`() = runTest {
    save("山田 太郎", CardDetails.fromRaw(tel = listOf("03-0000-0000")))
    sync.sync()
    val (_, replaced) = save("山田 太郎", CardDetails.fromRaw(tel = listOf("03-1111-1111")), again = true)
    val uid = replaced.uid.toString()
    contacts.edit(uid) { rows -> rows + ContactRow(ContactRow.Kind.Note, "連絡先アプリで足したメモ") }
    val edited = contacts.contacts.getValue(uid).data

    assertEquals(
      ContactsSyncStatus.Done(synced = 0, edited = 1, removed = 0, editedNames = listOf("山田 太郎")),
      sync.sync(),
    )
    assertEquals(edited, contacts.contacts.getValue(uid).data)
    assertEquals(0, contacts.updates)

    assertEquals(ContactsSyncStatus.Done(synced = 1, edited = 0, removed = 0), sync.sync(overwriteEdited = true))
    assertEquals(ContactData.of(replaced), contacts.contacts.getValue(uid).data)
  }

  @Test
  fun `連絡先の側で編集されても、yosuga の名刺が変わっていなければ触らない`() = runTest {
    val (_, card) = save("山田 太郎")
    sync.sync()
    contacts.edit(card.uid.toString()) { rows -> rows + ContactRow(ContactRow.Kind.Note, "メモ") }

    assertEquals(
      ContactsSyncStatus.Done(synced = 0, edited = 1, removed = 0, editedNames = listOf("山田 太郎")),
      sync.sync(),
    )

    assertEquals(0, contacts.updates)
  }

  @Test
  fun `連絡先の側で削除された名刺は作り直さない`() = runTest {
    val (_, card) = save("山田 太郎")
    sync.sync()
    contacts.contacts.remove(card.uid.toString())

    assertEquals(ContactsSyncStatus.Done(synced = 0, edited = 0, removed = 1), sync.sync())

    assertEquals(1, contacts.inserts)
    assertNull(contacts.contacts[card.uid.toString()])
  }

  @Test
  fun `yosuga で削除した名刺でも、連絡先の側で編集されていれば、連絡先を残して管理から外す`() = runTest {
    // 利用者が手を入れた連絡先を、黙って消さない。
    val (hash, card) = save("山田 太郎")
    sync.sync()
    val uid = card.uid.toString()
    contacts.edit(uid) { rows -> rows + ContactRow(ContactRow.Kind.Note, "連絡先アプリで足したメモ") }

    cards.deleteCard(hash, card.uid)
    assertEquals(ContactsSyncStatus.Done(synced = 0, edited = 0, removed = 0), sync.sync())

    assertEquals(0, contacts.deletes)
    assertTrue(uid in contacts.contacts)
    assertTrue(store.stored.isEmpty())
  }

  @Test
  fun `同期をやめて同じアドレス帳を選び直しても、削除された連絡先を作り直さない`() = runTest {
    val (_, card) = save("山田 太郎")
    sync.sync()
    contacts.contacts.remove(card.uid.toString())
    sync.sync()

    sync.selectAddressBook(null)
    sync.selectAddressBook(FakeContactsAccess.BOOK)

    assertEquals(ContactsSyncStatus.Done(synced = 0, edited = 0, removed = 1), sync.status.value)
    assertEquals(1, contacts.inserts)
  }

  @Test
  fun `別のアドレス帳に変えたら、そちらに作り、前のアドレス帳の連絡先には触らない`() = runTest {
    val (_, card) = save("山田 太郎")
    sync.sync()
    val other = AddressBook("Other (tester) #2", ContactsAccess.DAVX5_ADDRESS_BOOK)
    contacts.books += other

    sync.selectAddressBook(other)

    assertEquals(2, contacts.inserts)
    assertEquals(0, contacts.deletes)
    assertTrue(card.uid.toString() in contacts.contacts)
    assertTrue((other to card.uid.toString()) in contacts.others)
  }

  @Test
  fun `編集されていて上書きしていない名刺の氏名を返す`() = runTest {
    val (_, card) = save("山田 太郎")
    sync.sync()
    contacts.edit(card.uid.toString()) { rows -> rows + ContactRow(ContactRow.Kind.Note, "メモ") }

    assertEquals(
      ContactsSyncStatus.Done(synced = 0, edited = 1, removed = 0, editedNames = listOf("山田 太郎")),
      sync.sync(),
    )
  }

  @Test
  fun `yosuga で削除した名刺は、連絡先からも削除する`() = runTest {
    val (hash, card) = save("山田 太郎")
    sync.sync()

    cards.deleteCard(hash, card.uid)
    assertEquals(ContactsSyncStatus.Done(synced = 0, edited = 0, removed = 0), sync.sync())

    assertTrue(contacts.contacts.isEmpty())
    assertTrue(store.stored.isEmpty())
  }

  @Test
  fun `記録が無くても、同じ UID の連絡先が同じ内容で残っていれば、作り直さずに引き継ぐ`() = runTest {
    // アプリを入れ直したあとに、同期先から同じ連絡先が戻ってきた場合。
    val (_, card) = save("山田 太郎")
    sync.sync()
    store.stored.clear()

    assertEquals(ContactsSyncStatus.Done(synced = 1, edited = 0, removed = 0), sync.sync())

    assertEquals(1, contacts.inserts)
    assertEquals(0, contacts.updates)
    assertEquals(setOf(card.uid.toString()), store.stored.keys)
  }

  @Test
  fun `権限やアドレス帳が無いときは、何も書かずに理由を返す`() = runTest {
    save("山田 太郎")

    contacts.permitted = false
    assertEquals(ContactsSyncStatus.PermissionRequired, sync.sync())
    contacts.permitted = true
    contacts.books.clear()
    assertEquals(ContactsSyncStatus.AddressBookMissing, sync.sync())

    assertEquals(0, contacts.inserts)
  }

  @Test
  fun `同期先を選んでいなければ、何もしない`() = runTest {
    save("山田 太郎")
    sync.selectAddressBook(null)

    assertEquals(ContactsSyncStatus.Disabled, sync.sync())
    assertEquals(0, contacts.inserts)
  }

  private companion object {
    const val DATABASE = "contacts-sync-test.db"
    val IMAGE = ByteArray(2048) { (it * 19 % 239).toByte() }
  }
}
