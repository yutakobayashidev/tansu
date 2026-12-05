package com.yutakobayashi.yosuga.data.folder

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class InMemoryFolderStore : FolderStore {
  private var treeUri: String? = null

  override fun read(): String? = treeUri

  override fun write(treeUri: String) {
    this.treeUri = treeUri
  }
}

data class FakeDocument(val document: FolderDocument, val bytes: ByteArray?) {
  companion object {
    fun of(tree: String, name: String, lastModified: Long?, bytes: ByteArray?) =
      FakeDocument(FolderDocument("$tree/document/$name", name, lastModified, bytes?.size?.toLong()), bytes)
  }
}

class FakeFolderAccess : FolderAccess {
  val persisted = mutableSetOf<String>()
  val writable = mutableSetOf<String>()
  val documents = mutableListOf<FakeDocument>()
  val openCounts = mutableMapOf<String, Int>()
  var folderExists = true

  /** `false` なら、provider が読み取りしか渡さなかったように振る舞う。 */
  var grantsWrite = true

  /** この名前の画像への書き込みを [IOException] で失敗させる。 */
  var failWritingName: String? = null

  /** `null` でなければ、[createImage] でこの例外を投げる（provider の作りによる失敗）。 */
  var createFailure: RuntimeException? = null

  /** 同じ名前があったときの provider のように、作った document の名前を変える。 */
  var renameOnCreate: ((String) -> String)? = null

  override fun persist(treeUri: String) {
    persisted += treeUri
    if (grantsWrite) writable += treeUri else writable -= treeUri
  }

  override fun release(treeUri: String) {
    persisted -= treeUri
    writable -= treeUri
  }

  override fun hasPersistedPermission(treeUri: String): Boolean = treeUri in persisted

  override fun hasWritePermission(treeUri: String): Boolean = treeUri in writable

  override fun createImage(treeUri: String, displayName: String): String {
    if (treeUri !in writable) throw SecurityException("read only")
    createFailure?.let { throw it }
    val actualName = renameOnCreate?.invoke(displayName) ?: displayName
    val document = FakeDocument.of(treeUri, actualName, lastModified = null, bytes = ByteArray(0))
    documents += document
    return document.document.uri
  }

  override fun displayName(documentUri: String): String? =
    documents.firstOrNull { it.document.uri == documentUri }?.document?.displayName

  override fun openOutput(documentUri: String): OutputStream {
    val index = documents.indexOfFirst { it.document.uri == documentUri }
    check(index >= 0) { "missing $documentUri" }
    if (documents[index].document.displayName == failWritingName) throw IOException("disk full")
    return object : ByteArrayOutputStream() {
      override fun close() {
        val bytes = toByteArray()
        val current = documents[index]
        documents[index] = current.copy(document = current.document.copy(size = bytes.size.toLong()), bytes = bytes)
      }
    }
  }

  /** 真なら、document を消せない（provider が削除に対応していないなど）。 */
  var deleteFails = false

  override fun delete(documentUri: String): Boolean =
    !deleteFails && documents.removeAll { it.document.uri == documentUri }

  override fun folderName(treeUri: String): String =
    if (folderExists) "名刺" else throw FolderUnavailableException()

  override fun listImages(treeUri: String): List<FolderDocument> =
    if (folderExists) documents.map { it.document } else throw FolderUnavailableException()

  override fun open(documentUri: String): InputStream {
    val document = documents.first { it.document.uri == documentUri }
    openCounts.merge(document.document.displayName, 1, Int::plus)
    return ByteArrayInputStream(document.bytes ?: throw IOException("unreadable"))
  }
}

