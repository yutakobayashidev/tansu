package com.yutakobayashi.yosuga.data.folder

import com.yutakobayashi.yosuga.data.capture.CaptureFileNames
import com.yutakobayashi.yosuga.data.capture.CapturedPage
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.domain.Analysis
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.ImageProgress
import com.yutakobayashi.yosuga.domain.TwoSidedCard
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** フォルダの中身。 */
sealed interface FolderListing {
  /** まだフォルダを選んでいない。 */
  data object NotSelected : FolderListing

  /** 選んだフォルダが消えたか、読み取り権限を失った。選び直す必要がある。 */
  data class Unavailable(val treeUri: String) : FolderListing

  /** フォルダ直下の画像。[images] は [FolderImage.NEWEST_FIRST] の順。 */
  data class Listed(val treeUri: String, val name: String, val images: List<FolderImage>) : FolderListing
}

/** 撮影した画像を保存できるか。 */
sealed interface CaptureFolder {
  data object NotSelected : CaptureFolder

  /** 選んだフォルダが消えたか、読み取り権限を失った。 */
  data object Unavailable : CaptureFolder

  /** 読み取りだけを許可されている。書き込むにはフォルダを選び直す必要がある。 */
  data object ReadOnly : CaptureFolder

  data object Writable : CaptureFolder
}

/** 選んだフォルダに書き込む権限が無い。 */
class FolderNotWritableException(cause: Throwable? = null) : Exception(cause)

/** 名刺を完全に削除した結果（ADR 0016）。 */
enum class ImageDeletion {
  /** フォルダの画像と、アプリ内のデータを消した。 */
  Deleted,

  /** フォルダに書き込む権限が無く、画像を消せない。何も消していない。 */
  NotWritable,

  /** フォルダの画像を消せなかった。アプリ内のデータは消していない。 */
  Failed,
}

/**
 * 利用者が SAF で選んだフォルダを 1 つ保持し、その画像を列挙する（ADR 0002）。
 *
 * 画像が取り込み済みかは内容ハッシュで判定する。名刺画像と解析の主キーが内容ハッシュだからである。
 * ハッシュは更新日時とサイズが変わるまで DB に残し、一覧を開くたびに全画像を読み直さない。
 */
