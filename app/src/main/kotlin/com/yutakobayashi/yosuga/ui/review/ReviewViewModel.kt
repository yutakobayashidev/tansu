package com.yutakobayashi.yosuga.ui.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisMode
import com.yutakobayashi.yosuga.data.analysis.AnalysisQueue
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure
import com.yutakobayashi.yosuga.data.capture.CapturedPage
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.DuplicateFinder
import com.yutakobayashi.yosuga.data.folder.FolderNotWritableException
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.ImageDeletion
import com.yutakobayashi.yosuga.domain.AffiliationSource
import com.yutakobayashi.yosuga.domain.Analysis
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.withFieldsFrom
import com.yutakobayashi.yosuga.domain.values
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.CardMerge
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.DuplicateMatch
import com.yutakobayashi.yosuga.domain.DuplicateStrength
import com.yutakobayashi.yosuga.domain.includeName
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.ReadResultReview
import com.yutakobayashi.yosuga.domain.Uid
import com.yutakobayashi.yosuga.ui.common.BackAdditionFailure
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
   * @property hasPreviousResult 解析し直す前の読み取り結果が残っているか（ADR 0016）。裏を足した解析が
   *   失敗したときに残る。残っていれば、その結果の確認に戻れる。
   */
  data class NotAnalyzed(val failure: Failure? = null, val hasPreviousResult: Boolean = false) : ReviewUiState

  data object Analyzing : ReviewUiState

  /**
   * 読み取り結果のレビュー中。候補が 0 件なら該当なし。
   *
   * @property replaces 保存すると置き換わる、この名刺画像から保存済みの名刺の件数（ADR 0016）。
   *   解析し直したときだけ 1 以上になる。
   */
  data class Reviewing(
    val review: ReadResultReview,
    val isSaving: Boolean = false,
    val replaces: Int = 0,
    /** 候補の位置ごとの、同じ人かもしれない保存済みの名刺（ADR 0019）。 */
    val duplicates: Map<Int, DuplicateMatch> = emptyMap(),
    /** 利用者が選び直した、重複の扱い。選んでいない候補は [duplicateChoice] の既定になる。 */
    val choices: Map<Int, DuplicateChoice> = emptyMap(),
    /**
     * 候補の位置ごとの、手で直した値と新しい読み取りが食い違う項目（ADR 0024）。解析し直したときだけ入る。
     * 既定では手で直した値を残す。
     */
    val editConflicts: Map<Int, List<EditConflict>> = emptyMap(),
    /** 利用者が「新しい読み取りを使う」と選んだ項目。 */
    val newReadings: Map<Int, Set<CardField>> = emptyMap(),
  ) : ReviewUiState {
    /** [index] の候補の、重複の扱い。重複が無ければ `null`。 */
    fun duplicateChoice(index: Int): DuplicateChoice? =
      duplicates[index]?.let { choices[index] ?: DuplicateChoice.defaultFor(it) }
  }

  /** レビューを終えた。画面を閉じる。 */
  data object Done : ReviewUiState

  /** 既にレビューを終えた画像。保存済みの名刺の操作は、[sourceImage] の画像詳細で扱う。 */
  data class AlreadyCompleted(val sourceImage: ContentHash) : ReviewUiState
}

/** 保存済みの名刺と同じ人かもしれない候補を、どう保存するか（ADR 0019）。 */
enum class DuplicateChoice {
  /** 保存済みの名刺にまとめる。会社・部署・役職・住所・固定電話は、この名刺のものにする。 */
  MergeWithNewAffiliation,

  /** 保存済みの名刺にまとめる。会社などは保存済みのまま残す。 */
  MergeWithSavedAffiliation,

  /** 別の名刺として保存する。 */
  Separate;

