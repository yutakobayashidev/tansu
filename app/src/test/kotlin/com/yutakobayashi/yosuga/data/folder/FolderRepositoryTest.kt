package com.yutakobayashi.yosuga.data.folder

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.capture.fakePage
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.ImageProgress
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FolderRepositoryTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val store = InMemoryFolderStore()
  private val access = FakeFolderAccess()

  private lateinit var database: YosugaDatabase
  private lateinit var cards: CardRepository
  private lateinit var repository: FolderRepository

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    database = YosugaDatabase.build(context, DATABASE)
    cards = CardRepository(
      database,
      SourceImageFiles(imageDirectory),
      SharedImageFiles(File(context.cacheDir, "exports/images")),
      Dispatchers.Unconfined,
    )
    repository = FolderRepository(store, access, database, cards, Dispatchers.Unconfined)
  }

  @After
  fun tearDown() {
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
  }

  @Test
  fun notSelectedUntilFolderIsChosen() = runTest {
    assertNull(repository.selected.value)
    assertEquals(FolderListing.NotSelected, repository.list())
  }

  @Test
  fun selectingFolderPersistsPermissionAndRemembersIt() = runTest {
    repository.select(TREE)

    assertEquals(setOf(TREE), access.persisted)
    assertEquals(TREE, store.read())
    assertEquals(TREE, repository.selected.value)
  }

  @Test
  fun selectingAnotherFolderReleasesPreviousPermission() = runTest {
    repository.select(TREE)
    repository.select(OTHER_TREE)

    assertEquals(setOf(OTHER_TREE), access.persisted)
    assertEquals(OTHER_TREE, store.read())
  }

  @Test
  fun reselectingSameFolderKeepsPermission() = runTest {
    repository.select(TREE)
    repository.select(TREE)

    assertEquals(setOf(TREE), access.persisted)
  }

  @Test
  fun listsImagesNewestFirst() = runTest {
    // AC1: 更新日時の降順。同時刻は名前順、更新日時の無い画像は末尾。
    access.documents +=
      listOf(
        document("old.jpg", lastModified = 1_000),
        document("unknown.jpg", lastModified = null),
        document("new.jpg", lastModified = 3_000),
        document("b-mid.jpg", lastModified = 2_000),
        document("a-mid.jpg", lastModified = 2_000),
      )
    repository.select(TREE)

    val listing = repository.list() as FolderListing.Listed

    assertEquals("名刺", listing.name)
    assertEquals(
      listOf("new.jpg", "a-mid.jpg", "b-mid.jpg", "old.jpg", "unknown.jpg"),
      listing.images.map { it.displayName },
    )
  }

  @Test
  fun lostPermissionAsksToReselect() = runTest {
    repository.select(TREE)
    access.persisted.clear()

    assertEquals(FolderListing.Unavailable(TREE), repository.list())
  }

  @Test
  fun deletedFolderAsksToReselect() = runTest {
    repository.select(TREE)
    access.folderExists = false

    assertEquals(FolderListing.Unavailable(TREE), repository.list())
  }

  @Test
  fun progressFollowsAnalysisOfSameContent() = runTest {
    // AC1: 保存済み（完了）と確認待ちにバッジが付く。取り込み前の画像は未処理。
    access.documents +=
      listOf(
        document("completed.jpg", lastModified = 3, bytes = COMPLETED),
        document("awaiting.jpg", lastModified = 2, bytes = AWAITING),
        document("new.jpg", lastModified = 1, bytes = NEW),
      )
    repository.select(TREE)
    complete(COMPLETED)
    awaitReview(AWAITING)

    val progress = progressByName()

    assertEquals(
      mapOf(
        "completed.jpg" to ImageProgress.Completed,
        "awaiting.jpg" to ImageProgress.AwaitingReview,
        "new.jpg" to ImageProgress.Unprocessed,
      ),
      progress,
    )
  }

  @Test
  fun copyOfSavedImageIsAlsoCompleted() = runTest {
    // 解析は内容ハッシュ単位なので、同じ内容の別ファイルも完了として扱う（AC5 と整合）。
    access.documents += listOf(document("a.jpg", 2, bytes = COMPLETED), document("a-copy.jpg", 1, bytes = COMPLETED))
    repository.select(TREE)
    complete(COMPLETED)

    assertEquals(
      mapOf("a.jpg" to ImageProgress.Completed, "a-copy.jpg" to ImageProgress.Completed),
      progressByName(),
    )
  }

  @Test
  fun unchangedImagesAreNotReadAgain() = runTest {
    access.documents += listOf(document("a.jpg", 1, bytes = NEW), document("b.jpg", 2, bytes = AWAITING))
    repository.select(TREE)

    progressByName()
    progressByName()

    assertEquals(mapOf("a.jpg" to 1, "b.jpg" to 1), access.openCounts)
  }

  @Test
  fun modifiedImageIsReadAgain() = runTest {
    access.documents += document("a.jpg", 1, bytes = NEW)
    repository.select(TREE)
    progressByName()
    complete(COMPLETED)

    access.documents[0] = document("a.jpg", 2, bytes = COMPLETED)

    assertEquals(mapOf("a.jpg" to ImageProgress.Completed), progressByName())
    assertEquals(mapOf("a.jpg" to 2), access.openCounts)
  }

  @Test
  fun unreadableImageHasNoBadge() = runTest {
    access.documents += document("broken.jpg", 1, bytes = null)
    repository.select(TREE)

    val images = (repository.list() as FolderListing.Listed).images

    assertNull(repository.withProgress(images).single().progress)
  }

  private suspend fun progressByName(): Map<String, ImageProgress?> {
    val images = (repository.list() as FolderListing.Listed).images
    return repository.withProgress(images).associate { it.displayName to it.progress }
  }

  private suspend fun awaitReview(bytes: ByteArray) {
    val analysis = cards.import(ByteArrayInputStream(bytes))
    cards.startAnalysis(analysis.sourceImage)
    cards.recordReadResult(analysis.sourceImage, listOf(Candidate.fromRaw(analysis.sourceImage, "山田 太郎")))
  }

  private suspend fun complete(bytes: ByteArray) {
    awaitReview(bytes)
    val hash = cards.import(ByteArrayInputStream(bytes)).sourceImage
    val card = (Candidate.fromRaw(hash, "山田 太郎").confirm() as ConfirmationResult.Confirmed).card
    cards.completeReview(hash, listOf(card))
  }

  private fun document(name: String, lastModified: Long?, bytes: ByteArray? = NEW) =
    FakeDocument.of(TREE, name, lastModified, bytes)

  @Test
  fun captureFolderReflectsSelectionAndWritePermission() = runTest {
    assertEquals(CaptureFolder.NotSelected, repository.captureFolder())

    repository.select(TREE)
    assertEquals(CaptureFolder.Writable, repository.captureFolder())

    access.writable.clear()
    assertEquals(CaptureFolder.ReadOnly, repository.captureFolder())

    access.persisted.clear()
    assertEquals(CaptureFolder.Unavailable, repository.captureFolder())
  }

  @Test
  fun savingOnePageCreatesOnlyFrontImage() = runTest {
    repository.select(TREE)

    val saved = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT)

    assertEquals(listOf("yosuga-20261204-093005-1.jpg"), saved.map { it.displayName })
    assertEquals(listOf("yosuga-20261204-093005-1.jpg"), access.documents.map { it.document.displayName })
    assertArrayEquals(NEW, access.documents.single().bytes)
  }

  @Test
  fun savingTwoPagesCreatesFrontThenBack() = runTest {
    repository.select(TREE)

    val saved = repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)

    assertEquals(listOf("yosuga-20261204-093005-1.jpg", "yosuga-20261204-093005-2.jpg"), saved.map { it.displayName })
    assertEquals(saved.map { it.uri }, access.documents.map { it.document.uri })
    assertArrayEquals(NEW, access.documents[0].bytes)
    assertArrayEquals(AWAITING, access.documents[1].bytes)
    // 保存した画像はフォルダの一覧に出る。
    val listed = repository.list() as FolderListing.Listed
    assertEquals(saved.map { it.uri }.toSet(), listed.images.map { it.uri }.toSet())
  }

  @Test
  fun savingToReadOnlyFolderFailsWithoutCreatingImages() = runTest {
    access.grantsWrite = false
    repository.select(TREE)

    val error = runCatching { repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT) }.exceptionOrNull()

    assertTrue(error is FolderNotWritableException)
    assertEquals(emptyList<FakeDocument>(), access.documents)
  }

  @Test
  fun failedBackPageRemovesAlreadySavedFront() = runTest {
    repository.select(TREE)
    access.failWritingName = "yosuga-20261204-093005-2.jpg"

    val error =
      runCatching { repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT) }.exceptionOrNull()

    assertTrue(error is IOException)
    assertEquals(emptyList<FakeDocument>(), access.documents)
  }

  @Test
  fun unexpectedProviderErrorBecomesAnIoError() = runTest {
    // provider が UnsupportedOperationException などを投げても、呼び出し側が落ちないよう保存の失敗にする。
    repository.select(TREE)
    access.createFailure = UnsupportedOperationException("not supported")

    val error = runCatching { repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT) }.exceptionOrNull()

    assertTrue(error is IOException)
    assertEquals(emptyList<FakeDocument>(), access.documents)
  }

  @Test
  fun savedDocumentUsesTheNameTheProviderChose() = runTest {
    // 同じ名前があると provider が名前を変える。一覧と同じく実際の名前を返す。
    repository.select(TREE)
    access.renameOnCreate = { it.removeSuffix(".jpg") + " (1).jpg" }

    val saved = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT)

    assertEquals(listOf("yosuga-20261204-093005-1 (1).jpg"), saved.map { it.displayName })
  }

  @Test
  fun savingOnePageDoesNotRecordATwoSidedCard() = runTest {
    // ADR 0014: 片面は組を作らず、これまでの 1 枚と同じに扱う。
    repository.select(TREE)

    repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT)

    assertNull(cards.backOf(hash(NEW)))
    val listed = repository.withProgress((repository.list() as FolderListing.Listed).images).single()
    assertFalse(listed.isTwoSided)
  }

  @Test
  fun savingTwoPagesRecordsTheFrontAndBackByContentHash() = runTest {
    repository.select(TREE)

    repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)

    assertEquals(hash(AWAITING), cards.backOf(hash(NEW)))
  }

  @Test
  fun listingHidesTheBackAndMarksTheFront() = runTest {
    // ADR 0014: 裏は一覧に出さず、表に「両面」の印を付ける。
    access.documents += document("other.jpg", lastModified = 1_000, bytes = COMPLETED)
    repository.select(TREE)
    repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)

    val images = repository.withProgress((repository.list() as FolderListing.Listed).images)

    assertEquals(setOf("yosuga-20261204-093005-1.jpg", "other.jpg"), images.map { it.displayName }.toSet())
    assertEquals(
      mapOf("yosuga-20261204-093005-1.jpg" to true, "other.jpg" to false),
      images.associate { it.displayName to it.isTwoSided },
    )
  }

  @Test
  fun backStaysHiddenWhenTheFrontIsGone() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)
    access.delete(saved[0].uri)

    val images = repository.withProgress((repository.list() as FolderListing.Listed).images)

    assertTrue(images.isEmpty())
  }

  @Test
  fun frontWithoutItsBackIsNotMarked() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)
    access.delete(saved[1].uri)

    val image = repository.withProgress((repository.list() as FolderListing.Listed).images).single()

    assertEquals(saved[0].uri, image.uri)
    assertFalse(image.isTwoSided)
  }

  @Test
  fun importBackCopiesTheBackFromTheFolder() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)
    val front = repository.import(saved[0].uri).sourceImage

    assertTrue(repository.importBack(front))

    val back = cards.backImage(front)!!
    assertEquals(hash(AWAITING), back.contentHash)
    assertArrayEquals(AWAITING, cards.file(back).readBytes())
  }

  @Test
  fun importBackOfAOneSidedCardDoesNothing() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT)
    val front = repository.import(saved[0].uri).sourceImage

    assertFalse(repository.importBack(front))
    assertNull(cards.backImage(front))
  }

  @Test
  fun importBackWithoutTheBackInTheFolderFallsBackToTheFront() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)
    val front = repository.import(saved[0].uri).sourceImage
    access.delete(saved[1].uri)

    assertFalse(repository.importBack(front))
    assertNull(cards.backImage(front))
  }

  @Test
  fun backImageFindsTheBackInTheFolderWithoutImportingIt() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW), fakePage(AWAITING)), TAKEN_AT)
    val front = repository.import(saved[0].uri).sourceImage

    assertEquals(saved[1].uri, repository.backImage(front)?.uri)
    assertNull(cards.backImage(front))
  }

  @Test
  fun backImageOfAOneSidedCardIsNull() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT)
    val front = repository.import(saved[0].uri).sourceImage

    assertNull(repository.backImage(front))
  }

  @Test
  fun addingABackLaterPairsItWithTheFrontAndHidesIt() = runTest {
    // ADR 0016: 片面の画像に、後から撮った裏を足す。
    repository.select(TREE)
    val front = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT).single()

    repository.addBack(front.uri, fakePage(AWAITING), TAKEN_AT.plusMinutes(5))

    assertEquals(hash(AWAITING), cards.backOf(hash(NEW)))
    assertEquals(
      listOf("yosuga-20261204-093005-1.jpg", "yosuga-20261204-093505-2.jpg"),
      access.documents.map { it.document.displayName },
    )
    val image = repository.withProgress((repository.list() as FolderListing.Listed).images).single()
    assertEquals(front.uri, image.uri)
    assertTrue(image.isTwoSided)
    val imported = repository.import(front.uri).sourceImage
    assertTrue(repository.importBack(imported))
  }

  @Test
  fun addingABackWithoutWritePermissionSavesNothing() = runTest {
    repository.select(TREE)
    val front = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT).single()
    access.writable.clear()

    assertThrows(FolderNotWritableException::class.java) {
      runBlocking { repository.addBack(front.uri, fakePage(AWAITING), TAKEN_AT) }
    }

    assertEquals(1, access.documents.size)
    assertNull(cards.backOf(hash(NEW)))
  }

  @Test
  fun addingTheSameImageAsTheBackIsRejected() = runTest {
    repository.select(TREE)
    val front = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT).single()

    assertThrows(IOException::class.java) { runBlocking { repository.addBack(front.uri, fakePage(NEW), TAKEN_AT.plusMinutes(5)) } }

    assertEquals(1, access.documents.size)
    assertNull(cards.backOf(hash(NEW)))
  }

  @Test
  fun deletingCompletelyRemovesTheFolderImagesAndEverythingSavedFromThem() = runTest {
    // ADR 0016: 両面の名刺を完全に消すと、フォルダの表と裏、保存した名刺、アプリ内の複製、組の記録が消える。
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(COMPLETED), fakePage(AWAITING)), TAKEN_AT)
    val front = repository.import(saved[0].uri).sourceImage
    repository.importBack(front)
    complete(COMPLETED)

    assertEquals(ImageDeletion.Deleted, repository.deleteCompletely(saved[0].uri))

    assertTrue(access.documents.isEmpty())
    assertTrue(cards.cards(front).isEmpty())
    assertNull(cards.analysis(front))
    assertNull(cards.sourceImage(front))
    assertNull(cards.sourceImage(hash(AWAITING)))
    assertNull(cards.backOf(front))
    assertTrue(imageDirectory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun deletingCompletelyAlsoRemovesTheFolderImagesOfCardsMergedIntoIt() = runTest {
    // ADR 0019: まとめた名刺を写真ごと消すと、まとめた側の写真もフォルダから消える。残ると未解析として出てしまう。
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(COMPLETED)), TAKEN_AT)
    repository.saveCapture(listOf(fakePage(AWAITING)), TAKEN_AT.plusMinutes(1))
    complete(COMPLETED)
    complete(AWAITING)
    val survivor = cards.cards(hash(COMPLETED)).single()
    cards.mergeCards(survivor, cards.cards(hash(AWAITING)).single().uid)

    assertEquals(ImageDeletion.Deleted, repository.deleteCompletely(saved[0].uri))

    assertTrue(access.documents.isEmpty())
    assertNull(cards.sourceImage(hash(AWAITING)))
    assertTrue(cards.savedCards().isEmpty())
  }

  @Test
  fun deletingCompletelyWorksForAnImageThatWasNeverImported() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(NEW)), TAKEN_AT)

    assertEquals(ImageDeletion.Deleted, repository.deleteCompletely(saved[0].uri))

    assertTrue(access.documents.isEmpty())
  }

  @Test
  fun deletingCompletelyWithoutWritePermissionDeletesNothing() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(COMPLETED)), TAKEN_AT)
    complete(COMPLETED)
    access.writable.clear()

    assertEquals(ImageDeletion.NotWritable, repository.deleteCompletely(saved[0].uri))

    assertEquals(1, access.documents.size)
    assertEquals(1, cards.cards(hash(COMPLETED)).size)
  }

  @Test
  fun deletingCompletelyKeepsTheCardsWhenTheFolderImageCannotBeDeleted() = runTest {
    // フォルダに画像が残っているのに、名刺だけが消えた状態を作らない。
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(COMPLETED)), TAKEN_AT)
    complete(COMPLETED)
    access.deleteFails = true

    assertEquals(ImageDeletion.Failed, repository.deleteCompletely(saved[0].uri))

    assertEquals(1, access.documents.size)
    assertEquals(1, cards.cards(hash(COMPLETED)).size)
  }

  @Test
  fun deletingCompletelyKeepsTheCardsWhileACopyOfTheSameImageRemains() = runTest {
    // 同じ内容の画像がフォルダに残るなら、名刺はその画像のものとして残す。
    access.documents += document("copy.jpg", lastModified = 1_000, bytes = COMPLETED)
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(COMPLETED)), TAKEN_AT)
    complete(COMPLETED)

    assertEquals(ImageDeletion.Deleted, repository.deleteCompletely(saved[0].uri))

    assertEquals(listOf("copy.jpg"), access.documents.map { it.document.displayName })
    assertEquals(1, cards.cards(hash(COMPLETED)).size)
  }

  @Test
  fun deletingASavedImageWhenTheFolderCannotBeListedDeletesNothing() = runTest {
    // フォルダを調べられないときは、元の画像が残っているかもしれない。名刺だけを消さない。
    repository.select(TREE)
    repository.saveCapture(listOf(fakePage(COMPLETED)), TAKEN_AT)
    complete(COMPLETED)
    access.folderExists = false

    assertEquals(ImageDeletion.Failed, repository.deleteCompletely(hash(COMPLETED)))

    assertEquals(1, cards.cards(hash(COMPLETED)).size)
    assertEquals(1, access.documents.size)
  }

  @Test
  fun deletingOneOfTwoCopiesOfATwoSidedFrontKeepsTheBack() = runTest {
    // 同じ内容の表がもう 1 枚あるなら、裏と名刺はその表のものとして残す。
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(COMPLETED), fakePage(AWAITING)), TAKEN_AT)
    access.documents += document("copy.jpg", lastModified = 1_000, bytes = COMPLETED)
    complete(COMPLETED)

    assertEquals(ImageDeletion.Deleted, repository.deleteCompletely(saved[0].uri))

    assertEquals(setOf("copy.jpg", "yosuga-20261204-093005-2.jpg"), access.documents.map { it.document.displayName }.toSet())
    assertEquals(1, cards.cards(hash(COMPLETED)).size)
    assertEquals(hash(AWAITING), cards.backOf(hash(COMPLETED)))
  }

  @Test
  fun deletingASavedImageWhoseOriginalIsGoneRemovesTheAppData() = runTest {
    repository.select(TREE)
    val saved = repository.saveCapture(listOf(fakePage(COMPLETED)), TAKEN_AT)
    complete(COMPLETED)
    access.delete(saved[0].uri)

    assertEquals(ImageDeletion.Deleted, repository.deleteCompletely(hash(COMPLETED)))

    assertTrue(cards.cards(hash(COMPLETED)).isEmpty())
    assertNull(cards.sourceImage(hash(COMPLETED)))
  }

  private companion object {
    const val DATABASE = "folder-repository-test.db"
    const val TREE = "content://provider/tree/cards"
    const val OTHER_TREE = "content://provider/tree/other"
    val TAKEN_AT: LocalDateTime = LocalDateTime.of(2026, 12, 4, 9, 30, 5)
    val NEW = ByteArray(1024) { (it * 7 % 253).toByte() }
    val AWAITING = ByteArray(1024) { (it * 11 % 251).toByte() }
    val COMPLETED = ByteArray(1024) { (it * 13 % 241).toByte() }

    fun hash(bytes: ByteArray): ContentHash =
      ContentHash(java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
  }
}
