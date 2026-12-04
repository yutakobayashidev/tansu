package dev.yutakobayashi.tansu.data.contacts

/** メモリに持つ連絡先。権限とアドレス帳の有無を切り替えられる。 */
class FakeContactsAccess : ContactsAccess {
  var permitted = true
  val books = mutableListOf(BOOK)

  /** アドレス帳ごとの、`UID` と連絡先。 */
  val contacts = mutableMapOf<String, ExistingContact>()
  val photos = mutableMapOf<String, ByteArray?>()
  var inserts = 0
  var updates = 0
  var deletes = 0

  private fun check() {
    if (!permitted) throw ContactsPermissionException()
  }

  override fun hasPermission(): Boolean = permitted

  override fun addressBooks(): List<AddressBook> = books.toList().also { check() }

  override fun find(book: AddressBook, uid: String): ExistingContact? = contacts[uid].also { check() }

  override fun insert(book: AddressBook, data: ContactData, photo: ByteArray?) {
    check()
    inserts++
    contacts[data.uid] = ExistingContact(data, isDeleted = false)
    photos[data.uid] = photo
  }

  override fun update(book: AddressBook, data: ContactData, photo: ByteArray?) {
    check()
    updates++
    contacts[data.uid] = ExistingContact(data, isDeleted = false)
    photos[data.uid] = photo
  }

  override fun delete(book: AddressBook, uid: String) {
    check()
    deletes++
    contacts.remove(uid)
  }

  /** 利用者か同期先が、連絡先の内容を書き換えたことにする。 */
  fun edit(uid: String, change: (List<ContactRow>) -> List<ContactRow>) {
    val current = contacts.getValue(uid)
    contacts[uid] = current.copy(data = current.data.copy(rows = change(current.data.rows)))
  }

  companion object {
    val BOOK = AddressBook("Experiment (tester) #1", ContactsAccess.DAVX5_ADDRESS_BOOK)
  }
}

class InMemoryContactSyncStore(private var book: AddressBook? = null) : ContactSyncStore {
  val stored = mutableMapOf<String, ContactSyncRecord>()

  override fun addressBook(): AddressBook? = book

  override fun setAddressBook(book: AddressBook?) {
    if (book != this.book) stored.clear()
    this.book = book
  }

  override suspend fun records(): List<ContactSyncRecord> = stored.values.toList()

  override suspend fun put(record: ContactSyncRecord) {
    stored[record.uid] = record
  }

  override suspend fun remove(uid: String) {
    stored.remove(uid)
  }
}