  companion object {
    /**
     * 根拠が強く、氏名も一致するときだけ、まとめるのを既定にする。
     *
     * メールや携帯番号が同じでも氏名が違えば、連絡先を共有する別の人かもしれない。利用者が選ぶまで、まとめない。
     */
    fun defaultFor(match: DuplicateMatch): DuplicateChoice =
      if (match.strength == DuplicateStrength.Likely && match.reasons.includeName) MergeWithNewAffiliation else Separate
  }
}

/** 解析が失敗した理由。画面の文言を選ぶのに使う。 */
/**
 * 手で直した項目が、解析し直した読み取りと食い違っていること（ADR 0024）。
 *
 * @property edited 保存済みの名刺にある、手で直した値。
 * @property read 新しい読み取りの値。
 */
data class EditConflict(val field: CardField, val edited: List<String>, val read: List<String>)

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
  /** 解析を実行する列。解析ボタンも連続撮影（ADR 0015）も、この列に入れて結果を待つ。 */
  private val analysisQueue: AnalysisQueue,
  private val now: () -> LocalDateTime = LocalDateTime::now,
  private val duplicates: DuplicateFinder = DuplicateFinder(cards),
) : ViewModel() {
  /** 選んだ認証方式が解析に使える状態か。使えなければ解析ボタンを無効にする（AC13）。 */
  val isSettingsComplete: StateFlow<Boolean> = isAnalysisReady

  private val _state = MutableStateFlow<ReviewUiState>(ReviewUiState.Loading)
  val state: StateFlow<ReviewUiState> = _state.asStateFlow()

  private val _nextToReview = MutableStateFlow<FolderImage?>(null)

  /**
   * 保存してレビューを終えたとき（[ReviewUiState.Done]）に、続けて確認する画像。確認待ちがほかに無ければ `null`。
   * 画像を削除して終えたときも `null` で、一覧に戻る。
   */
  val nextToReview: StateFlow<FolderImage?> = _nextToReview.asStateFlow()

  private val _deletionFailure = MutableStateFlow<ImageDeletion?>(null)

  /** フォルダの画像ごとの削除ができなかった理由。画面が伝えたら [onDeletionFailureShown] で消す。 */
  val deletionFailure: StateFlow<ImageDeletion?> = _deletionFailure.asStateFlow()

  /** 読み込みが終わる前に届いた、スキャナの結果。 */
  private var pendingBack: CapturedPage? = null

  private val _backFailure = MutableStateFlow<BackAdditionFailure?>(null)

  /** 裏を足せなかった理由（ADR 0016）。画面が伝えたら [onBackFailureShown] で消す。 */
  val backFailure: StateFlow<BackAdditionFailure?> = _backFailure.asStateFlow()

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
    showResult(hash, justAnalyzed = false)
    pendingBack?.let { page ->
      pendingBack = null
      addBack(page)
    }
  }

  /**
   * 列の解析が終わるのを待ってから、[hash] の解析の結果を出す。
   *
   * この画像が列に無くても、同じ内容の別の画像を列が解析している間は `解析中` なので、列が進むたびに読み直す。
   *
   * @param justAnalyzed 解析ボタンを押した直後か。画像を読めなかったことは、そのときだけ出す。
   *   開き直したときは解析ボタンを出し、解析し直せるようにする。
   */
  private suspend fun showResult(hash: ContentHash, justAnalyzed: Boolean) {
    while (true) {
      val pending = analysisQueue.pending.value
      if (documentUri in pending) {
        _state.value = ReviewUiState.Analyzing
        analysisQueue.pending.first { documentUri !in it }
        continue
      }
      val analysis = cards.analysis(hash)
      if (analysis != null) sourceImage = hash
      if (analysis?.status == AnalysisStatus.Analyzing) {
        val current = analysisQueue.pending.value
        if (current.isNotEmpty()) {
          _state.value = ReviewUiState.Analyzing
          analysisQueue.pending.first { it != current }
          continue
        }
        // 読んでいる間に列が空いた。状態が古いかもしれないので読み直す。
        if (pending.isNotEmpty()) continue
      }
      // 列が覚えている理由は、解析がまだ進んでいないときだけ使う。同じ内容の別の画像で解析が進んでいれば、その結果を出す。
      val unresolved = analysis == null || analysis.status == AnalysisStatus.NotAnalyzed || analysis.status == AnalysisStatus.Failed
      val failure = analysisQueue.failures.value[documentUri].takeIf { unresolved }
      _state.value =
        when (failure) {
          QueuedAnalysisFailure.Unavailable ->
            if (justAnalyzed) ReviewUiState.Unavailable else ReviewUiState.NotAnalyzed(Failure.Unknown)
          QueuedAnalysisFailure.NotConfigured -> ReviewUiState.NotAnalyzed(Failure.NotConfigured)
          QueuedAnalysisFailure.Unexpected,
          QueuedAnalysisFailure.Interrupted -> ReviewUiState.NotAnalyzed(Failure.Unknown)
          is QueuedAnalysisFailure.Analysis -> ReviewUiState.NotAnalyzed(Failure.Analysis(failure.reason))
          null ->
            if (analysis?.status == AnalysisStatus.Failed && cards.cards(hash).isNotEmpty()) {
              // 保存済みの名刺を解析し直して失敗した（ADR 0016）。名刺は残っているので、画像詳細で扱う。
              // 失敗の理由が分かっている間は、上の分岐で理由とやり直しを出す。
              ReviewUiState.AlreadyCompleted(hash)
            } else {
              analysis?.toUiState() ?: ReviewUiState.NotAnalyzed()
            }
        }.let { state ->
          // 解析し直した結果なら、保存で置き換わる名刺の件数を添える。
          if (state is ReviewUiState.AlreadyCompleted && cards.cards(hash).isEmpty()) {
            // ほかの名刺にまとめた名刺画像（ADR 0019）は名刺を持たない。まとめ先の画像詳細を開く。
            ReviewUiState.AlreadyCompleted(cards.mergedInto(hash) ?: hash)
          } else if (state is ReviewUiState.NotAnalyzed && analysis != null) {
            state.copy(hasPreviousResult = cards.hasPreviousResult(hash))
          } else if (state is ReviewUiState.Reviewing) {
            state.copy(
              replaces = cards.cards(hash).size,
              duplicates = duplicates.matches(hash, state.review.candidates.map { it.candidate }),
              editConflicts = editConflicts(hash, state.review),
            )
          } else {
            state
          }
        }
      return
    }
  }

  /**
   * 解析の列に入れ、結果を待つ。解析前か失敗後でなければ何もしない。
   *
   * 解析は列が 1 回だけ実行する（AC2）。画面を離れても解析は続き、結果は `確認待ち` として残る。
   */
  fun analyze() {
    if (_state.value !is ReviewUiState.NotAnalyzed || !isAnalysisReady.value) return
    _state.value = ReviewUiState.Analyzing
    analysisQueue.enqueue(documentUri, AnalysisMode.Retry)
    viewModelScope.launch {
      val hash =
        sourceImage
          ?: folders.contentHash(documentUri)
          ?: run {
            analysisQueue.pending.first { documentUri !in it }
            _state.value = ReviewUiState.Unavailable
            return@launch
          }
      showResult(hash, justAnalyzed = true)
    }
  }

  /**
   * 解析し直しが失敗したあと、残っている前の読み取り結果の確認に戻る（ADR 0016）。
   *
   * 前の読み取り結果は、足した裏を含まない。残っていなければ何もしない。
   */
  fun restorePreviousResult() {
    val current = _state.value as? ReviewUiState.NotAnalyzed ?: return
    val hash = sourceImage ?: return
    if (!current.hasPreviousResult) return
    viewModelScope.launch {
      cards.restorePreviousResult(hash)
      showResult(hash, justAnalyzed = false)
    }
  }

  /**
   * 片面の画像に、後から撮った裏 [page] を足し、表と裏で解析する（ADR 0016）。
   *
   * 裏を足す操作を、解析する操作とみなす。解析の設定が無いとき、既に裏があるとき、
   * 読み込み中・解析中・保存中は何もしない。
   */
  fun addBack(page: CapturedPage) {
    val current = _state.value
    if (current is ReviewUiState.Loading) {
      // スキャナを開いている間に画面が作り直されると、結果は読み込みより先に届く。読み込みの後で足す。
      pendingBack = page
      return
    }
    val idle = current is ReviewUiState.NotAnalyzed || (current is ReviewUiState.Reviewing && !current.isSaving)
    if (!idle || !isAnalysisReady.value || _backImage.value != null) return
    if (documentUri in analysisQueue.pending.value) return
    _state.value = ReviewUiState.Analyzing
    viewModelScope.launch {
      val hash =
        try {
          // 裏を保存したら、必ず解析し直しを列に入れる。途中で画面を離れても、裏だけが足された状態で止めない。
          withContext(NonCancellable) {
            folders.addBack(documentUri, page, now()).also { analysisQueue.enqueue(documentUri, AnalysisMode.Again) }
          }
        } catch (_: FolderNotWritableException) {
          _backFailure.value = BackAdditionFailure.NotWritable
          null
        } catch (_: Exception) {
          _backFailure.value = BackAdditionFailure.Failed
          null
        }
      if (hash == null) {
        _state.value = current
        return@launch
      }
      _backImage.value = folders.backImage(hash)
      showResult(hash, justAnalyzed = true)
    }
  }

  /** スキャナを開けなかった。 */
  fun onBackScanFailed() {
    _backFailure.value = BackAdditionFailure.ScanFailed
  }

  fun onBackFailureShown() {
    _backFailure.value = null
  }

  /**
   * フォルダの画像ごと、この名刺画像と保存した名刺を完全に削除する（ADR 0016）。
   *
   * 読み込み中・解析中・保存中は何もしない。削除できたら画面を閉じる。
   */
  fun deleteImage() {
    val current = _state.value
    val idle =
      current is ReviewUiState.NotAnalyzed ||
        current is ReviewUiState.Unavailable ||
        (current is ReviewUiState.Reviewing && !current.isSaving)
    if (!idle || documentUri in analysisQueue.pending.value) return
    _state.value = ReviewUiState.Loading
    viewModelScope.launch {
      val result =
        try {
          folders.deleteCompletely(documentUri)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          ImageDeletion.Failed
        }
      if (result == ImageDeletion.Deleted) {
        _state.value = ReviewUiState.Done
      } else {
        _deletionFailure.value = result
        _state.value = current
      }
    }
  }

  fun onDeletionFailureShown() {
    _deletionFailure.value = null
  }

  /** [index] の候補を保存対象に入れる、または外す。 */
  fun select(index: Int, include: Boolean) {
    val current = _state.value as? ReviewUiState.Reviewing ?: return
    if (current.isSaving) return
    val review = current.review.select(index, include)
    _state.value = current.copy(review = review)
    // 保存する候補が変わると、手で直した名刺を引き継ぐ候補も変わりうる。
    val hash = sourceImage ?: return
    viewModelScope.launch {
      val conflicts = editConflicts(hash, review)
      val latest = _state.value as? ReviewUiState.Reviewing ?: return@launch
      if (latest.review == review) _state.value = latest.copy(editConflicts = conflicts)
    }
  }

  /** [index] の候補の [field] に、新しい読み取りを使うか、手で直した値を残すかを選ぶ（ADR 0024）。 */
  fun chooseEdit(index: Int, field: CardField, useNewReading: Boolean) {
    val current = _state.value as? ReviewUiState.Reviewing ?: return
    if (current.isSaving || current.editConflicts[index].orEmpty().none { it.field == field }) return
    val chosen = current.newReadings[index].orEmpty()
    _state.value = current.copy(newReadings = current.newReadings + (index to if (useNewReading) chosen + field else chosen - field))
  }

  /**
   * 保存する候補のうち、手で直した名刺を引き継ぐものについて、新しい読み取りと食い違う項目を返す。
   */
  private suspend fun editConflicts(hash: ContentHash, review: ReadResultReview): Map<Int, List<EditConflict>> {
    val indices = review.selected.sorted()
    val confirmed = review.confirm()
    val edits = cards.editsToCarryOver(hash, confirmed)
    return indices.zip(confirmed).mapNotNull { (index, card) ->
      val edit = edits[card.uid] ?: return@mapNotNull null
      val conflicts =
        edit.fields.mapNotNull { field ->
          val edited = edit.previous.values(field)
          val read = card.values(field)
          if (edited == read) null else EditConflict(field, edited, read)
        }
      if (conflicts.isEmpty()) null else index to conflicts
    }.toMap()
  }

  /** [index] の候補の、重複の扱いを選ぶ。 */
  fun chooseDuplicate(index: Int, choice: DuplicateChoice) {
    val current = _state.value as? ReviewUiState.Reviewing ?: return
    if (current.isSaving || index !in current.duplicates) return
    _state.value = current.copy(choices = current.choices + (index to choice))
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
      val separate = ArrayList<Card>()
      // 同じ保存済みの名刺に 2 件以上まとめるときは、まとめた結果に重ねる。
      val merges = LinkedHashMap<Uid, Card>()
      val keptSeparate = ArrayList<Pair<Uid, Uid>>()
      val indices = current.review.selected.sorted()
      val confirmed = current.review.confirm()
      // 手で直した名刺を引き継ぐ候補には、手で直した値を残す。利用者が新しい読み取りを選んだ項目だけ替える（ADR 0024）。
      val edits = cards.editsToCarryOver(hash, confirmed)
      val edited = HashMap<Uid, Set<CardField>>()
      val reviewed =
        indices.zip(confirmed).map { (index, card) ->
          val edit = edits[card.uid] ?: return@map index to card
          val kept = edit.fields - current.newReadings[index].orEmpty()
          edited[card.uid] = kept
          index to card.withFieldsFrom(edit.previous, kept)
        }
      reviewed.forEach { (index, card) ->
        val match = current.duplicates[index]
        val choice = current.duplicateChoice(index)
        if (match == null || choice == null || choice == DuplicateChoice.Separate) {
          separate += card
          // 利用者が自分で「別の人」を選んだ組だけ覚える。既定のまま保存した組は、あとで重複の候補に出す。
          if (match != null && current.choices[index] == DuplicateChoice.Separate) keptSeparate += card.uid to match.card.uid
        } else {
          val affiliation =
            if (choice == DuplicateChoice.MergeWithNewAffiliation) AffiliationSource.Incoming else AffiliationSource.Existing
          val existing = merges[match.card.uid] ?: match.card
          merges[match.card.uid] = CardMerge.merge(existing, card, affiliation, DuplicateFinder::phoneKey)
        }
      }
      cards.completeReview(hash, separate, merges.values.toList(), keptSeparate, edited)
      // 確認待ちがほかにもあれば、続けて確認できるよう、次の画像を先に決めておく。
      _nextToReview.value =
        try {
          folders.nextAwaitingReview(except = documentUri)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        }
      _state.value = ReviewUiState.Done
    }
  }

  private fun Analysis.toUiState(): ReviewUiState =
    when (val status = status) {
      AnalysisStatus.NotAnalyzed -> ReviewUiState.NotAnalyzed()
      // 列が空なのに `解析中` なのは、記録の直前に止まった解析だけである。次に DB を開くと `失敗` になる（AC8）。
      AnalysisStatus.Analyzing -> ReviewUiState.Analyzing
      is AnalysisStatus.AwaitingReview -> ReviewUiState.Reviewing(ReadResultReview.of(status.candidates))
      AnalysisStatus.Completed -> ReviewUiState.AlreadyCompleted(sourceImage)
      AnalysisStatus.Failed -> ReviewUiState.NotAnalyzed(Failure.Unknown)
    }
}
