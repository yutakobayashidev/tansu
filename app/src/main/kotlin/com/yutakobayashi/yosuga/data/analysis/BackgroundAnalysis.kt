package com.yutakobayashi.yosuga.data.analysis

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 裏で動く解析が、進み具合を列へ知らせる先。 */
interface AnalysisProgress {
  /** [documentUri] の解析を始めた。 */
  fun started(documentUri: String)

  /** [documentUri] の解析を終えた。[failure] が `null` でなければ、その理由で終えられなかった。 */
  fun finished(documentUri: String, outcome: AnalysisStep.Outcome)

  /** [documentUri] の解析を、終えずに手放した（送れなかったので待つ、または OS に止められた）。 */
  fun deferred(documentUri: String)

  /** 次の画像でも同じ理由で失敗するので、待っている画像を外す。 */
  fun halt(failure: QueuedAnalysisFailure)
}

/**
 * 解析を始めた仕事の印。プロセスをまたいで残す。
 *
 * 解析の途中でプロセスが終わると、WorkManager は同じ仕事をもう一度動かす。そのとき印が残っていれば、
 * 前の実行がリクエストを送ったかもしれない。送り直さずに終える（ADR 0023）。
 */
class StartedWorkMarkers(private val preferences: SharedPreferences) {
  /** [workId] の印を付ける。既に付いていれば（前の実行が途中で止まった）`false`。 */
  fun begin(workId: String): Boolean {
    if (preferences.contains(workId)) return false
    // プロセスが直後に終わっても残るよう、書き終えてから戻る。
    preferences.edit(commit = true) { putBoolean(workId, true) }
    return true
  }

  fun end(workId: String) {
    preferences.edit(commit = true) { remove(workId) }
  }

  companion object {
    const val FILE_NAME = "analysis-work"
  }
}

/** 裏で動かした 1 枚の解析を、WorkManager にどう返すか。 */
enum class BackgroundAnalysisResult {
  /** 終えた（読み取れた、または解析しなかった）。 */
  Done,

  /** 失敗して終えた。自動では送り直さない。 */
  Failed,

  /** リクエストを送れなかった。つながったら、もう一度動かす。 */
  RetryWhenConnected,
}

/**
 * WorkManager の仕事 1 つぶんの解析（ADR 0023）。
 *
 * - 1 枚ずつ進める。仕事は並んで始まることがあるので、[mutex] で順番を待つ
 * - リクエストを送れなかった（[AnalysisFailure.NotSent]）ときだけ、もう一度動かす。相手に何も届いていない
 * - 途中で止まった仕事は、送ったかもしれないので、もう一度動いても送り直さない
 * - 次の画像でも同じ理由で失敗するなら、待っている画像を外す（ADR 0022）
 */
class BackgroundAnalysis(
  private val step: AnalysisStep,
  private val progress: AnalysisProgress,
  private val markers: StartedWorkMarkers,
) {
  private val mutex = Mutex()

  /**
   * @param workId WorkManager の仕事の識別子。同じ仕事がもう一度動くときも変わらない。
   * @param attempt これまでに動かした回数（0 から）。送れなかったときの回数を数える。
   */
  suspend fun run(workId: String, documentUri: String, mode: AnalysisMode, attempt: Int): BackgroundAnalysisResult =
    mutex.withLock {
      if (!markers.begin(workId)) {
        // 前の実行が、解析の途中で止まった。解析は `失敗` になっている（次に DB を開いたとき）。送り直さない。
        markers.end(workId)
        progress.finished(documentUri, AnalysisStep.Outcome.Failed(QueuedAnalysisFailure.Interrupted))
        return BackgroundAnalysisResult.Failed
      }
      progress.started(documentUri)
      val outcome =
        try {
          step.analyze(documentUri, mode)
        } catch (e: CancellationException) {
          // OS に止められた。印を残したまま抜ける。もう一度動いたときに、送り直さないようにする。
          progress.deferred(documentUri)
          throw e
        }
      markers.end(workId)
      val failure = (outcome as? AnalysisStep.Outcome.Failed)?.failure
      if (failure == QueuedAnalysisFailure.Analysis(AnalysisFailure.NotSent) && attempt + 1 < MAX_NOT_SENT_ATTEMPTS) {
        // 列に残したまま、つながるのを待つ。理由は出さない。
        progress.deferred(documentUri)
        return BackgroundAnalysisResult.RetryWhenConnected
      }
      progress.finished(documentUri, outcome)
      if (failure == null) return BackgroundAnalysisResult.Done
      if (failure.stopsQueue) progress.halt(failure)
      BackgroundAnalysisResult.Failed
    }

  companion object {
    /** 送れなかったときに、動かし直す回数の上限。つながっていると OS が言うのに送れない状態で、繰り返さない。 */
    const val MAX_NOT_SENT_ATTEMPTS = 5
  }
}
