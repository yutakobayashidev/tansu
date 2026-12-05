package com.yutakobayashi.yosuga.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yutakobayashi.yosuga.data.analysis.AnalysisMode
import com.yutakobayashi.yosuga.data.analysis.AnalysisQueue
import com.yutakobayashi.yosuga.data.capture.CapturedPage
import com.yutakobayashi.yosuga.data.card.CardDeletionOutcome
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImage
import com.yutakobayashi.yosuga.data.folder.FolderNotWritableException
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.ImageDeletion
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.Uid
import com.yutakobayashi.yosuga.ui.common.BackAdditionFailure
import java.io.File
import java.time.LocalDateTime
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 画像詳細の状態。 */
sealed interface ImageDetailUiState {
  data object Loading : ImageDetailUiState

  /** 名刺画像がもう保存されていない。別の画面で最後の名刺を削除した場合など。 */
  data object Missing : ImageDetailUiState

  /**
   * @property file アプリ内の複製。フォルダの原本ではない。両面の名刺なら表。
   * @property backFile 両面の名刺（ADR 0014）の裏の複製。片面なら `null`。
   * @property cards この名刺画像から保存した名刺。保存した順。
   * @property isDeleting 削除の途中。終わるまで他の削除と共有を受け付けない。
   */
  data class Loaded(
    val file: File,
    val cards: List<Card>,
    val isDeleting: Boolean = false,
    val backFile: File? = null,
    /** 解析し直している最中か（ADR 0016）。その間は、削除も裏の追加も受け付けない。 */
    val isAnalyzing: Boolean = false,
    /**
     * 裏を足したのに、まだ表と裏で解析していないか（ADR 0016）。解析し直しを入れる前にアプリが終わったときなどに
     * 起きる。撮り直さずに、解析し直せるようにする。
     */
    val hasUnanalyzedBack: Boolean = false,
    /**
     * 解析し直しが失敗したまま、または途中で止まったままか（ADR 0016）。保存済みの名刺は前の結果のまま残っている。
     * もう一度、解析し直せるようにする。
     */
    val reanalysisFailed: Boolean = false,
    /** この画像の名刺にまとめた、ほかの名刺の写真（ADR 0019）。両面なら表、裏の順。 */
    val mergedFiles: List<File> = emptyList(),
    /** 名刺を最初に保存した時刻（エポックからのミリ秒）。分からない名刺は載らない。 */
    val registeredAt: Map<Uid, Long> = emptyMap(),
  ) : ImageDetailUiState {
    /** 操作を受け付けない状態か。 */
    val isBusy: Boolean get() = isDeleting || isAnalyzing
  }

  /** 最後の名刺を削除し、名刺画像の複製も削除した。画面を閉じる。 */
  data object Discarded : ImageDetailUiState

  /** フォルダの画像ごと、完全に削除した（ADR 0016）。画面を閉じる。 */
  data object Deleted : ImageDetailUiState
}

/** 画像詳細が 1 回だけ行うこと。 */
sealed interface ImageDetailEvent {
  data class Share(val image: SharedImage) : ImageDetailEvent

  data object ShareFailed : ImageDetailEvent

  data object DeleteFailed : ImageDetailEvent

  /** フォルダの画像ごとの削除ができなかった。[reason] は [ImageDeletion.Deleted] 以外。 */
  data class DeleteCompletelyFailed(val reason: ImageDeletion) : ImageDetailEvent

  /** 裏を足し、解析し直し始めた（ADR 0016）。[image] の解析画面へ移る。 */
  data class Reanalyzing(val image: FolderImage) : ImageDetailEvent

  data class AddBackFailed(val reason: BackAdditionFailure) : ImageDetailEvent
}

/**
 * 名刺画像 1 枚から保存した名刺を一覧し、名刺の削除と画像の共有を行う。
 *
 * 画像はアプリ内の複製から読むので、フォルダの原本を消しても開ける（AC21）。
 * 名刺を削除して 0 件になると、複製と共有用の写しも削除される。原本には触れない（AC26、ADR 0005）。
 */
