package dev.yutakobayashi.tansu.ui.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.analysis.AnalysisQueue
import dev.yutakobayashi.tansu.data.analysis.AnalysisRunResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisRunner
import dev.yutakobayashi.tansu.data.card.CardRepository
import dev.yutakobayashi.tansu.data.folder.FolderRepository
import dev.yutakobayashi.tansu.domain.Analysis
import dev.yutakobayashi.tansu.domain.AnalysisStatus
import dev.yutakobayashi.tansu.domain.ContentHash
import dev.yutakobayashi.tansu.domain.FolderImage
import dev.yutakobayashi.tansu.domain.ReadResultReview
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** レビュー画面の状態。画像は固定し、解析の進み具合に応じて下半分だけが変わる。 */
sealed interface ReviewUiState {
  /** 画像の内容ハッシュを求め、保存済みの解析を読んでいる。 */
  data object Loading : ReviewUiState

  /** フォルダの画像を読めない。 */
  data object Unavailable : ReviewUiState

  /**
   * 解析の前、または失敗の後。解析ボタンを出す。
   *
   * @property failure 直前の解析が失敗した理由。保存済みの `失敗` を読んだときは理由が分からないので
   *   [AnalysisFailure] を持たない [Failure.Unknown] になる。
   */
  data class NotAnalyzed(val failure: Failure? = null) : ReviewUiState

  data object Analyzing : ReviewUiState

  /** 読み取り結果のレビュー中。候補が 0 件なら該当なし。 */
  data class Reviewing(val review: ReadResultReview, val isSaving: Boolean = false) : ReviewUiState

  /** レビューを終えた。画面を閉じる。 */
  data object Done : ReviewUiState

  /** 既にレビューを終えた画像。保存済みの名刺の操作は、[sourceImage] の画像詳細で扱う。 */
  data class AlreadyCompleted(val sourceImage: ContentHash) : ReviewUiState
}

/** 解析が失敗した理由。画面の文言を選ぶのに使う。 */
sealed interface Failure {
  data class Analysis(val reason: AnalysisFailure) : Failure

  /** 設定が未完了か、保存した API キーを復号できなかった。 */
  data object NotConfigured : Failure

  data object Unknown : Failure
}

/**
 * フォルダの画像 1 枚を解析し、読み取り結果をレビューして保存する。
 *
 * 画像を開いただけでは取り込みも HTTP リクエストもしない。利用者が解析ボタンを押したときに初めて
 * 取り込み、解析を 1 回だけ実行する（AC2）。両面の名刺の表なら、裏も取り込んで 2 枚を 1 回で送る（ADR 0014）。
 * 保存は既定で確定できる候補すべてを対象にする（AC15）。
 */
