package com.yutakobayashi.yosuga.ui.detail

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.analysis.AnalysisMode
import com.yutakobayashi.yosuga.data.analysis.AnalysisQueue
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.pngBytes
import com.yutakobayashi.yosuga.data.capture.fakePage
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.data.folder.FakeDocument
import com.yutakobayashi.yosuga.data.folder.FakeFolderAccess
import com.yutakobayashi.yosuga.data.folder.FolderListing
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.ImageDeletion
import com.yutakobayashi.yosuga.data.folder.InMemoryFolderStore
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.ui.common.BackAdditionFailure
import java.io.File
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * 画像詳細の流れを、実際の DB と、フォルダの原本を模した [FakeFolderAccess] で確かめる。
 *
 * 原本が残るかは、フォルダの一覧とバイト列が削除の前後で変わらないことで確かめる。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageDetailViewModelTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val sharedDirectory = File(context.cacheDir, "exports/images")
  private val access = FakeFolderAccess()
  private val store = InMemoryFolderStore()

  private lateinit var database: YosugaDatabase
  private lateinit var cards: CardRepository
  private lateinit var folders: FolderRepository

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    sharedDirectory.deleteRecursively()
    database = YosugaDatabase.build(context, DATABASE)
    cards = CardRepository(
      database,
      SourceImageFiles(imageDirectory),
      SharedImageFiles(sharedDirectory),
      Dispatchers.IO,
    )
    folders = FolderRepository(store, access, database, cards, Dispatchers.IO)
    access.documents += FakeDocument.of(TREE, NAME, 1, IMAGE)
    runBlocking { folders.select(TREE) }
  }

  private val viewModels = mutableListOf<ImageDetailViewModel>()

  @After
  fun tearDown() {
    // 動いている処理を止めてから DB を閉じる。閉じた DB に触れた例外が、ほかのテストに漏れないようにする。
    runBlocking { viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    sharedDirectory.deleteRecursively()
    Dispatchers.resetMain()
  }

  @Test
  fun showsSavedCardsAndTheCopyInOrder() = runBlocking {
    val hash = saveFromFolder("山田 太郎", "佐藤 花子")

    val state = viewModel(hash).awaitLoaded()

    assertEquals(listOf("山田 太郎", "佐藤 花子"), state.cards.map { it.fn.value })
    assertEquals(imageDirectory, state.file.parentFile)
    assertArrayEquals(IMAGE, state.file.readBytes())
  }

  /** ADR 0014: 両面の名刺は、表と裏の両方の複製を出す。 */
  @Test
  fun twoSidedCardShowsTheCopiesOfTheFrontAndTheBack() = runBlocking {
    access.documents.clear()
    val saved = folders.saveCapture(listOf(fakePage(IMAGE), fakePage(BACK)), java.time.LocalDateTime.of(2026, 12, 4, 12, 0))
    val hash = folders.import(saved[0].uri).sourceImage
    assertTrue(folders.importBack(hash))
    cards.startAnalysis(hash)
    val candidate = Candidate.fromRaw(hash, fn = "山田 太郎")
    cards.recordReadResult(hash, listOf(candidate))
    cards.completeReview(hash, listOf((candidate.confirm() as ConfirmationResult.Confirmed).card))

    val state = viewModel(hash).awaitLoaded()

    assertArrayEquals(IMAGE, state.file.readBytes())
    assertArrayEquals(BACK, state.backFile!!.readBytes())
  }

  @Test
  fun oneSidedImageHasNoBack() = runBlocking {
    val hash = saveFromFolder("山田 太郎")

    assertNull(viewModel(hash).awaitLoaded().backFile)
  }

  @Test
  fun opensTheCopyAfterTheOriginalIsRemovedFromTheFolder() = runBlocking {
    // AC21
    val hash = saveFromFolder("山田 太郎")
    access.documents.clear()
    assertTrue((folders.list() as FolderListing.Listed).images.isEmpty())

    val state = viewModel(hash).awaitLoaded()

    assertEquals(listOf("山田 太郎"), state.cards.map { it.fn.value })
    assertArrayEquals(IMAGE, state.file.readBytes())
  }

  @Test
  fun deletingOneOfTwoCardsKeepsTheCopyAndTheOriginal() = runBlocking {
    val hash = saveFromFolder("山田 太郎", "佐藤 花子")
    val viewModel = viewModel(hash)
    val before = viewModel.awaitLoaded()

    viewModel.delete(before.cards[0].uid)
    val after = viewModel.await { it is ImageDetailUiState.Loaded && it.cards.size == 1 } as ImageDetailUiState.Loaded

    assertEquals(listOf("佐藤 花子"), after.cards.map { it.fn.value })
    assertTrue(after.file.exists())
    assertOriginalIsKept()
  }

  @Test
  fun deletingTheLastCardDeletesTheCopyButKeepsTheOriginal() = runBlocking {
    // AC26
    val hash = saveFromFolder("山田 太郎")
    val viewModel = viewModel(hash)
    val loaded = viewModel.awaitLoaded()

    viewModel.delete(loaded.cards[0].uid)
    viewModel.await { it == ImageDetailUiState.Discarded }

    assertTrue(cards.cards(hash).isEmpty())
    assertNull(cards.sourceImage(hash))
    assertNull(cards.analysis(hash))
    assertFalse(loaded.file.exists())
    assertOriginalIsKept()
  }

  @Test
  fun anImageWithoutSavedCardsIsMissing() = runBlocking {
    val state = viewModel(ContentHash("f".repeat(64))).await { it != ImageDetailUiState.Loading }

    assertEquals(ImageDetailUiState.Missing, state)
  }

  @Test
  fun sharingWritesAnExtensionedCopyAndLeavesTheCopyUntouched() = runBlocking {
    val hash = saveFromFolder("山田 太郎")
    val viewModel = viewModel(hash)
    val loaded = viewModel.awaitLoaded()

    viewModel.share()
    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }

    val shared = (event as ImageDetailEvent.Share).image
    assertEquals("image/png", shared.mimeType)
    assertEquals("${hash.value}.png", shared.file.name)
    assertEquals(sharedDirectory, shared.file.parentFile)
    assertArrayEquals(IMAGE, shared.file.readBytes())
    assertArrayEquals(IMAGE, loaded.file.readBytes())
  }

  @Test
  fun deletingTheLastCardAfterSharingLeavesNoSharedCopy() = runBlocking {
    // AC26・ADR 0005: 共有用に作った写しも、複製と一緒に消える。
    val hash = saveFromFolder("山田 太郎")
    val viewModel = viewModel(hash)
    val loaded = viewModel.awaitLoaded()
    viewModel.share()
    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }
    assertTrue((event as ImageDetailEvent.Share).image.file.exists())

    viewModel.delete(loaded.cards[0].uid)
    viewModel.await { it == ImageDetailUiState.Discarded }

    assertTrue(sharedDirectory.listFiles().orEmpty().isEmpty())
    assertFalse(loaded.file.exists())
    assertOriginalIsKept()
  }

  @Test
  fun aFailedDeletionIsReportedAndTheListIsReloaded() = runBlocking {
    val hash = saveFromFolder("山田 太郎", "佐藤 花子")
    val viewModel = viewModel(hash)
    val loaded = viewModel.awaitLoaded()
    // 別の経路で先に消され、この画面の削除は失敗する。
    cards.deleteCard(hash, loaded.cards[0].uid)

    viewModel.delete(loaded.cards[0].uid)
    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }
    val after =
      viewModel.await { it is ImageDetailUiState.Loaded && !it.isDeleting && it.cards.size == 1 }
        as ImageDetailUiState.Loaded

    assertEquals(ImageDetailEvent.DeleteFailed, event)
    assertEquals(listOf("佐藤 花子"), after.cards.map { it.fn.value })
  }

  /** フォルダの画像を取り込み、[names] の候補をすべて確定して保存する。 */
  private suspend fun saveFromFolder(vararg names: String): ContentHash {
    val hash = folders.import(DOCUMENT).sourceImage
    cards.startAnalysis(hash)
    val candidates = names.map { Candidate.fromRaw(hash, fn = it) }
    cards.recordReadResult(hash, candidates)
    cards.completeReview(hash, candidates.map { (it.confirm() as ConfirmationResult.Confirmed).card })
    return hash
  }

  private suspend fun assertOriginalIsKept() {
    val listed = folders.list() as FolderListing.Listed
    assertEquals(listOf(DOCUMENT), listed.images.map { it.uri })
    assertArrayEquals(IMAGE, access.open(DOCUMENT).use { it.readBytes() })
  }

  private fun viewModel(hash: ContentHash) =
    ImageDetailViewModel(hash, cards, folders, queue, now = { TAKEN_AT }).also { viewModels += it }

  /** 列に入れた画像と、どの状態から解析するかを記録する。解析はしない。 */
  private val queue =
    object : AnalysisQueue {
      val enqueued = mutableListOf<Pair<String, AnalysisMode>>()
      override val pending = MutableStateFlow(emptySet<String>())
      override val failures = MutableStateFlow(emptyMap<String, QueuedAnalysisFailure>())

      override fun enqueue(documentUri: String, mode: AnalysisMode) {
        enqueued += documentUri to mode
      }
    }

  @Test
  fun addingABackSavesItAndAsksForAnotherAnalysisKeepingTheCards() = runBlocking {
    // ADR 0016: 保存済みの名刺画像に裏を足すと、解析し直しを列に入れ、解析画面へ移る。名刺は残る。
    val hash = saveFromFolder("山田 太郎")
    val viewModel = viewModel(hash).also { it.awaitLoaded() }

    viewModel.addBack(fakePage(BACK))

    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }
    assertEquals(DOCUMENT, (event as ImageDetailEvent.Reanalyzing).image.uri)
    assertEquals(listOf(DOCUMENT to AnalysisMode.Again), queue.enqueued)
    assertEquals(2, access.documents.size)
    assertNotNull(cards.backOf(hash))
    assertEquals(1, cards.cards(hash).size)
  }

  @Test
  fun backThatWasAddedButNotAnalyzedCanBeAnalyzedWithoutScanningAgain() = runBlocking {
    // 裏を足したあと、解析し直しを入れる前にアプリが終わった状態。撮り直さずに解析し直せる。
    val hash = saveFromFolder("山田 太郎")
    folders.addBack(DOCUMENT, fakePage(BACK), TAKEN_AT)
    val viewModel = viewModel(hash)
    assertTrue(viewModel.awaitLoaded().hasUnanalyzedBack)

    viewModel.addBack(fakePage(IMAGE))
    assertTrue(queue.enqueued.isEmpty())
    viewModel.analyzeAgain()

    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }
    assertEquals(DOCUMENT, (event as ImageDetailEvent.Reanalyzing).image.uri)
    assertEquals(listOf(DOCUMENT to AnalysisMode.Again), queue.enqueued)
    assertEquals(2, access.documents.size)
  }

  @Test
  fun reanalysisThatFailedCanBeStartedAgain() = runBlocking {
    // 解析し直しが失敗しても、名刺は残る。画像詳細から、もう一度解析し直せる。
    val hash = saveFromFolder("山田 太郎")
    cards.startAnalysis(hash, again = true)
    cards.recordFailure(hash)
    val viewModel = viewModel(hash)
    val loaded = viewModel.awaitLoaded()
    assertTrue(loaded.reanalysisFailed)
    assertEquals(1, loaded.cards.size)

    viewModel.analyzeAgain()

    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }
    assertEquals(DOCUMENT, (event as ImageDetailEvent.Reanalyzing).image.uri)
    assertEquals(listOf(DOCUMENT to AnalysisMode.Again), queue.enqueued)
  }

  @Test
  fun addingABackWhenTheOriginalIsGoneReportsWhy() = runBlocking {
    val hash = saveFromFolder("山田 太郎")
    access.delete(DOCUMENT)
    val viewModel = viewModel(hash).also { it.awaitLoaded() }

    viewModel.addBack(fakePage(BACK))

    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }
    assertEquals(ImageDetailEvent.AddBackFailed(BackAdditionFailure.OriginalMissing), event)
    assertTrue(queue.enqueued.isEmpty())
  }

  @Test
  fun deletingCompletelyRemovesTheCardsAndTheOriginal() = runBlocking {
    // ADR 0016: 「写真ごと削除」は、保存した名刺と、フォルダの元の画像も消す。
    val hash = saveFromFolder("山田 太郎", "佐藤 花子")
    val viewModel = viewModel(hash).also { it.awaitLoaded() }

    viewModel.deleteCompletely()

    assertEquals(ImageDetailUiState.Deleted, viewModel.await { it == ImageDetailUiState.Deleted })
    assertTrue(cards.cards(hash).isEmpty())
    assertNull(cards.sourceImage(hash))
    assertTrue(access.documents.isEmpty())
  }

  @Test
  fun deletingCompletelyWithoutWritePermissionKeepsEverythingAndReportsWhy() = runBlocking {
    val hash = saveFromFolder("山田 太郎")
    access.writable.clear()
    val viewModel = viewModel(hash).also { it.awaitLoaded() }

    viewModel.deleteCompletely()

    val event = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.events.first() } }
    assertEquals(ImageDetailEvent.DeleteCompletelyFailed(ImageDeletion.NotWritable), event)
    assertEquals(1, viewModel.awaitLoaded().cards.size)
    assertOriginalIsKept()
  }

  private suspend fun ImageDetailViewModel.awaitLoaded(): ImageDetailUiState.Loaded =
    await { it is ImageDetailUiState.Loaded } as ImageDetailUiState.Loaded

  /** 実スレッドで進む DB を、実時間で待つ。 */
  private suspend fun ImageDetailViewModel.await(predicate: (ImageDetailUiState) -> Boolean): ImageDetailUiState =
    withContext(Dispatchers.Default) { withTimeout(5_000) { state.first(predicate) } }

  private companion object {
    const val DATABASE = "image-detail-view-model-test.db"
    const val TREE = "content://provider/tree/cards"
    const val NAME = "card.png"
    const val DOCUMENT = "$TREE/document/$NAME"
    val IMAGE = pngBytes(40, 25)
    val BACK = pngBytes(41, 25)
    val TAKEN_AT: LocalDateTime = LocalDateTime.of(2026, 12, 4, 9, 30, 5)
  }
}