class ImageDetailViewModel(
  private val sourceImage: ContentHash,
  private val cards: CardRepository,
  private val folders: FolderRepository,
  /** 解析を実行する列。裏を足したとき（ADR 0016）に、解析し直しを入れる。 */
  private val analysisQueue: AnalysisQueue = AnalysisQueue.None,
  private val now: () -> LocalDateTime = LocalDateTime::now,
) : ViewModel() {
  private val _state = MutableStateFlow<ImageDetailUiState>(ImageDetailUiState.Loading)
  val state: StateFlow<ImageDetailUiState> = _state.asStateFlow()

  private val _events = Channel<ImageDetailEvent>(Channel.BUFFERED)
  val events: Flow<ImageDetailEvent> = _events.receiveAsFlow()

  init {
    viewModelScope.launch {
      _state.value = load()
      pendingBack?.let { page ->
        pendingBack = null
        addBack(page)
      }
    }
  }

  /** 名刺 [uid] を削除する。削除の途中なら何もしない。 */
  fun delete(uid: Uid) {
    val current = _state.value as? ImageDetailUiState.Loaded ?: return
    if (current.isBusy || current.cards.none { it.uid == uid }) return
    _state.value = current.copy(isDeleting = true)
    viewModelScope.launch {
      _state.value =
        try {
          when (cards.deleteCard(sourceImage, uid)) {
            CardDeletionOutcome.CardsRemain -> load()
            CardDeletionOutcome.SourceImageDiscarded,
            CardDeletionOutcome.NoCardsLeft -> ImageDetailUiState.Discarded
          }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          _events.send(ImageDetailEvent.DeleteFailed)
          load()
        }
    }
  }

  /** フォルダの画像ごと、この名刺画像と保存した名刺を完全に削除する。削除の途中なら何もしない。 */
  fun deleteCompletely() {
    val current = _state.value as? ImageDetailUiState.Loaded ?: return
    if (current.isBusy) return
    _state.value = current.copy(isDeleting = true)
    viewModelScope.launch {
      val result =
        try {
          folders.deleteCompletely(sourceImage)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          ImageDeletion.Failed
        }
      _state.value =
        if (result == ImageDeletion.Deleted) {
          ImageDetailUiState.Deleted
        } else {
          _events.send(ImageDetailEvent.DeleteCompletelyFailed(result))
          load()
        }
    }
  }

  /**
   * 片面の名刺画像に、後から撮った裏 [page] を足し、表と裏で解析し直す（ADR 0016）。
   *
   * 保存済みの名刺は、解析し直した結果を確認して保存するまで残る。既に裏があるときと、削除の途中は何もしない。
   */
  fun addBack(page: CapturedPage) {
    if (_state.value == ImageDetailUiState.Loading) {
      // スキャナを開いている間に画面が作り直されると、結果は読み込みより先に届く。読み込みの後で足す。
      pendingBack = page
      return
    }
    val current = _state.value as? ImageDetailUiState.Loaded ?: return
    if (current.isBusy || current.backFile != null || current.hasUnanalyzedBack) return
    reanalyze(current) { original -> folders.addBack(original.uri, page, now()) }
  }

  /**
   * 解析し直す（ADR 0016）。いつでも使える。裏があれば、表と裏で解析する。
   *
   * 保存済みの名刺は、解析し直した結果を確認して保存するまで残る。
   */
  fun analyzeAgain() {
    val current = _state.value as? ImageDetailUiState.Loaded ?: return
    if (current.isBusy) return
    reanalyze(current) {}
  }

  /** [prepare] を済ませてから解析し直しを列に入れ、解析画面へ移らせる。 */
  private fun reanalyze(current: ImageDetailUiState.Loaded, prepare: suspend (FolderImage) -> Unit) {
    _state.value = current.copy(isDeleting = true)
    viewModelScope.launch {
      val event =
        try {
          val original = folders.documentOf(sourceImage)
          if (original == null) {
            ImageDetailEvent.AddBackFailed(BackAdditionFailure.OriginalMissing)
          } else {
            // 裏を保存したら、必ず解析し直しを列に入れる。途中で画面を離れても、裏だけが足された状態で止めない。
            withContext(NonCancellable) {
              prepare(original)
              analysisQueue.enqueue(original.uri, AnalysisMode.Again)
            }
            ImageDetailEvent.Reanalyzing(original)
          }
        } catch (_: FolderNotWritableException) {
          ImageDetailEvent.AddBackFailed(BackAdditionFailure.NotWritable)
        } catch (_: Exception) {
          ImageDetailEvent.AddBackFailed(BackAdditionFailure.Failed)
        }
      _events.send(event)
      _state.value = load()
    }
  }

  /** 保存済みの名刺を読み直す。編集画面から戻ったときに呼ぶ。操作の途中なら何もしない。 */
  fun refresh() {
    val current = _state.value as? ImageDetailUiState.Loaded ?: return
    if (current.isBusy) return
    viewModelScope.launch {
      val loaded = load()
      // 読み直している間に操作が始まっていたら、その状態を上書きしない。
      if (_state.value == current) _state.value = loaded
    }
  }

  /** スキャナを開けなかった。 */
  fun onBackScanFailed() {
    viewModelScope.launch { _events.send(ImageDetailEvent.AddBackFailed(BackAdditionFailure.ScanFailed)) }
  }

  /** 名刺画像の複製を共有シートへ渡す。 */
  fun share() {
    val current = _state.value as? ImageDetailUiState.Loaded ?: return
    if (current.isBusy) return
    viewModelScope.launch {
      val event =
        try {
          cards.shareImage(sourceImage)?.let(ImageDetailEvent::Share) ?: ImageDetailEvent.ShareFailed
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          ImageDetailEvent.ShareFailed
        }
      _events.send(event)
    }
  }

  private suspend fun load(): ImageDetailUiState {
    val image = cards.sourceImage(sourceImage) ?: return ImageDetailUiState.Missing
    val saved = cards.cards(sourceImage)
    if (saved.isEmpty()) return ImageDetailUiState.Missing
    val back = cards.backImage(sourceImage)
    val status = cards.analysis(sourceImage)?.status
    return ImageDetailUiState.Loaded(
      cards.file(image),
      saved,
      backFile = back?.let(cards::file),
      isAnalyzing = status == AnalysisStatus.Analyzing,
      reanalysisFailed = status == AnalysisStatus.Failed,
      // 組は記録したが、裏をまだ取り込んでいない。裏は、表と一緒に解析するときに取り込む。
      hasUnanalyzedBack = back == null && cards.backOf(sourceImage) != null,
      registeredAt = cards.registeredAt(sourceImage),
      mergedFiles =
        saved
          .flatMap { cards.mergedImages(it.uid) }
          .distinct()
          .flatMap { merged -> listOfNotNull(merged, cards.backImage(merged.contentHash)) }
          .map(cards::file),
    )
  }

  /** 読み込みが終わる前に届いた、スキャナの結果。 */
  private var pendingBack: CapturedPage? = null
}