class ReviewViewModel(
  private val documentUri: String,
  /** 選んだ認証方式が解析に使える状態か。`AuthMethodSelection.isReady` を渡す。 */
  private val isAnalysisReady: StateFlow<Boolean>,
  private val folders: FolderRepository,
  private val cards: CardRepository,
  private val runner: AnalysisRunner,
  /** 連続撮影の解析の列（ADR 0015）。列にある画像は、解析ボタンで送り直さず、列の解析を待つ。 */
  private val analysisQueue: AnalysisQueue = AnalysisQueue.None,
) : ViewModel() {
  /** 選んだ認証方式が解析に使える状態か。使えなければ解析ボタンを無効にする（AC13）。 */
  val isSettingsComplete: StateFlow<Boolean> = isAnalysisReady

  private val _state = MutableStateFlow<ReviewUiState>(ReviewUiState.Loading)
  val state: StateFlow<ReviewUiState> = _state.asStateFlow()

  private val _backImage = MutableStateFlow<FolderImage?>(null)

  /** 両面の名刺（ADR 0014）なら、フォルダ内の裏の画像。表と並べて出す。片面か、裏が無ければ `null`。 */
  val backImage: StateFlow<FolderImage?> = _backImage.asStateFlow()

  /** 取り込み済みなら、その名刺画像の内容ハッシュ。 */
  private var sourceImage: ContentHash? = null

  init {
    viewModelScope.launch { load() }
  }

  private suspend fun load() {
    val hash =
      folders.contentHash(documentUri)
        ?: run {
          _state.value = ReviewUiState.Unavailable
          return
        }
    _backImage.value = folders.backImage(hash)
    // 連続撮影の列にあれば、列の解析が終わるのを待ってから結果を読む（ADR 0015）。
    if (documentUri in analysisQueue.pending.value) {
      _state.value = ReviewUiState.Analyzing
      analysisQueue.pending.first { documentUri !in it }
    }
    val analysis = cards.analysis(hash)
    if (analysis != null) sourceImage = hash
    _state.value = analysis?.toUiState() ?: ReviewUiState.NotAnalyzed()
  }

  /** 画像を取り込み、解析を 1 回実行する。解析前か失敗後でなければ何もしない。 */
  fun analyze() {
    if (_state.value !is ReviewUiState.NotAnalyzed || !isAnalysisReady.value) return
    if (documentUri in analysisQueue.pending.value) return
    _state.value = ReviewUiState.Analyzing
    viewModelScope.launch {
      val analysis =
        try {
          sourceImage?.let { cards.analysis(it) } ?: folders.import(documentUri)
        } catch (_: IOException) {
          _state.value = ReviewUiState.Unavailable
          return@launch
        } catch (_: SecurityException) {
          _state.value = ReviewUiState.Unavailable
          return@launch
        }
      sourceImage = analysis.sourceImage
      // 同じ内容の画像を既に解析していれば、送り直さずにその結果を出す。
      when (analysis.status) {
        AnalysisStatus.NotAnalyzed, AnalysisStatus.Failed -> Unit
        else -> {
          _state.value = analysis.toUiState()
          return@launch
        }
      }
      importBack(analysis.sourceImage)
      _state.value =
        when (val result = runner.run(analysis.sourceImage)) {
          is AnalysisRunResult.Read -> ReviewUiState.Reviewing(ReadResultReview.of(result.candidates))
          is AnalysisRunResult.Failed -> ReviewUiState.NotAnalyzed(Failure.Analysis(result.failure))
          AnalysisRunResult.NotConfigured -> ReviewUiState.NotAnalyzed(Failure.NotConfigured)
        }
    }
  }

  /**
   * 両面の名刺の表なら、裏を取り込んで表と一緒に解析できるようにする（ADR 0014）。
   *
   * 裏を読めなければ取り込まず、表だけを解析する。表は読めているので、解析そのものは止めない。
   */
  private suspend fun importBack(front: ContentHash) {
    try {
      folders.importBack(front)
    } catch (_: IOException) {
    } catch (_: SecurityException) {
    }
  }

  /** [index] の候補を保存対象に入れる、または外す。 */
  fun select(index: Int, include: Boolean) {
    val current = _state.value as? ReviewUiState.Reviewing ?: return
    if (current.isSaving) return
    _state.value = current.copy(review = current.review.select(index, include))
  }

  /**
   * 保存対象の候補を名刺として保存し、レビューを終える。
   *
   * 保存対象が 0 件（該当なしを含む）なら名刺は 0 件になり、名刺画像の複製は削除される（AC17・AC18）。
   */
  fun save() {
    val current = _state.value as? ReviewUiState.Reviewing ?: return
    if (current.isSaving) return
    val hash = checkNotNull(sourceImage) { "Reviewing requires an imported source image" }
    _state.value = current.copy(isSaving = true)
    viewModelScope.launch {
      cards.completeReview(hash, current.review.confirm())
      _state.value = ReviewUiState.Done
    }
  }

  private fun Analysis.toUiState(): ReviewUiState =
    when (val status = status) {
      AnalysisStatus.NotAnalyzed -> ReviewUiState.NotAnalyzed()
      // 解析は ViewModel の寿命の中で終わる。中断されれば `失敗` になるので、ここで見えるのは
      // 別の画面から同じ内容の画像を解析している最中に限られる。
      AnalysisStatus.Analyzing -> ReviewUiState.Analyzing
      is AnalysisStatus.AwaitingReview -> ReviewUiState.Reviewing(ReadResultReview.of(status.candidates))
      AnalysisStatus.Completed -> ReviewUiState.AlreadyCompleted(sourceImage)
      AnalysisStatus.Failed -> ReviewUiState.NotAnalyzed(Failure.Unknown)
    }
}
