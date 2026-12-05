package com.yutakobayashi.yosuga.domain

/**
 * フォルダの画像 1 枚が、利用者から見てどこまで進んだか。一覧のバッジに使う。
 *
 * 解析の 5 状態を、利用者が次にすべきことで 3 つにまとめる。連続撮影の列にある画像だけは「解析中」にする（ADR 0015）。
 */
enum class ImageProgress {
  /** 取り込み前、または `未解析` / `解析中` / `失敗`。解析を始めるか、やり直す必要がある。 */
  Unprocessed,

  /**
   * 連続撮影で、解析の順番を待っているか解析中（ADR 0015）。解析の状態からは作らず、解析の列から付ける。
   * 列に入れてから取り込むまでの間は、解析の状態がまだ無いため。
   */
  Analyzing,

  /** `確認待ち`。読み取り結果のレビューが残っている。 */
  AwaitingReview,

  /** `完了`。レビューを終えて名刺を保存した。 */
  Completed;

  companion object {
    /** [status] が `null` なら、その画像はまだ取り込まれていない。 */
    fun of(status: AnalysisStatus?): ImageProgress = when (status) {
      null, AnalysisStatus.NotAnalyzed, AnalysisStatus.Analyzing, AnalysisStatus.Failed -> Unprocessed
      is AnalysisStatus.AwaitingReview -> AwaitingReview
      AnalysisStatus.Completed -> Completed
    }
  }
}
