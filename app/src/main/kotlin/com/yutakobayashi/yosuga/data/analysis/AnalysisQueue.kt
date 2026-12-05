package com.yutakobayashi.yosuga.data.analysis

import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 列が解析を終えられなかった理由。 */
sealed interface QueuedAnalysisFailure {
  /** 解析クライアントが失敗を返した。 */
  data class Analysis(val reason: AnalysisFailure) : QueuedAnalysisFailure

  /** 解析に使える認証方式が無かった。 */
  data object NotConfigured : QueuedAnalysisFailure

  /** フォルダの画像を読めず、取り込めなかった。 */
  data object Unavailable : QueuedAnalysisFailure

  /** 想定外の例外で解析を終えられなかった。 */
  data object Unexpected : QueuedAnalysisFailure
}

/**
 * 次の画像でも同じ理由で失敗するか。そうなら、列は待っている画像を外して止まる。
 *
 * 利用上限・認証・設定・アカウントやポリシーの制限は、画像を替えても直らない。待っている画像を順に送って
 * 失敗させない。通信の失敗や画像を読めない失敗は 1 枚ごとの理由なので、次へ進む。
 */
val QueuedAnalysisFailure.stopsQueue: Boolean
  get() =
    when (this) {
      QueuedAnalysisFailure.NotConfigured -> true
      QueuedAnalysisFailure.Unavailable,
      QueuedAnalysisFailure.Unexpected -> false
      is QueuedAnalysisFailure.Analysis ->
        when (reason) {
          AnalysisFailure.Authentication,
          AnalysisFailure.RateLimited,
          AnalysisFailure.UsageLimitReached,
          AnalysisFailure.TemporarilyUnavailable,
          AnalysisFailure.AccountNotEligible,
          AnalysisFailure.Restricted,
          AnalysisFailure.ReauthenticationRequired,
          AnalysisFailure.PlanUsageNotAllowed -> true
          AnalysisFailure.NotSent,
          AnalysisFailure.Network,
          AnalysisFailure.InvalidResponse,
          AnalysisFailure.UnreadableImage -> false
        }
    }

/** 列に入れた画像を、どの状態から解析するか。 */
enum class AnalysisMode {
  /** まだ解析していない画像だけを解析する。連続撮影（ADR 0015）で使い、失敗した解析を黙って送り直さない。 */
  New,

  /** `失敗` の解析もやり直す。利用者が解析ボタンを押したときに使う。 */
  Retry,

  /** `確認待ち`・`完了` の解析もやり直す。裏を後から足したとき（ADR 0016）に使う。 */
  Again,
}

/**
 * フォルダの画像を、画面とは別に 1 枚ずつ解析する列。
 *
 * 解析はここだけで行う。レビュー画面の解析ボタンも、連続撮影（ADR 0015）も、この列に入れて結果を待つ。
 * 画面を離れても解析は続き、終わった名刺は `確認待ち` になる。候補の確認と保存は、利用者が画像を開いて行う。
 */
interface AnalysisQueue {
  /** 待っているか解析中の画像の document URI。 */
  val pending: StateFlow<Set<String>>

  /**
   * 画像ごとの、直近の解析が終えられなかった理由。解析し直して読み取れると消える。プロセスの間だけ持つ。
   */
  val failures: StateFlow<Map<String, QueuedAnalysisFailure>>

  /**
   * [documentUri] の画像を取り込んで解析する。同じ画像が待っていれば加えない。
   *
   */
  fun enqueue(documentUri: String, mode: AnalysisMode = AnalysisMode.New)

  /**
   * 待っている画像が残っているのに列を止めた理由。[QueuedAnalysisFailure.stopsQueue] の失敗で止まったときに入る。
   * 次に画像を入れると消える。
   */
  val halted: StateFlow<QueuedAnalysisFailure?>
    get() = NOT_HALTED

  /** まだ解析を始めていない画像を、列から外す。解析中の 1 枚は最後まで進める。 */
  fun cancelWaiting() = Unit

  /** 何もしない。解析を使わない画面のテストに使う。 */
  object None : AnalysisQueue {
    override val pending: StateFlow<Set<String>> = MutableStateFlow(emptySet<String>()).asStateFlow()
    override val failures: StateFlow<Map<String, QueuedAnalysisFailure>> =
      MutableStateFlow(emptyMap<String, QueuedAnalysisFailure>()).asStateFlow()

    override fun enqueue(documentUri: String, mode: AnalysisMode) = Unit
  }
}

private val NOT_HALTED: StateFlow<QueuedAnalysisFailure?> = MutableStateFlow<QueuedAnalysisFailure?>(null).asStateFlow()

/**
 * [scope] の中で 1 枚ずつ解析する [AnalysisQueue]。
 *
 * 1 枚の解析は「取り込み → 裏の取り込み → 解析」で、HTTP 要求は 1 回である（ADR 0003・0014）。
 * 同じ内容の画像を既に解析していれば送り直さない。1 枚ずつ進めるので、同じ名刺画像の解析が重なることはない。
 * 取り込みか解析に失敗しても次の画像へ進み、理由を [failures] に残す。
 */
