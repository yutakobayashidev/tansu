package com.yutakobayashi.yosuga.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yutakobayashi.yosuga.data.analysis.AnalysisMode
import com.yutakobayashi.yosuga.data.analysis.AnalysisQueue
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure
import com.yutakobayashi.yosuga.data.capture.CapturedPage
import com.yutakobayashi.yosuga.data.capture.DocumentScanner
import com.yutakobayashi.yosuga.data.folder.CaptureFolder
import com.yutakobayashi.yosuga.data.folder.FolderListing
import com.yutakobayashi.yosuga.data.folder.FolderNotWritableException
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.ImageProgress
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** ホーム画面に出すフォルダの状態。 */
sealed interface FolderUiState {
  /** 初回の列挙中。 */
  data object Loading : FolderUiState

  data object NotSelected : FolderUiState

  /** フォルダが消えたか権限を失った。選び直しを促す。 */
  data object Unavailable : FolderUiState

  /** [images] は更新日時の新しい順。 */
  data class Loaded(val name: String, val images: List<FolderImage>) : FolderUiState
}

/**
 * 撮影の進み具合（ADR 0014）。
 *
 * [PickFolder]・[Scan]・[Saved] は画面に一度だけ実行してほしい操作で、画面は実行したら
 * [HomeViewModel.onCaptureLaunched] か [HomeViewModel.onCaptureHandled] を呼ぶ。
 */
sealed interface CaptureUiState {
  data object Idle : CaptureUiState

  /** 保存先が無いので、先にフォルダを選ばせる。選び終えたら撮影へ進む。 */
  data object PickFolder : CaptureUiState

  /** スキャナの撮影画面を開く。 */
  data object Scan : CaptureUiState

  /** フォルダ選択かスキャナの結果を待っている。 */
  data object Waiting : CaptureUiState

  /** フォルダの読み取りしか許可されていない。選び直しを案内する。 */
  data object WriteNotPermitted : CaptureUiState

  data object Saving : CaptureUiState

  /** 保存した。[image]（2 ページなら表）を開く。 */
  data class Saved(val image: FolderImage) : CaptureUiState

  /** この端末ではスキャナを使えなかった。 */
  data object ScannerUnavailable : CaptureUiState

  /** スキャナを開けなかったか、撮った画像を保存できなかった。 */
  data object Failed : CaptureUiState

  /** スキャナを開けなかった（モジュールを取得できないなど）。画像はまだ撮っていない。 */
  data object ScanFailed : CaptureUiState
}

