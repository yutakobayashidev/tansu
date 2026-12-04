package dev.yutakobayashi.tansu.data.contacts

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import dev.yutakobayashi.tansu.data.card.TansuDatabase

/**
 * 名刺ごとの、連絡先との同期の記録（ADR 0018）。主キーは名刺の `UID`。
 *
 * 名刺の表を参照しない。名刺を削除したあとに、連絡先からも削除するための手がかりとして残すためである。
 */
@Entity(tableName = "contact_sync")
internal data class ContactSyncEntity(
  @PrimaryKey val uid: String,
  /** tansu が最後に連絡先へ書いた内容の要約。 */
  val fingerprint: String,
  /** [ContactSyncState] の名前。 */
  val state: String,
)

@Dao
internal interface ContactSyncDao {
  @Query("SELECT * FROM contact_sync")
  suspend fun all(): List<ContactSyncEntity>

  @Upsert
  suspend fun upsert(entity: ContactSyncEntity)

  @Query("DELETE FROM contact_sync WHERE uid = :uid")
  suspend fun delete(uid: String)

  @Query("DELETE FROM contact_sync")
  suspend fun clear()
}

/**
 * 選んだアドレス帳を SharedPreferences に、名刺ごとの記録を Room に置く [ContactSyncStore]。
 *
 * 同期先を変えたら、記録をすべて消す。記録は、選んでいるアドレス帳についてのものだからである。
 */
class PersistentContactSyncStore(
  private val preferences: SharedPreferences,
  database: TansuDatabase,
) : ContactSyncStore {
  private val dao = database.contactSyncDao()

  override fun addressBook(): AddressBook? {
    val name = preferences.getString(KEY_NAME, null) ?: return null
    val type = preferences.getString(KEY_TYPE, null) ?: return null
    return AddressBook(name, type)
  }

  override fun setAddressBook(book: AddressBook?) {
    if (book == addressBook()) return
    preferences.edit(commit = true) {
      if (book == null) {
        remove(KEY_NAME)
        remove(KEY_TYPE)
      } else {
        putString(KEY_NAME, book.name)
        putString(KEY_TYPE, book.type)
      }
      // 記録を消す前にプロセスが終わっても、次の起動で消せるようにする。
      putBoolean(KEY_RECORDS_STALE, true)
    }
  }

  override suspend fun records(): List<ContactSyncRecord> {
    clearIfStale()
    return dao.all().mapNotNull { entity ->
      val state = ContactSyncState.entries.firstOrNull { it.name == entity.state } ?: return@mapNotNull null
      ContactSyncRecord(entity.uid, entity.fingerprint, state)
    }
  }

  override suspend fun put(record: ContactSyncRecord) {
    clearIfStale()
    dao.upsert(ContactSyncEntity(record.uid, record.fingerprint, record.state.name))
  }

  override suspend fun remove(uid: String) {
    dao.delete(uid)
  }

  private suspend fun clearIfStale() {
    if (!preferences.getBoolean(KEY_RECORDS_STALE, false)) return
    dao.clear()
    preferences.edit(commit = true) { remove(KEY_RECORDS_STALE) }
  }

  companion object {
    const val FILE_NAME = "contacts_sync"
    private const val KEY_NAME = "account_name"
    private const val KEY_TYPE = "account_type"
    private const val KEY_RECORDS_STALE = "records_stale"
  }
}