class SequentialAnalysisQueue(
  private val folders: FolderRepository,
  private val runner: AnalysisRunner,
  scope: CoroutineScope,
) : AnalysisQueue {
  /**
   * 待っている画像を、どの状態から解析するか。同じ画像をもう一度入れたときは、強いほう（[AnalysisMode] の後ろ）に
   * 上げる。連続撮影で待っている画像に裏を足したとき（ADR 0016）に、解析し直しの依頼を落とさない。
   */
  private val modes = ConcurrentHashMap<String, AnalysisMode>()

  /** 1 枚の結果。 */
  private sealed interface Outcome {
    /** 読み取れた。 */
    data object Read : Outcome

    /** 解析しなかった（解析済み、または送り直さない `失敗`）。覚えている理由はそのままにする。 */
    data object Skipped : Outcome

    class Failed(val failure: QueuedAnalysisFailure) : Outcome
  }

  private val _pending = MutableStateFlow(emptySet<String>())
  override val pending: StateFlow<Set<String>> = _pending.asStateFlow()

  private val _failures = MutableStateFlow(emptyMap<String, QueuedAnalysisFailure>())
  override val failures: StateFlow<Map<String, QueuedAnalysisFailure>> = _failures.asStateFlow()

  private val _halted = MutableStateFlow<QueuedAnalysisFailure?>(null)
  override val halted: StateFlow<QueuedAnalysisFailure?> = _halted.asStateFlow()

  private val requests = Channel<String>(Channel.UNLIMITED)

  /** いま解析している画像。[cancelWaiting] で外さない。 */
  @Volatile private var running: String? = null

  init {
    scope.launch {
      for (documentUri in requests) {
        // 待っている間に外された画像は、解析しない。
        if (documentUri !in _pending.value) continue
        running = documentUri
        val outcome =
          try {
            analyze(documentUri, modes.remove(documentUri) ?: AnalysisMode.New)
          } catch (e: CancellationException) {
            // 列そのものが止められたのでなければ、1 枚の中断で列を止めない。
            ensureActive()
            Outcome.Failed(QueuedAnalysisFailure.Unexpected)
          } catch (_: Exception) {
            // 想定外の失敗でも次の画像へ進む。解析の状態は `失敗` か未取り込みで、解析し直せる。
            Outcome.Failed(QueuedAnalysisFailure.Unexpected)
          }
        // 理由を先に出してから列から外す。列から外れたのを見た画面が、理由を読み落とさない。
        when (outcome) {
          Outcome.Read -> _failures.update { it - documentUri }
          Outcome.Skipped -> Unit
          is Outcome.Failed -> _failures.update { it + (documentUri to outcome.failure) }
        }
        running = null
        _pending.update { it - documentUri }
        if (outcome is Outcome.Failed && outcome.failure.stopsQueue && _pending.value.isNotEmpty()) {
          // 次の画像も同じ理由で失敗する。待っている画像は送らずに外し、理由を残す。
          cancelWaiting()
          _halted.value = outcome.failure
        }
      }
    }
  }

  override fun cancelWaiting() {
    val keep = running
    _pending.update { current -> if (keep != null && keep in current) setOf(keep) else emptySet() }
    modes.keys.removeIf { it != keep }
  }

  override fun enqueue(documentUri: String, mode: AnalysisMode) {
    _halted.value = null
    modes.merge(documentUri, mode) { old, new -> maxOf(old, new) }
    var added = false
    _pending.update { current ->
      added = documentUri !in current
      current + documentUri
    }
    if (added) requests.trySend(documentUri)
  }

  private suspend fun analyze(documentUri: String, mode: AnalysisMode): Outcome {
    val analysis =
      try {
        folders.import(documentUri)
      } catch (_: IOException) {
        return Outcome.Failed(QueuedAnalysisFailure.Unavailable)
      } catch (_: SecurityException) {
        return Outcome.Failed(QueuedAnalysisFailure.Unavailable)
      }
    val again = mode == AnalysisMode.Again
    when (analysis.status) {
      AnalysisStatus.NotAnalyzed -> Unit
      AnalysisStatus.Failed -> if (mode == AnalysisMode.New) return Outcome.Skipped
      // 記録の直前に止まった解析。次に DB を開くと `失敗` になる（AC8）。
      AnalysisStatus.Analyzing -> return Outcome.Skipped
      // 同じ内容の画像を既に解析している。解析し直すのでなければ送り直さず、その結果を使う。
      is AnalysisStatus.AwaitingReview, AnalysisStatus.Completed -> if (!again) return Outcome.Skipped
    }
    try {
      folders.importBack(analysis.sourceImage)
    } catch (_: IOException) {
      // 裏を読めなければ表だけを解析する。表は読めているので、解析そのものは止めない。
    } catch (_: SecurityException) {
    }
    return when (val result = runner.run(analysis.sourceImage, again)) {
      is AnalysisRunResult.Read -> Outcome.Read
      is AnalysisRunResult.Failed -> Outcome.Failed(QueuedAnalysisFailure.Analysis(result.failure))
      AnalysisRunResult.NotConfigured -> Outcome.Failed(QueuedAnalysisFailure.NotConfigured)
    }
  }
}
