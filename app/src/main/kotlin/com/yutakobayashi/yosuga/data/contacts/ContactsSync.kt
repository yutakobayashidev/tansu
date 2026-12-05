package com.yutakobayashi.yosuga.data.contacts

import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.domain.SavedCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 名刺 1 件の、連絡先との同期の状態。 */
enum class ContactSyncState {
  /** 連絡先の内容は、yosuga が最後に書いた内容のままである。 */
  Synced,

  /** 連絡先の側で編集されている。上書きしない。 */
  EditedInContacts,

  /** 連絡先の側で削除された。作り直さない。 */
  RemovedFromContacts,
}

/** 連絡先との同期の結果。設定画面に出す。 */
sealed interface ContactsSyncStatus {
  /** 同期先を選んでいない。 */
  data object Disabled : ContactsSyncStatus

  /** まだ同期していない。 */
  data object Idle : ContactsSyncStatus

  /** 連絡先を読み書きする権限が無い。 */
  data object PermissionRequired : ContactsSyncStatus

  /** 選んだアドレス帳が無くなった（同期アプリを消した、アドレス帳の同期をやめたなど）。 */
  data object AddressBookMissing : ContactsSyncStatus

  /**
   * 同期した。件数は、名刺ごとの状態の内訳。
   *
   * @property editedNames 連絡先の側で編集されていて、上書きしていない名刺の氏名。どれを上書きするかを利用者が判断できるように出す。
   */
  data class Done(val synced: Int, val edited: Int, val removed: Int, val editedNames: List<String> = emptyList()) :
    ContactsSyncStatus

  /** 想定外の失敗で、途中で止まった。 */
  data object Failed : ContactsSyncStatus
}

/** 名刺ごとに覚える、最後に連絡先へ書いた内容の要約と状態。 */
data class ContactSyncRecord(val uid: String, val fingerprint: String, val state: ContactSyncState)

/** [ContactSyncRecord] と、選んだアドレス帳の保存先。 */
interface ContactSyncStore {
  fun addressBook(): AddressBook?

  /**
   * 同期先を変える。`null` なら同期をやめる。
   *
   * 別のアドレス帳に変えたら、覚えている記録はすべて消す。同期をやめてから同じアドレス帳を選び直したときは、
   * 記録を残す。連絡先の側で削除された名刺を、選び直しただけで作り直さないためである。
   */
  fun setAddressBook(book: AddressBook?)

  suspend fun records(): List<ContactSyncRecord>

  suspend fun put(record: ContactSyncRecord)

  suspend fun remove(uid: String)
}

/**
 * 保存済みの名刺を、選んだアドレス帳の連絡先に写す（ADR 0018）。yosuga から連絡先への一方向である。
 *
 * 毎回、保存済みの名刺・覚えている記録・連絡先の今の内容を突き合わせる。途中で止まっても、次の実行で続きから進む。
 *
 * - 連絡先に無い名刺は、作る
 * - yosuga の側で内容が変わった名刺は、連絡先が yosuga の書いた内容のままなら更新する
 * - 連絡先の側で編集された名刺は、上書きしない。削除された名刺は、作り直さない
 * - yosuga で削除した名刺は、連絡先が yosuga の書いた内容のままなら、連絡先からも削除する
 */