class FolderRepository(
  private val store: FolderStore,
  private val access: FolderAccess,
  database: YosugaDatabase,
  private val cards: CardRepository,
  private val ioDispatcher: CoroutineDispatcher,
) {
  private val hashes = database.folderImageHashDao()
  private val mutex = Mutex()
  private val _selected = MutableStateFlow(store.read())

  /** 選んだフォルダの tree URI。未選択なら `null`。 */
  val selected: StateFlow<String?> = _selected.asStateFlow()

  /** [treeUri] をフォルダにし、読み取りと書き込みの権限を永続化する。前のフォルダの権限は手放す。 */
  suspend fun select(treeUri: String): Unit = withContext(ioDispatcher) {
    mutex.withLock {
      access.persist(treeUri)
      val previous = store.read()
      store.write(treeUri)
      if (previous != null && previous != treeUri) {
        access.release(previous)
        hashes.clear()
      }
      _selected.value = treeUri
    }
  }

  /** 撮影した画像を、選んだフォルダに保存できるか。 */
  suspend fun captureFolder(): CaptureFolder = withContext(ioDispatcher) {
    val treeUri = store.read() ?: return@withContext CaptureFolder.NotSelected
    when {
      !access.hasPersistedPermission(treeUri) -> CaptureFolder.Unavailable
      !access.hasWritePermission(treeUri) -> CaptureFolder.ReadOnly
      else -> CaptureFolder.Writable
    }
  }

  /**
   * 撮影した [pages] を、選んだフォルダに [CaptureFileNames] の名前で保存し、作った画像を順に返す。
   *
   * 1 ページなら `-1.jpg` だけを作り、組は記録しない（片面）。2 ページなら、書き込んだ内容のハッシュで
   * 1 ページ目を表、2 ページ目を裏とする組を記録する（ADR 0014）。
   * 途中で失敗したら、作った画像を消してから例外を投げる。
   * 書き込む権限が無ければ [FolderNotWritableException]、それ以外で書けなければ [IOException]。
   */
  suspend fun saveCapture(pages: List<CapturedPage>, takenAt: LocalDateTime): List<FolderDocument> =
    withContext(ioDispatcher) {
      require(pages.isNotEmpty()) { "撮影したページがありません" }
      val treeUri = store.read() ?: throw FolderNotWritableException()
      if (!access.hasWritePermission(treeUri)) throw FolderNotWritableException()
      val created = mutableListOf<FolderDocument>()
      val hashes = mutableListOf<ContentHash>()
      try {
        CaptureFileNames.of(takenAt, pages.size).zip(pages).forEach { (name, page) ->
          val uri = access.createImage(treeUri, name)
          // 同じ名前があると provider が名前を変えるので、実際の名前を読み直す。
          created += FolderDocument(uri, access.displayName(uri) ?: name, lastModified = null, size = null)
          val digest = MessageDigest.getInstance("SHA-256")
          DigestInputStream(page.open(), digest).use { input -> access.openOutput(uri).use { output -> input.copyTo(output) } }
          hashes += ContentHash(digest.digest().toHex())
        }
        if (hashes.size == 2 && hashes[0] != hashes[1]) cards.recordTwoSided(TwoSidedCard(hashes[0], hashes[1]))
      } catch (e: Exception) {
        created.forEach { access.delete(it.uri) }
        throw e.asSaveFailure()
      }
      created
    }

  /**
   * 片面の画像 [frontUri] に、後から撮った裏 [page] を足す（ADR 0016）。
   *
   * 裏を選んだフォルダに保存し、表と裏の組として記録して、表の内容ハッシュを返す。解析し直すのは呼び出し側である。
   * 書き込めなければ [FolderNotWritableException]、表を読めないか保存に失敗したら [IOException] を投げる。
   */
  suspend fun addBack(frontUri: String, page: CapturedPage, takenAt: LocalDateTime): ContentHash =
    withContext(ioDispatcher) {
      val treeUri = store.read() ?: throw FolderNotWritableException()
      if (!access.hasWritePermission(treeUri)) throw FolderNotWritableException()
      val front = readHash(frontUri) ?: throw IOException("The front image is unreadable")
      var created: String? = null
      try {
        val uri = access.createImage(treeUri, CaptureFileNames.backOf(takenAt)).also { created = it }
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(page.open(), digest).use { input -> access.openOutput(uri).use { output -> input.copyTo(output) } }
        val back = ContentHash(digest.digest().toHex())
        // 表と同じ画像を裏にはしない。同じ名刺画像を 2 枚送ることになる。
        if (back == front) throw IOException("The back is the same image as the front")
        cards.attachBack(front, back)
      } catch (e: Exception) {
        created?.let(access::delete)
        throw e.asSaveFailure()
      }
      front
    }

  /** フォルダへの保存で起きた例外を、呼び出し側が扱える形にする。 */
  private fun Exception.asSaveFailure(): Exception =
    when (this) {
      is SecurityException -> FolderNotWritableException(this)
      is IOException, is CancellationException -> this
      // provider が document を作れないと IllegalArgumentException や IllegalStateException に、
      // 作りによっては UnsupportedOperationException などになる。呼び出し側が落ちないよう、保存の失敗として包む。
      is RuntimeException -> IOException(this)
      else -> this
    }

  /** 取り込み済みの名刺画像 [sourceImage] の、フォルダ内の画像。フォルダに無ければ `null`。 */
  suspend fun documentOf(sourceImage: ContentHash): FolderImage? = findInFolder(sourceImage)

  /** フォルダ直下の画像を列挙する。進み具合はまだ付けない。 */
  suspend fun list(): FolderListing = withContext(ioDispatcher) {
    val treeUri = store.read() ?: return@withContext FolderListing.NotSelected
    if (!access.hasPersistedPermission(treeUri)) return@withContext FolderListing.Unavailable(treeUri)
    try {
      val name = access.folderName(treeUri)
      val images = access.listImages(treeUri).map { it.toFolderImage() }.sortedWith(FolderImage.NEWEST_FIRST)
      FolderListing.Listed(treeUri, name, images)
    } catch (_: FolderUnavailableException) {
      FolderListing.Unavailable(treeUri)
    }
  }

  /**
   * [images] それぞれに進み具合を付けて返す。順序は保つ。
   *
   * 両面の名刺（ADR 0014）の裏は返さない。裏だけを別に解析させないためで、表が無くなっていても隠す。
   * 表は、裏もフォルダにあれば [FolderImage.isTwoSided] を付ける。
   * 内容を読めなかった画像は進み具合を `null` のまま返す。
   */
  suspend fun withProgress(images: List<FolderImage>): List<FolderImage> = withContext(ioDispatcher) {
    val hashByUri = mutex.withLock { contentHashes(images) }
    val present = hashByUri.values.toSet()
    val pairs = cards.twoSided(present)
    val backs = pairs.mapTo(HashSet()) { it.back }
    val twoSidedFronts = pairs.filter { it.back in present }.mapTo(HashSet()) { it.front }
    val progress = cards.progress(present)
    images
      .filterNot { image -> hashByUri[image.uri] in backs }
      .map { image ->
        val hash = hashByUri[image.uri]
        image.copy(progress = hash?.let(progress::getValue), isTwoSided = hash != null && hash in twoSidedFronts)
      }
  }

  /**
   * フォルダの画像 1 枚の内容ハッシュを、画像を読んで求める。読めなければ `null`。
   *
   * 取り込み前の画像が、既に取り込んだ名刺画像と同じ内容かを確かめるために使う。
   */
  suspend fun contentHash(documentUri: String): ContentHash? = withContext(ioDispatcher) { readHash(documentUri) }

  /**
   * フォルダの画像 1 枚を取り込み、その解析を返す（[CardRepository.import]）。
   *
   * 読めなければ [IOException] か [SecurityException] を投げる。
   */
  suspend fun import(documentUri: String): Analysis =
    withContext(ioDispatcher) { access.open(documentUri) }.let { input -> cards.import(input) }

  /**
   * 両面の名刺の表 [front] について、フォルダにある裏を取り込む（ADR 0014）。解析の前に呼ぶ。
   *
   * 裏を取り込めたか、取り込み済みなら `true` を返す。片面の名刺か、裏がフォルダに無ければ取り込まずに
   * `false` を返し、表だけを解析することになる。裏を読めなければ [IOException] か [SecurityException] を投げる。
   */
  suspend fun importBack(front: ContentHash): Boolean {
    val back = cards.backOf(front) ?: return false
    if (cards.sourceImage(back) != null) return true
    val image = findInFolder(back) ?: return false
    val input = withContext(ioDispatcher) { access.open(image.uri) }
    cards.importBack(front, input)
    return true
  }

  /**
   * 次に確認する画像。一覧の順（更新日時の新しい順）で最初の `確認待ち` の画像を返す。[except] は除く。
   *
   * 連続撮影（ADR 0015）でたまった確認待ちを、1 枚ずつ続けて確認できるようにする。無ければ `null`。
   */
  suspend fun nextAwaitingReview(except: String): FolderImage? {
    val listing = list() as? FolderListing.Listed ?: return null
    return withProgress(listing.images).firstOrNull { it.uri != except && it.progress == ImageProgress.AwaitingReview }
  }

  /**
   * フォルダの画像 [documentUri] と、その名刺にかかわるデータを完全に消す（ADR 0016）。
   *
   * 両面の名刺の表なら、裏の画像も消す。フォルダの画像を先に消し、消せたときだけアプリ内のデータを消す。
   * 途中で消せなくなっても、フォルダに画像が残っているのに名刺だけが消えた状態を作らない。
   */
  suspend fun deleteCompletely(documentUri: String): ImageDeletion =
    deleteCompletely(documentUri, withContext(ioDispatcher) { readHash(documentUri) })

  /**
   * 取り込み済みの名刺画像 [sourceImage] を、フォルダの画像ごと完全に消す（ADR 0016）。
   *
   * フォルダに元の画像がもう無ければ、アプリ内のデータだけを消す。
   */
  suspend fun deleteCompletely(sourceImage: ContentHash): ImageDeletion =
    when (val located = locate(sourceImage)) {
      is Located.Found -> deleteCompletely(located.images.first().uri, sourceImage)
      Located.Absent -> deleteCompletely(null, sourceImage)
      // フォルダを調べられないときは、元の画像が残っているかもしれない。名刺だけを消さない。
      Located.Unknown -> ImageDeletion.Failed
    }

  private suspend fun deleteCompletely(documentUri: String?, hash: ContentHash?): ImageDeletion {
    // 同じ内容の画像がフォルダにほかにもあれば、名刺と裏はその画像のものとして残し、選んだ画像だけを消す。
    val copies =
      when (val located = hash?.let { locate(it) }) {
        is Located.Found -> located.images.filter { it.uri != documentUri }
        Located.Absent, null -> emptyList()
        Located.Unknown -> return ImageDeletion.Failed
      }
    val backUri =
      if (hash == null || copies.isNotEmpty()) {
        null
      } else {
        when (val back = cards.backOf(hash)?.let { locate(it) }) {
          is Located.Found -> back.images.first().uri
          Located.Absent, null -> null
          Located.Unknown -> return ImageDeletion.Failed
        }
      }
    // この名刺にまとめた名刺の画像（ADR 0019）も、名刺と一緒に消える。フォルダの元の画像も消す。
    val mergedUris = ArrayList<String>()
    if (hash != null && copies.isEmpty()) {
      for (merged in cards.mergedImagesOnlyOf(hash)) {
        for (image in listOfNotNull(cards.backOf(merged), merged)) {
          when (val located = locate(image)) {
            is Located.Found -> mergedUris += located.images.map { it.uri }
            Located.Absent -> Unit
            Located.Unknown -> return ImageDeletion.Failed
          }
        }
      }
    }
    val uris = (mergedUris + listOfNotNull(backUri, documentUri)).distinct()
    if (uris.isNotEmpty()) {
      val writable =
        withContext(ioDispatcher) { mutex.withLock { store.read()?.let(access::hasWritePermission) == true } }
      if (!writable) return ImageDeletion.NotWritable
      // 裏から消す。表だけが消えると、裏は一覧に出ないまま残り、利用者が消せなくなる。
      val deleted = withContext(ioDispatcher) { uris.all(access::delete) }
      if (!deleted) return ImageDeletion.Failed
      hashes.delete(uris)
    }
    if (hash != null && copies.isEmpty()) cards.purge(hash)
    return ImageDeletion.Deleted
  }

  /** 内容が同じ画像をフォルダで探した結果。 */
  private sealed interface Located {
    /** フォルダにある。同じ内容の画像が複数あれば、すべて入る。 */
    class Found(val images: List<FolderImage>) : Located

    /** フォルダを列挙でき、無いと確かめられた。 */
    data object Absent : Located

    /** フォルダを列挙できないか、読めない画像があり、有るとも無いとも言えない。 */
    data object Unknown : Located
  }

  private suspend fun locate(hash: ContentHash): Located {
    val listing = list() as? FolderListing.Listed ?: return Located.Unknown
    val known = withContext(ioDispatcher) { mutex.withLock { contentHashes(listing.images) } }
    val found = listing.images.filter { known[it.uri] == hash }
    return when {
      found.isNotEmpty() -> Located.Found(found)
      // ハッシュを求められなかった画像があれば、それが探している画像かもしれない。
      known.size < listing.images.size -> Located.Unknown
      else -> Located.Absent
    }
  }

  /**
   * 両面の名刺（ADR 0014）の表 [front] に対する、フォルダ内の裏の画像。
   *
   * 片面の名刺か、裏がフォルダに無ければ `null` を返す。表示に使い、取り込みはしない。
   */
  suspend fun backImage(front: ContentHash): FolderImage? = cards.backOf(front)?.let { findInFolder(it) }

  private suspend fun findInFolder(hash: ContentHash): FolderImage? =
    (locate(hash) as? Located.Found)?.images?.first()

  /** 覚えているハッシュを使い、無いか古い画像だけを読んでハッシュを求める。 */
  private suspend fun contentHashes(images: List<FolderImage>): Map<String, ContentHash> {
    val cached = hashes.all().associateBy { it.documentUri }
    val fresh = mutableListOf<FolderImageHashEntity>()
    val result =
      try {
        buildMap {
          for (image in images) {
            // 画像を読むたびに取り消しを確かめる。取り消されたのに、残りの画像を読み続けない。
            currentCoroutineContext().ensureActive()
            val entry = cached[image.uri]
            if (entry != null && entry.lastModified == image.lastModified && entry.size == image.size) {
              put(image.uri, ContentHash(entry.contentHash))
              continue
            }
            val hash = readHash(image.uri) ?: continue
            put(image.uri, hash)
            fresh += FolderImageHashEntity(image.uri, image.lastModified, image.size, hash.value)
          }
        }
      } finally {
        // 取り消されても、求め終えたハッシュは覚える。次の列挙で同じ画像を読み直さない。
        if (fresh.isNotEmpty()) withContext(NonCancellable) { hashes.upsert(fresh) }
      }
    val present = images.mapTo(HashSet()) { it.uri }
    cached.keys.filterNot { it in present }.chunked(QUERY_CHUNK).forEach { hashes.delete(it) }
    return result
  }

  private fun readHash(documentUri: String): ContentHash? =
    try {
      access.open(documentUri).use { ContentHash(it.sha256Hex()) }
    } catch (_: IOException) {
      null
    } catch (_: SecurityException) {
      null
    }

  private fun FolderDocument.toFolderImage() = FolderImage(uri, displayName, lastModified, size)

  private companion object {
    const val QUERY_CHUNK = 500

    fun InputStream.sha256Hex(): String {
      val digest = MessageDigest.getInstance("SHA-256")
      val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
      while (true) {
        val read = read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
      return digest.digest().toHex()
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
  }
}
