package com.yutakobayashi.yosuga.data.analysis

import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import java.io.IOException

/**
 * フォルダの画像 1 枚の解析。手順は「取り込み → 裏の取り込み → 解析」で、HTTP 要求は高々 1 回である（ADR 0003・0014）。
 *
 * 同じ内容の画像を既に解析していれば送り直さない。解析の列は、どの実装もこの手順を 1 枚ずつ呼ぶ。
 */
class AnalysisStep(private val folders: FolderRepository, private val runner: AnalysisRunner) {
  /** 1 枚の結果。 */
  sealed interface Outcome {
    /** 読み取れた。 */
    data object Read : Outcome

    /** 解析しなかった（解析済み、または送り直さない `失敗`）。覚えている理由はそのままにする。 */
    data object Skipped : Outcome

    data class Failed(val failure: QueuedAnalysisFailure) : Outcome
  }

  suspend fun analyze(documentUri: String, mode: AnalysisMode): Outcome {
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