class ContactsSync(
  private val cards: CardRepository,
  private val contacts: ContactsAccess,
  private val store: ContactSyncStore,
  private val photo: suspend (SavedCard) -> ByteArray? = { null },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private val mutex = Mutex()
  private val _status = MutableStateFlow<ContactsSyncStatus>(if (store.addressBook() == null) ContactsSyncStatus.Disabled else ContactsSyncStatus.Idle)
  val status: StateFlow<ContactsSyncStatus> = _status.asStateFlow()

  private val _addressBook = MutableStateFlow(store.addressBook())

  /** 選んだ同期先。選んでいなければ `null`。 */
  val addressBook: StateFlow<AddressBook?> = _addressBook.asStateFlow()

  /** 同期先を選ぶ。`null` なら同期をやめる。すでに書いた連絡先は消さない。 */
  suspend fun selectAddressBook(book: AddressBook?) {
    withContext(ioDispatcher) {
      mutex.withLock {
        store.setAddressBook(book)
        _addressBook.value = book
        _status.value = if (book == null) ContactsSyncStatus.Disabled else ContactsSyncStatus.Idle
      }
    }
    if (book != null) sync()
  }

  /** 同期先にできるアドレス帳。権限が無ければ空。 */
  suspend fun addressBooks(): List<AddressBook> =
    withContext(ioDispatcher) {
      try {
        if (contacts.hasPermission()) contacts.addressBooks() else emptyList()
      } catch (_: ContactsPermissionException) {
        emptyList()
      }
    }

  /**
   * 保存済みの名刺を連絡先に写す。
   *
   * @param overwriteEdited 連絡先の側で編集された名刺も、yosuga の内容で上書きするか。利用者が選んだときだけ真にする。
   */
  suspend fun sync(overwriteEdited: Boolean = false): ContactsSyncStatus =
    withContext(ioDispatcher) {
      mutex.withLock {
        val book = store.addressBook() ?: return@withLock ContactsSyncStatus.Disabled.also { _status.value = it }
        val result =
          try {
            when {
              !contacts.hasPermission() -> ContactsSyncStatus.PermissionRequired
              book !in contacts.addressBooks() -> ContactsSyncStatus.AddressBookMissing
              else -> reconcile(book, overwriteEdited)
            }
          } catch (e: CancellationException) {
            throw e
          } catch (_: ContactsPermissionException) {
            ContactsSyncStatus.PermissionRequired
          } catch (_: Exception) {
            ContactsSyncStatus.Failed
          }
        _status.value = result
        result
      }
    }

  private suspend fun reconcile(book: AddressBook, overwriteEdited: Boolean): ContactsSyncStatus {
    val saved = cards.savedCards()
    val records = store.records().associateBy { it.uid }.toMutableMap()
    for (card in saved) {
      val data = ContactData.of(card.card)
      val record = records[data.uid]
      val existing = contacts.find(book, data.uid)
      val state =
        when {
          // 連絡先に無い。初めてなら作る。前に書いたものが無くなっていれば、利用者か同期先が消したので作り直さない。
          existing == null || existing.isDeleted ->
            if (record == null) {
              contacts.insert(book, data, photo(card))
              ContactSyncState.Synced
            } else {
              ContactSyncState.RemovedFromContacts
            }
          // 連絡先にあるが、記録が無い（アプリを入れ直した、同期先から戻ってきた）。同じ内容なら、そのまま引き継ぐ。
          record == null ->
            if (existing.data.fingerprint == data.fingerprint) ContactSyncState.Synced else edited(book, data, overwriteEdited)
          // 連絡先が、yosuga の最後に書いた内容と違う。連絡先の側で編集されている。
          existing.data.fingerprint != record.fingerprint && existing.data.fingerprint != data.fingerprint ->
            edited(book, data, overwriteEdited)
          // yosuga の側で内容が変わった（解析し直して置き換えた）。
          existing.data.fingerprint != data.fingerprint -> {
            contacts.update(book, data)
            ContactSyncState.Synced
          }
          else -> ContactSyncState.Synced
        }
      val fingerprint = if (state == ContactSyncState.Synced) data.fingerprint else record?.fingerprint ?: data.fingerprint
      val updated = ContactSyncRecord(data.uid, fingerprint, state)
      if (updated != record) store.put(updated)
      records[data.uid] = updated
    }
    // yosuga で削除した名刺（解析し直して別の `UID` に置き換わった名刺を含む）は、連絡先からも削除する。
    // ただし、連絡先が yosuga の書いた内容のままのときに限る。連絡先の側で編集されていれば、連絡先は残し、
    // 記録だけを消して yosuga の管理から外す。利用者が手を入れた連絡先を、黙って消さない。
    val savedUids = saved.mapTo(HashSet()) { it.card.uid.toString() }
    for (uid in records.keys.filterNot { it in savedUids }) {
      val record = records.getValue(uid)
      val existing = contacts.find(book, uid)
      if (existing != null && !existing.isDeleted && existing.data.fingerprint == record.fingerprint) contacts.delete(book, uid)
      store.remove(uid)
      records.remove(uid)
    }
    val editedUids = records.values.filter { it.state == ContactSyncState.EditedInContacts }.mapTo(HashSet()) { it.uid }
    return ContactsSyncStatus.Done(
      synced = records.values.count { it.state == ContactSyncState.Synced },
      edited = editedUids.size,
      removed = records.values.count { it.state == ContactSyncState.RemovedFromContacts },
      editedNames = saved.filter { it.card.uid.toString() in editedUids }.map { it.card.fn.value },
    )
  }

  private fun edited(book: AddressBook, data: ContactData, overwrite: Boolean): ContactSyncState {
    if (!overwrite) return ContactSyncState.EditedInContacts
    contacts.update(book, data)
    return ContactSyncState.Synced
  }
}
