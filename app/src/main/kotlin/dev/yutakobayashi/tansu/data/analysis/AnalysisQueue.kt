package dev.yutakobayashi.tansu.data.analysis

import dev.yutakobayashi.tansu.data.folder.FolderRepository
import dev.yutakobayashi.tansu.domain.AnalysisStatus
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 撮影した名刺を、画面とは別に順番に解析する（ADR 0015）。
 *
 * 連続撮影では、解析の完了を待たずに次の名刺を撮る。解析は 1 枚ずつ行い、終わった名刺は `確認待ち` になる。
 * 候補の確認と保存は、利用者があとで画像を開いて行う。確認せずに保存することはない。
 */
interface AnalysisQueue {
  /** 待っているか解析中の画像の document URI。 */
  val pending: StateFlow<Set<String>>

  /** [documentUri] の画像を取り込んで解析する。同じ画像が待っていれば加えない。 */
  fun enqueue(documentUri: String)

  /** 何もしない。テストや、撮影の無い画面で使う。 */
  object None : AnalysisQueue {
    override val pending: StateFlow<Set<String>> = MutableStateFlow(emptySet<String>()).asStateFlow()

    override fun enqueue(documentUri: String) = Unit
  }
}

/**
 * [scope] の中で 1 枚ずつ解析する [AnalysisQueue]。
 *
 * 1 枚の解析は、レビュー画面の解析ボタンと同じ手順（取り込み → 裏の取り込み → 解析）で、HTTP 要求は 1 回である。
 * 取り込みか解析に失敗しても次の画像へ進む。失敗した画像は `失敗` か未取り込みのまま残り、
 * 利用者がレビュー画面から解析し直せる。
 */
class SequentialAnalysisQueue(
  private val folders: FolderRepository,
  private val runner: AnalysisRunner,
  scope: CoroutineScope,
) : AnalysisQueue {
  private val _pending = MutableStateFlow(emptySet<String>())
  override val pending: StateFlow<Set<String>> = _pending.asStateFlow()

  private val requests = Channel<String>(Channel.UNLIMITED)

  init {
    scope.launch {
      for (documentUri in requests) {
        try {
          analyze(documentUri)
        } finally {
          _pending.update { it - documentUri }
        }
      }
    }
  }

  override fun enqueue(documentUri: String) {
    var added = false
    _pending.update { current ->
      added = documentUri !in current
      current + documentUri
    }
    if (added) requests.trySend(documentUri)
  }

  private suspend fun analyze(documentUri: String) {
    try {
      val analysis = folders.import(documentUri)
      // 解析を始めていない画像だけを送る。同じ内容の画像を既に解析していれば送り直さない。
      if (analysis.status != AnalysisStatus.NotAnalyzed) return
      try {
        folders.importBack(analysis.sourceImage)
      } catch (_: IOException) {
        // 裏を読めなければ表だけを解析する（レビュー画面と同じ）。
      } catch (_: SecurityException) {
      }
      runner.run(analysis.sourceImage)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // 取り込めない・解析が想定外に失敗した。次の画像へ進む。
    }
  }
}
