package com.yutakobayashi.yosuga.data.contacts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 同期先と記録の保存（ADR 0018）。記録がどのアドレス帳のものかを取り違えないことを確かめる。 */
@RunWith(RobolectricTestRunner::class)
class PersistentContactSyncStoreTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val preferences = context.getSharedPreferences("contacts-sync-store-test", Context.MODE_PRIVATE)
  private val first = AddressBook("First (tester) #1", ContactsAccess.DAVX5_ADDRESS_BOOK)
  private val second = AddressBook("Second (tester) #2", ContactsAccess.DAVX5_ADDRESS_BOOK)
  private val record = ContactSyncRecord("00000000-0000-4000-8000-000000000001", "fp", ContactSyncState.RemovedFromContacts)

  private lateinit var database: YosugaDatabase

  private fun store() = PersistentContactSyncStore(preferences, database)

  @Before
  fun setUp() {
    preferences.edit().clear().commit()
    context.deleteDatabase(DATABASE)
    database = YosugaDatabase.build(context, DATABASE)
  }

  @After
  fun tearDown() {
    database.close()
    context.deleteDatabase(DATABASE)
  }

  @Test
  fun `選んだアドレス帳と記録を、作り直しても読める`() = runTest {
    store().run {
      setAddressBook(first)
      put(record)
    }

    assertEquals(first, store().addressBook())
    assertEquals(listOf(record), store().records())
  }

  @Test
  fun `同期をやめて同じアドレス帳を選び直しても、記録を残す`() = runTest {
    val store = store()
    store.setAddressBook(first)
    store.put(record)

    store.setAddressBook(null)
    assertNull(store.addressBook())
    store.setAddressBook(first)

    assertEquals(listOf(record), store.records())
  }

  @Test
  fun `別のアドレス帳に変えたら、記録を消す。消す前に作り直しても消える`() = runTest {
    store().run {
      setAddressBook(first)
      put(record)
      setAddressBook(second)
    }

    // 記録を消す前にプロセスが終わった場合に当たる。
    val reopened = store()
    assertEquals(second, reopened.addressBook())
    assertTrue(reopened.records().isEmpty())
  }

  private companion object {
    const val DATABASE = "contacts-sync-store-test.db"
  }
}
