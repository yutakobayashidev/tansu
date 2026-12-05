package com.yutakobayashi.yosuga.data.contacts

/** 連絡先の同期先にできるアドレス帳。同期アプリ（DAVx⁵）が作るアカウントである。 */
data class AddressBook(val name: String, val type: String)

/** アドレス帳にある、名刺に対応する連絡先。 */
data class ExistingContact(
  /** 連絡先に今ある内容。写真は含まない。 */
  val data: ContactData,
  /** 利用者か同期アプリが削除し、同期を待っている。 */
  val isDeleted: Boolean,
)

/** 連絡先を読み書きする権限が無い。 */
class ContactsPermissionException(cause: Throwable? = null) : Exception(cause)

/**
 * Android の連絡先（Contacts Provider）への読み書き（ADR 0018）。テストで偽の実装に差し替える。
 *
 * 名刺と連絡先は、名刺の `UID` で対応を取る。連絡先の行番号は覚えない。同期アプリがアドレス帳を作り直すと変わるためである。
 * どの操作も、権限が無ければ [ContactsPermissionException] を投げる。
 */
interface ContactsAccess {
  /** 連絡先を読み書きする権限があるか。 */
  fun hasPermission(): Boolean

  /** 同期先にできるアドレス帳。 */
  fun addressBooks(): List<AddressBook>

  /** [book] にある、`UID` が [uid] の連絡先。無ければ `null`。 */
  fun find(book: AddressBook, uid: String): ExistingContact?

  /**
   * [book] に [data] の連絡先を作る。[photo] は JPEG で、付けないなら `null`。
   * 写真を書くのは、作るときだけである。あとから差し替えたり消したりしない。
   */
  fun insert(book: AddressBook, data: ContactData, photo: ByteArray?)

  /**
   * [book] の `UID` が [data] と同じ連絡先を、[data] の内容にする。
   *
   * 内容が変わった種類のデータ行だけを入れ替える。変わっていない種類の行と、yosuga が書かない種類の行
   * （誕生日・グループなど）、写真には触れない。利用者が連絡先に足したものを、必要以上に消さないためである。
   */
  fun update(book: AddressBook, data: ContactData)

  /** [book] の `UID` が [uid] の連絡先を削除する。同期先からの削除は、同期アプリが行う。 */
  fun delete(book: AddressBook, uid: String)

  companion object {
    /** DAVx⁵ がアドレス帳ごとに作るアカウントの種別。 */
    const val DAVX5_ADDRESS_BOOK = "at.bitfire.davdroid.address_book"
  }
}