class HomeViewModel(
  /** 選んだ認証方式が解析に使える状態か。`AuthMethodSelection.isReady` を渡す。 */
  private val isAnalysisReady: StateFlow<Boolean>,
  private val folders: FolderRepository,
  scanner: DocumentScanner,
  /** 連続撮影で、撮った名刺を画面とは別に解析する列（ADR 0015）。 */
  private val analysisQueue: AnalysisQueue = AnalysisQueue.None,
  private val now: () -> LocalDateTime = LocalDateTime::now,
) : ViewModel() {
  /** 選んだ認証方式が解析に使える状態か。使えなければ設定へ誘導する（AC13）。 */
  val isSettingsComplete: StateFlow<Boolean> = isAnalysisReady

  private val _folder = MutableStateFlow<FolderUiState>(FolderUiState.Loading)
  val folder: StateFlow<FolderUiState> = _folder.asStateFlow()

  /** フォルダ選択画面の初期位置に渡す、選択中のフォルダ。 */
  val selectedFolder: StateFlow<String?> = folders.selected

  private val _canCapture = MutableStateFlow(scanner.isAvailable())

  /** 「撮影」を出すか。スキャナを使えない端末では出さない。 */
  val canCapture: StateFlow<Boolean> = _canCapture.asStateFlow()

  /** 連続撮影（ADR 0015）などで、解析を待っているか解析中の名刺の枚数。 */
  val analyzingCount: StateFlow<Int> =
    analysisQueue.pending.map { it.size }.stateIn(viewModelScope, SharingStarted.Eagerly, analysisQueue.pending.value.size)

  /** 列が、待っている画像を残して止まった理由。次に解析を始めると消える。 */
  val halted: StateFlow<QueuedAnalysisFailure?> = analysisQueue.halted

  private val _capture = MutableStateFlow<CaptureUiState>(CaptureUiState.Idle)
  val capture: StateFlow<CaptureUiState> = _capture.asStateFlow()

  private var loading: Job? = null
  private var selecting: Job? = null

  /** 前回の一覧で隠した、両面の名刺の裏の document URI（ADR 0014）。 */
  private var hiddenBacks = emptySet<String>()

  /** フォルダを選び終えたら撮影へ進むか。 */
  private var captureAfterPick = false

  init {
    // 解析の列が進むたびに、一覧の「解析中」と、終わった名刺の進み具合を反映する。
    viewModelScope.launch { analysisQueue.pending.drop(1).collect { refresh() } }
  }

  /** フォルダを列挙し直す。画面に戻るたびに呼び、フォルダ側の変更と解析の進み具合を反映する。 */
  fun refresh() {
    loading?.cancel()
    val pending = selecting
    loading =
      viewModelScope.launch {
        // 選択の保存を待つ。フォルダ選択画面から戻ると、選択結果の直後に画面の再開で呼ばれるため。
        pending?.join()
        load()
      }
  }

  /** フォルダ選択画面で選ばれた tree URI を保存して列挙する。 */
  fun onFolderSelected(treeUri: String) {
    val previous = selecting
    // 保存は refresh で取り消さない。途中で止めると、権限だけ取って保存しない状態が残る。
    selecting =
      viewModelScope.launch {
        previous?.join()
        try {
          folders.select(treeUri)
        } catch (_: SecurityException) {
          // provider が永続化できる権限を渡さなかった。選び直してもらう。
        }
      }
    _folder.value = FolderUiState.Loading
    refresh()
    if (captureAfterPick) {
      captureAfterPick = false
      val selected = selecting
      viewModelScope.launch {
        selected?.join()
        proceedToScan(pickIfMissing = false)
      }
    }
  }

  /** フォルダ選択画面で何も選ばずに戻った。 */
  fun onFolderPickCancelled() {
    if (captureAfterPick) {
      captureAfterPick = false
      _capture.value = CaptureUiState.Idle
    }
  }

  /**
   * 一覧で未処理の画像を、すべて解析の列に入れる。まだ解析していない画像と、失敗した解析の両方を含む。
   *
   * 利用者が枚数を確かめて押したときにだけ呼ぶ。失敗した解析を送り直すのも、この操作のときだけである。
   */
  fun analyzeAllUnprocessed() {
    if (!isAnalysisReady.value) return
    val loaded = _folder.value as? FolderUiState.Loaded ?: return
    loaded.images
      .filter { it.progress == ImageProgress.Unprocessed }
      .forEach { analysisQueue.enqueue(it.uri, AnalysisMode.Retry) }
  }

  /** 解析を待っている画像を列から外す。解析中の 1 枚は最後まで進む。 */
  fun cancelWaitingAnalyses() {
    analysisQueue.cancelWaiting()
  }

  /** 「撮影」を押した。保存先を確かめてからスキャナを開く。 */
  fun onCaptureRequested() {
    if (_capture.value != CaptureUiState.Idle) return
    // 保存先を確かめ終えるまでに、もう一度押されても二重に進めない。
    _capture.value = CaptureUiState.Waiting
    viewModelScope.launch { proceedToScan(pickIfMissing = true) }
  }

  /** 書き込みを許可したフォルダを選び直してから撮影する。 */
  fun onRepickFolderForCapture() {
    captureAfterPick = true
    _capture.value = CaptureUiState.PickFolder
  }

  /** 画面が [CaptureUiState.PickFolder] か [CaptureUiState.Scan] の操作を始めた。 */
  fun onCaptureLaunched() {
    _capture.value = CaptureUiState.Waiting
  }

  /** 画面が案内を閉じたか、[CaptureUiState.Saved] の画像を開いた。 */
  fun onCaptureHandled() {
    captureAfterPick = false
    _capture.value = CaptureUiState.Idle
  }

  /** スキャナを開こうとしたら、この端末では使えなかった。以後「撮影」を出さない。 */
  fun onScannerUnavailable() {
    _canCapture.value = false
    _capture.value = CaptureUiState.ScannerUnavailable
  }

  /** スキャナを開けなかった。 */
  fun onScanFailed() {
    _capture.value = CaptureUiState.ScanFailed
  }

  /**
   * スキャナから戻った。撮った [pages] をフォルダに保存し、一覧を更新する。
   *
   * ページが無ければ（撮らずに閉じた）何もしない。ページ数は 1（片面）でも 2（表と裏）でもよい。
   */
  fun onScanned(pages: List<CapturedPage>) {
    if (pages.isEmpty()) {
      _capture.value = CaptureUiState.Idle
      return
    }
    _capture.value = CaptureUiState.Saving
    viewModelScope.launch {
      _capture.value =
        try {
          val saved = folders.saveCapture(pages, now())
          // 撮ったばかりの裏も、一覧を求め直すまでの間に出さない。
          hiddenBacks = hiddenBacks + saved.drop(1).map { it.uri }
          val front = saved.first()
          if (isAnalysisReady.value) {
            // 連続撮影（ADR 0015）。解析は列に任せ、終わるのを待たずに次の名刺を撮る。
            analysisQueue.enqueue(front.uri)
            CaptureUiState.Scan
          } else {
            // 解析できないので、レビュー画面で設定を案内する。
            CaptureUiState.Saved(FolderImage(front.uri, front.displayName, front.lastModified, front.size))
          }
        } catch (_: FolderNotWritableException) {
          CaptureUiState.WriteNotPermitted
        } catch (_: IOException) {
          CaptureUiState.Failed
        }
      refresh()
    }
  }

  private suspend fun proceedToScan(pickIfMissing: Boolean) {
    _capture.value =
      when (folders.captureFolder()) {
        CaptureFolder.Writable -> CaptureUiState.Scan
        CaptureFolder.ReadOnly -> CaptureUiState.WriteNotPermitted
        CaptureFolder.NotSelected,
        CaptureFolder.Unavailable ->
          if (pickIfMissing) {
            captureAfterPick = true
            CaptureUiState.PickFolder
          } else {
            // 選んだはずのフォルダを使えなかった（provider が権限を永続化させなかったなど）。
            CaptureUiState.WriteNotPermitted
          }
      }
  }

  private suspend fun load() {
    when (val listing = folders.list()) {
      FolderListing.NotSelected -> _folder.value = FolderUiState.NotSelected
      is FolderListing.Unavailable -> _folder.value = FolderUiState.Unavailable
      is FolderListing.Listed -> {
        // 前回の進み具合と両面の印を引き継ぎ、ハッシュを求め終えるまでバッジが消えないようにする。
        // 前回隠した裏も、ハッシュを求め終えるまで隠したままにする。
        val previous = (_folder.value as? FolderUiState.Loaded)?.images.orEmpty().associateBy { it.uri }
        val listed =
          listing.images.filterNot { it.uri in hiddenBacks }.map { image ->
            val known = previous[image.uri]
            if (known != null && known.lastModified == image.lastModified && known.size == image.size) {
              image.copy(progress = known.progress, isTwoSided = known.isTwoSided)
            } else {
              image
            }
          }
        _folder.value = FolderUiState.Loaded(listing.name, listed)
        val analyzing = analysisQueue.pending.value
        val withProgress =
          folders.withProgress(listing.images).map {
            if (it.uri in analyzing) it.copy(progress = ImageProgress.Analyzing) else it
          }
        val shown = withProgress.mapTo(HashSet()) { it.uri }
        hiddenBacks = listing.images.map { it.uri }.filterNot { it in shown }.toSet()
        _folder.value = FolderUiState.Loaded(listing.name, withProgress)
      }
    }
  }
}
