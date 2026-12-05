package com.yutakobayashi.yosuga.ui.home

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.analysis.AnalysisMode
import com.yutakobayashi.yosuga.data.analysis.AnalysisQueue
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure
import com.yutakobayashi.yosuga.data.capture.FakeDocumentScanner
import com.yutakobayashi.yosuga.data.capture.fakePage
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.data.folder.FakeDocument
import com.yutakobayashi.yosuga.data.folder.FakeFolderAccess
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.InMemoryFolderStore
import com.yutakobayashi.yosuga.domain.ImageProgress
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HomeViewModelTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val main = UnconfinedTestDispatcher()
  private val io = Dispatchers.IO
  private val access = FakeFolderAccess()

  private lateinit var database: YosugaDatabase
  private lateinit var folders: FolderRepository
  private lateinit var viewModel: HomeViewModel

  @Before
  fun setUp() {
    Dispatchers.setMain(main)
    context.deleteDatabase(DATABASE)
    database = YosugaDatabase.build(context, DATABASE)
    val cards = CardRepository(
      database,
      SourceImageFiles(File(context.filesDir, "source-images")),
      SharedImageFiles(File(context.cacheDir, "exports/images")),
      io,
    )
    folders = FolderRepository(InMemoryFolderStore(), access, database, cards, io)
    viewModel = newViewModel(FakeDocumentScanner(available = true))
  }

  @After
  fun tearDown() {
    // 実スレッドで進む列挙が、テストの終了後に Main へ戻ってくることがある。その途中で resetMain すると
    // kotlinx-coroutines-test が IllegalStateException を投げるので、先に ViewModel の処理を止めて待つ。
    runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
    database.close()
    context.deleteDatabase(DATABASE)
    Dispatchers.resetMain()
  }

  @Test
  fun notSelectedBeforeChoosingFolder() = runBlocking {
    viewModel.refresh()

    assertEquals(FolderUiState.NotSelected, awaitFolder { it != FolderUiState.Loading })
  }

  @Test
  fun resumingRightAfterSelectionStillListsSelectedFolder() = runBlocking {
    // フォルダ選択画面から戻ると、選択結果のすぐ後に画面の再開で refresh が呼ばれる。
    access.documents += FakeDocument.of(TREE, "a.jpg", 1, ByteArray(16) { it.toByte() })

    viewModel.onFolderSelected(TREE)
    viewModel.refresh()

    val loaded = awaitFolder { it is FolderUiState.Loaded && it.images.all { image -> image.progress != null } }
      as FolderUiState.Loaded
    assertEquals(listOf("a.jpg" to ImageProgress.Unprocessed), loaded.images.map { it.displayName to it.progress })
    assertEquals(setOf(TREE), access.persisted)
  }

  @Test
  fun analyzingAllEnqueuesEveryUnprocessedImageAsARetry() = runBlocking {
    // 失敗した解析も、利用者がまとめて解析を頼んだときには送り直す。
    val queue = RecordingAnalysisQueue()
    replaceViewModel(FakeDocumentScanner(), isAnalysisReady = true, queue = queue)
    access.documents += FakeDocument.of(TREE, "a.jpg", 1, ByteArray(16) { it.toByte() })
    access.documents += FakeDocument.of(TREE, "b.jpg", 2, ByteArray(16) { (it + 1).toByte() })
    viewModel.onFolderSelected(TREE)
    awaitFolder { it is FolderUiState.Loaded && it.images.size == 2 && it.images.all { image -> image.progress != null } }

    viewModel.analyzeAllUnprocessed()

    assertEquals(setOf("$TREE/document/a.jpg", "$TREE/document/b.jpg"), queue.enqueued.toSet())
    assertEquals(listOf(AnalysisMode.Retry, AnalysisMode.Retry), queue.modes)

    viewModel.cancelWaitingAnalyses()

    assertEquals(1, queue.cancelled)
  }

  @Test
  fun analyzingAllDoesNothingWithoutAnalysisSettings() = runBlocking {
    val queue = RecordingAnalysisQueue()
    replaceViewModel(FakeDocumentScanner(), isAnalysisReady = false, queue = queue)
    access.documents += FakeDocument.of(TREE, "a.jpg", 1, ByteArray(16) { it.toByte() })
    viewModel.onFolderSelected(TREE)
    awaitFolder { it is FolderUiState.Loaded && it.images.all { image -> image.progress != null } }

    viewModel.analyzeAllUnprocessed()

    assertTrue(queue.enqueued.isEmpty())
  }

  @Test
  fun lostPermissionAsksToReselect() = runBlocking {
    viewModel.onFolderSelected(TREE)
    awaitFolder { it is FolderUiState.Loaded }
    access.persisted.clear()

    viewModel.refresh()

    assertEquals(FolderUiState.Unavailable, awaitFolder { it !is FolderUiState.Loaded })
  }

  @Test
  fun captureIsHiddenWhenScannerIsUnavailable() {
    assertTrue(viewModel.canCapture.value)

    replaceViewModel(FakeDocumentScanner(available = false))

    assertFalse(viewModel.canCapture.value)
  }

  @Test
  fun scannerFoundUnsupportedOnLaunchHidesCapture() = runBlocking {
    viewModel.onScannerUnavailable()

    assertFalse(viewModel.canCapture.value)
    assertEquals(CaptureUiState.ScannerUnavailable, viewModel.capture.value)
  }

  @Test
  fun scannerThatCouldNotOpenIsDistinctFromASaveFailure() = runBlocking {
    viewModel.onScanFailed()

    assertEquals(CaptureUiState.ScanFailed, viewModel.capture.value)
    assertTrue(viewModel.canCapture.value)
  }

  @Test
  fun captureWithoutFolderPicksFolderFirstThenScans() = runBlocking {
    viewModel.onCaptureRequested()
    assertEquals(CaptureUiState.PickFolder, awaitCapture { it != CaptureUiState.Waiting })
    viewModel.onCaptureLaunched()

    viewModel.onFolderSelected(TREE)

    assertEquals(CaptureUiState.Scan, awaitCapture { it != CaptureUiState.Waiting })
    assertTrue(TREE in access.writable)
  }

  @Test
  fun cancellingFolderPickAbandonsCapture() = runBlocking {
    viewModel.onCaptureRequested()
    awaitCapture { it == CaptureUiState.PickFolder }
    viewModel.onCaptureLaunched()

    viewModel.onFolderPickCancelled()

    assertEquals(CaptureUiState.Idle, viewModel.capture.value)
  }

  @Test
  fun readOnlyFolderGuidesToReselectFolder() = runBlocking {
    access.grantsWrite = false
    viewModel.onFolderSelected(TREE)
    awaitFolder { it is FolderUiState.Loaded }

    viewModel.onCaptureRequested()
    assertEquals(CaptureUiState.WriteNotPermitted, awaitCapture { it != CaptureUiState.Waiting })

    // 選び直しで書き込みも許可されれば、そのまま撮影へ進む。
    viewModel.onRepickFolderForCapture()
    assertEquals(CaptureUiState.PickFolder, viewModel.capture.value)
    viewModel.onCaptureLaunched()
    access.grantsWrite = true
    viewModel.onFolderSelected(TREE)

    assertEquals(CaptureUiState.Scan, awaitCapture { it != CaptureUiState.Waiting })
  }

  @Test
  fun scanningOnePageSavesFrontAndOpensIt() = runBlocking {
    selectWritableFolder()

    viewModel.onScanned(listOf(fakePage(FRONT)))

    val saved = awaitCapture { it is CaptureUiState.Saved } as CaptureUiState.Saved
    assertEquals("yosuga-20261204-093005-1.jpg", saved.image.displayName)
    val loaded = awaitFolder { it is FolderUiState.Loaded && it.images.isNotEmpty() } as FolderUiState.Loaded
    assertEquals(listOf("yosuga-20261204-093005-1.jpg"), loaded.images.map { it.displayName })
  }

  @Test
  fun scanningTwoPagesSavesBothAndOpensFront() = runBlocking {
    selectWritableFolder()

    viewModel.onScanned(listOf(fakePage(FRONT), fakePage(BACK)))

    val saved = awaitCapture { it is CaptureUiState.Saved } as CaptureUiState.Saved
    assertEquals("yosuga-20261204-093005-1.jpg", saved.image.displayName)
    assertEquals(
      listOf("yosuga-20261204-093005-1.jpg", "yosuga-20261204-093005-2.jpg"),
      access.documents.map { it.document.displayName },
    )
    // ADR 0014: 一覧には表だけを「両面」として出し、裏は出さない。
    val loaded = awaitFolder { it is FolderUiState.Loaded && it.images.any { image -> image.isTwoSided } } as FolderUiState.Loaded
    assertEquals(listOf(saved.image.uri), loaded.images.map { it.uri })
  }

  @Test
  fun scanningWithAnalysisReadyQueuesTheFrontAndScansAgain() = runBlocking {
    // ADR 0015: 解析できるなら、撮った表を解析の列に入れ、完了を待たずに次の名刺を撮る。
    val queue = RecordingAnalysisQueue()
    replaceViewModel(FakeDocumentScanner(), isAnalysisReady = true, queue = queue)
    selectWritableFolder()

    viewModel.onScanned(listOf(fakePage(FRONT), fakePage(BACK)))

    assertEquals(CaptureUiState.Scan, awaitCapture { it != CaptureUiState.Saving })
    val front = access.documents.first { it.document.displayName == "yosuga-20261204-093005-1.jpg" }.document
    assertEquals(listOf(front.uri), queue.enqueued)
    // 列にある間は、一覧で「解析中」と分かる。
    val loaded =
      awaitFolder { it is FolderUiState.Loaded && it.images.any { image -> image.progress == ImageProgress.Analyzing } }
        as FolderUiState.Loaded
    assertEquals(listOf(front.uri), loaded.images.map { it.uri })

    // 列が進んだら、一覧を求め直して「解析中」を外す。
    queue.pending.value = emptySet()
    awaitFolder { it is FolderUiState.Loaded && it.images.single().progress == ImageProgress.Unprocessed }
    Unit
  }

  @Test
  fun closingScannerWithoutPagesSavesNothing() = runBlocking {
    selectWritableFolder()

    viewModel.onScanned(emptyList())

    assertEquals(CaptureUiState.Idle, viewModel.capture.value)
    assertTrue(access.documents.isEmpty())
  }

  @Test
  fun losingWritePermissionBeforeSavingGuidesToReselect() = runBlocking {
    selectWritableFolder()
    access.writable.clear()

    viewModel.onScanned(listOf(fakePage(FRONT)))

    assertEquals(CaptureUiState.WriteNotPermitted, awaitCapture { it != CaptureUiState.Saving })
    assertTrue(access.documents.isEmpty())
  }

  private suspend fun selectWritableFolder() {
    viewModel.onCaptureRequested()
    awaitCapture { it == CaptureUiState.PickFolder }
    viewModel.onCaptureLaunched()
    viewModel.onFolderSelected(TREE)
    awaitCapture { it == CaptureUiState.Scan }
    viewModel.onCaptureLaunched()
  }

  private fun newViewModel(
    scanner: FakeDocumentScanner,
    isAnalysisReady: Boolean = false,
    queue: AnalysisQueue = AnalysisQueue.None,
  ) = HomeViewModel(MutableStateFlow(isAnalysisReady), folders, scanner, queue, now = { TAKEN_AT })

  private fun replaceViewModel(
    scanner: FakeDocumentScanner,
    isAnalysisReady: Boolean = false,
    queue: AnalysisQueue = AnalysisQueue.None,
  ) {
    runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
    viewModel = newViewModel(scanner, isAnalysisReady, queue)
  }

  /** 列に入れた画像を記録し、解析はしない。[pending] を変えて、列が進んだことにする。 */
  private class RecordingAnalysisQueue : AnalysisQueue {
    val enqueued = mutableListOf<String>()
    val modes = mutableListOf<AnalysisMode>()
    var cancelled = 0
    override val pending = MutableStateFlow(emptySet<String>())
    override val failures = MutableStateFlow(emptyMap<String, QueuedAnalysisFailure>())

    override fun enqueue(documentUri: String, mode: AnalysisMode) {
      enqueued += documentUri
      modes += mode
      pending.value = pending.value + documentUri
    }

    override fun cancelWaiting() {
      cancelled++
    }
  }

  private suspend fun awaitCapture(predicate: (CaptureUiState) -> Boolean): CaptureUiState =
    withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.capture.first(predicate) } }

  /** 実スレッドで進む保存と列挙を、実時間で待つ。 */
  private suspend fun awaitFolder(predicate: (FolderUiState) -> Boolean): FolderUiState =
    withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.folder.first(predicate) } }

  private companion object {
    const val DATABASE = "home-view-model-test.db"
    const val TREE = "content://provider/tree/cards"
    val TAKEN_AT: LocalDateTime = LocalDateTime.of(2026, 12, 4, 9, 30, 5)
    val FRONT = ByteArray(64) { it.toByte() }
    val BACK = ByteArray(64) { (it * 3).toByte() }
  }
}
