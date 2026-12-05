package com.yutakobayashi.yosuga.data.contacts

import android.Manifest
import android.accounts.AccountManager
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.core.content.ContextCompat

/**
 * Contacts Provider を使う [ContactsAccess]（ADR 0018）。
 *
 * 同期アプリ（DAVx⁵）のアドレス帳のアカウントに、ふつうのアプリとして読み書きする。`CALLER_IS_SYNCADAPTER` は付けない。
 * 付けると変更の印（`DIRTY`）が立たず、同期アプリが変更に気付かないためである。
 * 名刺の `UID` は raw contact の `SYNC1` に入れる。DAVx⁵ がその値を vCard の `UID` として上げる（実験 0002）。
 * `SOURCE_ID` と `SYNC2`〜`SYNC4` は同期アプリの列なので書かない。
 */
class AndroidContactsAccess(private val context: Context) : ContactsAccess {
  private val resolver = context.contentResolver

  override fun hasPermission(): Boolean =
    listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS).all {
      ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

  override fun addressBooks(): List<AddressBook> = guarded {
    val type = ContactsAccess.DAVX5_ADDRESS_BOOK
    val found = LinkedHashSet<AddressBook>()
    // 同期アプリは、アドレス帳ごとに連絡先の設定の行を作る。連絡先が 1 件も無いアドレス帳も、ここから見つかる。
    resolver
      .query(
        ContactsContract.Settings.CONTENT_URI,
        arrayOf(ContactsContract.Settings.ACCOUNT_NAME),
        "${ContactsContract.Settings.ACCOUNT_TYPE} = ?",
        arrayOf(type),
        null,
      )
      ?.use { cursor -> while (cursor.moveToNext()) cursor.getString(0)?.let { found += AddressBook(it, type) } }
    // 設定の行が無い版に備えて、アカウントの一覧からも探す。見えないアカウントは返らないだけで、失敗にはしない。
    runCatching { AccountManager.get(context).getAccountsByType(type) }
      .getOrDefault(emptyArray())
      .forEach { found += AddressBook(it.name, it.type) }
    found.sortedBy { it.name }
  }

  override fun find(book: AddressBook, uid: String): ExistingContact? = guarded {
    val (id, isDeleted) = rawContact(book, uid) ?: return@guarded null
    ExistingContact(ContactData(uid, rows(id)), isDeleted)
  }

  override fun insert(book: AddressBook, data: ContactData, photo: ByteArray?) = guarded {
    val operations = ArrayList<ContentProviderOperation>()
    operations +=
      ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
        .withValue(RawContacts.ACCOUNT_TYPE, book.type)
        .withValue(RawContacts.ACCOUNT_NAME, book.name)
        .withValue(RawContacts.SYNC1, data.uid)
        .build()
    data.rows.forEach { row ->
      operations += ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0).withRow(row).build()
    }
    val results = resolver.applyBatch(ContactsContract.AUTHORITY, operations)
    val id = results.first().uri?.let(ContentUris::parseId)
    if (id != null && photo != null) writePhoto(id, photo)
  }

  override fun update(book: AddressBook, data: ContactData) = guarded {
    val (id, _) = rawContact(book, data.uid) ?: return@guarded insert(book, data, photo = null)
    val current = rows(id).groupBy { it.kind.mimeType }
    val wanted = data.rows.groupBy { it.kind.mimeType }
    // 内容が変わった種類だけを入れ替える。変わっていない種類の行は、利用者が足した列（ふりがな・種別など）ごと残す。
    val changed =
      MIME_TYPES.filter { type ->
        ContactData.fingerprintOf(current[type].orEmpty()) != ContactData.fingerprintOf(wanted[type].orEmpty())
      }
    if (changed.isEmpty()) return@guarded
    val operations = ArrayList<ContentProviderOperation>()
    operations +=
      ContentProviderOperation.newDelete(Data.CONTENT_URI)
        .withSelection(
          "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} IN (${changed.joinToString(",") { "?" }})",
          arrayOf(id.toString()) + changed,
        )
        .build()
    changed.flatMap { wanted[it].orEmpty() }.forEach { row ->
      operations += ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, id).withRow(row).build()
    }
    resolver.applyBatch(ContactsContract.AUTHORITY, operations)
    Unit
  }

  override fun delete(book: AddressBook, uid: String) = guarded {
    val (id, _) = rawContact(book, uid) ?: return@guarded
    // 同期アプリでない呼び出しの削除は、削除の印を付けるだけである。同期先から消すのは同期アプリが行う。
    resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI, id), null, null)
    Unit
  }

  /** [book] にある `SYNC1` が [uid] の raw contact の、行番号と削除の印。 */
  private fun rawContact(book: AddressBook, uid: String): Pair<Long, Boolean>? =
    resolver
      .query(
        RawContacts.CONTENT_URI,
        arrayOf(RawContacts._ID, RawContacts.DELETED),
        "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.ACCOUNT_NAME} = ? AND ${RawContacts.SYNC1} = ?",
        arrayOf(book.type, book.name, uid),
        // 削除の印の無い行を先にする。
        "${RawContacts.DELETED} ASC",
      )
      ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) to (cursor.getInt(1) != 0) else null }

  private fun rows(rawContactId: Long): List<ContactRow> =
    resolver
      .query(
        Data.CONTENT_URI,
        arrayOf(Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4, Data.DATA5, Data.DATA6),
        "${Data.RAW_CONTACT_ID} = ?",
        arrayOf(rawContactId.toString()),
        Data._ID,
      )
      ?.use { cursor ->
        buildList {
          while (cursor.moveToNext()) {
            fun text(index: Int) = cursor.getString(index).orEmpty()
            val value = text(1)
            when (cursor.getString(0)) {
              StructuredName.CONTENT_ITEM_TYPE ->
                // DATA3 姓、DATA2 名、DATA5 ミドルネーム、DATA4 敬称、DATA6 接尾辞。
                add(ContactRow(ContactRow.Kind.Name, value, listOf(text(3), text(2), text(5), text(4), text(6))))
              Nickname.CONTENT_ITEM_TYPE -> add(ContactRow(ContactRow.Kind.Nickname, value))
              // DATA5 部署、DATA4 役職。
              Organization.CONTENT_ITEM_TYPE -> add(ContactRow(ContactRow.Kind.Organization, value, listOf(text(5), text(4))))
              Phone.CONTENT_ITEM_TYPE ->
                add(
                  ContactRow(
                    when (cursor.getInt(2)) {
                      Phone.TYPE_MOBILE, Phone.TYPE_WORK_MOBILE -> ContactRow.Kind.PhoneMobile
                      Phone.TYPE_FAX_WORK, Phone.TYPE_FAX_HOME, Phone.TYPE_OTHER_FAX -> ContactRow.Kind.FaxWork
                      else -> ContactRow.Kind.PhoneWork
                    },
                    value,
                  )
                )
              Email.CONTENT_ITEM_TYPE -> add(ContactRow(ContactRow.Kind.Email, value))
              StructuredPostal.CONTENT_ITEM_TYPE -> add(ContactRow(ContactRow.Kind.Address, value))
              Website.CONTENT_ITEM_TYPE -> add(ContactRow(ContactRow.Kind.Website, value))
              Note.CONTENT_ITEM_TYPE -> add(ContactRow(ContactRow.Kind.Note, value))
            }
          }
        }
      }
      .orEmpty()

  private fun ContentProviderOperation.Builder.withRow(row: ContactRow): ContentProviderOperation.Builder =
    when (row.kind) {
      ContactRow.Kind.Name ->
        withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
          .withValue(StructuredName.DISPLAY_NAME, row.value)
          .withValue(StructuredName.FAMILY_NAME, row.detail.getOrNull(0).nullIfEmpty())
          .withValue(StructuredName.GIVEN_NAME, row.detail.getOrNull(1).nullIfEmpty())
          .withValue(StructuredName.MIDDLE_NAME, row.detail.getOrNull(2).nullIfEmpty())
          .withValue(StructuredName.PREFIX, row.detail.getOrNull(3).nullIfEmpty())
          .withValue(StructuredName.SUFFIX, row.detail.getOrNull(4).nullIfEmpty())
      ContactRow.Kind.Nickname ->
        withValue(Data.MIMETYPE, Nickname.CONTENT_ITEM_TYPE).withValue(Nickname.NAME, row.value).withValue(Nickname.TYPE, Nickname.TYPE_OTHER_NAME)
      ContactRow.Kind.Organization ->
        withValue(Data.MIMETYPE, Organization.CONTENT_ITEM_TYPE)
          .withValue(Organization.COMPANY, row.value.nullIfEmpty())
          .withValue(Organization.DEPARTMENT, row.detail.getOrNull(0).nullIfEmpty())
          .withValue(Organization.TITLE, row.detail.getOrNull(1).nullIfEmpty())
          .withValue(Organization.TYPE, Organization.TYPE_WORK)
      ContactRow.Kind.PhoneWork -> phone(row.value, Phone.TYPE_WORK)
      ContactRow.Kind.PhoneMobile -> phone(row.value, Phone.TYPE_MOBILE)
      ContactRow.Kind.FaxWork -> phone(row.value, Phone.TYPE_FAX_WORK)
      ContactRow.Kind.Email ->
        withValue(Data.MIMETYPE, Email.CONTENT_ITEM_TYPE).withValue(Email.ADDRESS, row.value).withValue(Email.TYPE, Email.TYPE_WORK)
      ContactRow.Kind.Address ->
        withValue(Data.MIMETYPE, StructuredPostal.CONTENT_ITEM_TYPE)
          .withValue(StructuredPostal.FORMATTED_ADDRESS, row.value)
          .withValue(StructuredPostal.TYPE, StructuredPostal.TYPE_WORK)
      ContactRow.Kind.Website ->
        withValue(Data.MIMETYPE, Website.CONTENT_ITEM_TYPE).withValue(Website.URL, row.value).withValue(Website.TYPE, Website.TYPE_WORK)
      ContactRow.Kind.Note -> withValue(Data.MIMETYPE, Note.CONTENT_ITEM_TYPE).withValue(Note.NOTE, row.value)
    }

  private fun ContentProviderOperation.Builder.phone(number: String, type: Int): ContentProviderOperation.Builder =
    withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER, number).withValue(Phone.TYPE, type)

  /**
   * 写真を書く。データ行の BLOB ではなく表示用の写真として渡し、縮小は Contacts Provider に任せる。
   * 書けなくても、連絡先の本体は残す。
   */
  private fun writePhoto(rawContactId: Long, jpeg: ByteArray) {
    val uri: Uri =
      Uri.withAppendedPath(
        ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawContactId),
        RawContacts.DisplayPhoto.CONTENT_DIRECTORY,
      )
    runCatching { resolver.openAssetFileDescriptor(uri, "rw")?.use { it.createOutputStream().use { out -> out.write(jpeg) } } }
  }

  private val ContactRow.Kind.mimeType: String
    get() =
      when (this) {
        ContactRow.Kind.Name -> StructuredName.CONTENT_ITEM_TYPE
        ContactRow.Kind.Nickname -> Nickname.CONTENT_ITEM_TYPE
        ContactRow.Kind.Organization -> Organization.CONTENT_ITEM_TYPE
        ContactRow.Kind.PhoneWork, ContactRow.Kind.PhoneMobile, ContactRow.Kind.FaxWork -> Phone.CONTENT_ITEM_TYPE
        ContactRow.Kind.Email -> Email.CONTENT_ITEM_TYPE
        ContactRow.Kind.Address -> StructuredPostal.CONTENT_ITEM_TYPE
        ContactRow.Kind.Website -> Website.CONTENT_ITEM_TYPE
        ContactRow.Kind.Note -> Note.CONTENT_ITEM_TYPE
      }

  private fun String?.nullIfEmpty(): String? = this?.takeIf { it.isNotEmpty() }

  private inline fun <T> guarded(block: () -> T): T =
    try {
      block()
    } catch (e: SecurityException) {
      throw ContactsPermissionException(e)
    }

  private companion object {
    /** yosuga が書く種類のデータ行。更新のときは、このうち内容が変わった種類だけを入れ替える。 */
    val MIME_TYPES =
      arrayOf(
        StructuredName.CONTENT_ITEM_TYPE,
        Nickname.CONTENT_ITEM_TYPE,
        Organization.CONTENT_ITEM_TYPE,
        Phone.CONTENT_ITEM_TYPE,
        Email.CONTENT_ITEM_TYPE,
        StructuredPostal.CONTENT_ITEM_TYPE,
        Website.CONTENT_ITEM_TYPE,
        Note.CONTENT_ITEM_TYPE,
      )
  }
}
