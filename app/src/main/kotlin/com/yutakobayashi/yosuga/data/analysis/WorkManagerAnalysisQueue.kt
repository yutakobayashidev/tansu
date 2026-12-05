package com.yutakobayashi.yosuga.data.analysis

import android.content.Context
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.yutakobayashi.yosuga.appContainer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * WorkManager に載せた [AnalysisQueue]（ADR 0023）。
 *
 * 画像 1 枚を 1 つの仕事にする。仕事は WorkManager が端末に保存するので、アプリを閉じても進み、プロセスが
 * 終わっていれば次に動けるときに再開する。通信できる間だけ動かす。
 *
 * 失敗の理由（[failures]）と列を止めた理由（[halted]）は、これまでどおりプロセスの間だけ覚える。
 */
class WorkManagerAnalysisQueue(private val workManager: WorkManager, private val scope: CoroutineScope) :
  AnalysisQueue, AnalysisProgress {
  /** WorkManager が持っている、終わっていない仕事の画像。 */
  private val stored = MutableStateFlow(emptySet<String>())

  /** このプロセスで入れたが、まだ WorkManager の一覧に出ていない画像。入れた直後から [pending] に見せる。 */
  private val unseen = MutableStateFlow(emptySet<String>())

  private val _pending = MutableStateFlow(emptySet<String>())
  override val pending: StateFlow<Set<String>> = _pending.asStateFlow()

  private val _failures = MutableStateFlow(emptyMap<String, QueuedAnalysisFailure>())
  override val failures: StateFlow<Map<String, QueuedAnalysisFailure>> = _failures.asStateFlow()

  private val _halted = MutableStateFlow<QueuedAnalysisFailure?>(null)
  override val halted: StateFlow<QueuedAnalysisFailure?> = _halted.asStateFlow()

  /**
   * 列から外したが、WorkManager がまだ「終わっていない」と伝えてくる画像。取り消しは少し遅れて届くので、
   * その間に届いた一覧で、外した画像が戻って見えないようにする。
   */
  private val cancelled = HashSet<String>()

  /** このプロセスで入れた仕事の、解析のしかた。強いほうを入れ直すかを決めるのに使う。 */
  private val modes = HashMap<String, AnalysisMode>()

  /** いま解析している画像。[cancelWaiting] で外さない。 */
  @Volatile private var running: String? = null

  init {
    scope.launch {
      workManager.getWorkInfosByTagFlow(TAG).collect { infos ->
        val unfinished = infos.filterNot { it.state.isFinished }.mapNotNullTo(HashSet()) { it.documentUri }
        synchronized(this@WorkManagerAnalysisQueue) {
          // 取り消しが届いた画像は、覚えておかなくてよい。
          cancelled.retainAll(unfinished)
          stored.value = unfinished - cancelled
          unseen.update { it - unfinished }
          modes.keys.retainAll(unfinished + unseen.value)
          publish()
        }
      }
    }
  }

  override fun enqueue(documentUri: String, mode: AnalysisMode) {
    val policy =
      synchronized(this) {
        _halted.value = null
        val waiting = documentUri in _pending.value
        val current = modes[documentUri]
        // 同じ画像が待っていて、頼まれた解析のしかたが強くなければ、加えない。
        if (waiting && current != null && current >= mode) return
        modes[documentUri] = maxOf(current ?: mode, mode)
        cancelled -= documentUri
        unseen.update { it + documentUri }
        publish()
        // 待っているだけの仕事は、強い解析のしかたで入れ直す。それ以外は、あれば後ろに足す。解析中の仕事を
        // 取り消さない。起動の直後で一覧をまだ読めていないときも、前のプロセスが残した仕事を消さない。
        if (waiting && documentUri != running) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
      }
    val request =
      OneTimeWorkRequestBuilder<AnalysisWorker>()
        .addTag(TAG)
        .addTag(URI_TAG_PREFIX + documentUri)
        .setInputData(workDataOf(AnalysisWorker.KEY_DOCUMENT_URI to documentUri, AnalysisWorker.KEY_MODE to mode.name))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
        .apply {
          // 撮った直後から動かす。Android 12 より前では、優先の仕事にフォアグラウンドサービスと通知が要るので使わない。
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        .build()
    workManager.enqueueUniqueWork(UNIQUE_NAME_PREFIX + documentUri, policy, request)
  }

  override fun cancelWaiting() {
    val keep = running
    synchronized(this) {
      cancelled += _pending.value - setOfNotNull(keep)
      unseen.update { current -> current.filterTo(HashSet()) { it == keep } }
      modes.keys.retainAll(setOfNotNull(keep))
      // WorkManager が取り消しを伝えてくるまでの間も、外したものを見せない。
      stored.update { current -> current.filterTo(HashSet()) { it == keep } }
      publish()
    }
    // 解析中の 1 枚は最後まで進める。要求を取り消して、利用枠だけを使うことをしない（ADR 0015）。
    scope.launch(Dispatchers.IO) {
      workManager.getWorkInfosByTag(TAG).get().forEach { info ->
        // 外したあとに入れ直された画像は、取り消さない。
        val stillCancelled = synchronized(this@WorkManagerAnalysisQueue) { info.documentUri in cancelled }
        if (!info.state.isFinished && stillCancelled) workManager.cancelWorkById(info.id)
      }
    }
  }

  override fun deferred(documentUri: String) {
    if (running == documentUri) running = null
  }

  override fun started(documentUri: String) {
    running = documentUri
  }

  override fun finished(documentUri: String, outcome: AnalysisStep.Outcome) {
    running = null
    // 理由を先に出す。列から外れたのを見た画面が、理由を読み落とさない。
    when (outcome) {
      AnalysisStep.Outcome.Read -> _failures.update { it - documentUri }
      AnalysisStep.Outcome.Skipped -> Unit
      is AnalysisStep.Outcome.Failed -> _failures.update { it + (documentUri to outcome.failure) }
    }
  }

  override fun halt(failure: QueuedAnalysisFailure) {
    if ((_pending.value - setOfNotNull(running)).isEmpty()) return
    cancelWaiting()
    _halted.value = failure
  }

  private fun publish() {
    _pending.value = stored.value + unseen.value
  }

  private val WorkInfo.documentUri: String?
    get() = tags.firstOrNull { it.startsWith(URI_TAG_PREFIX) }?.removePrefix(URI_TAG_PREFIX)

  companion object {
    const val TAG = "analysis"
    private const val URI_TAG_PREFIX = "analysis-uri:"
    private const val UNIQUE_NAME_PREFIX = "analysis:"
    private const val BACKOFF_SECONDS = 30L
  }
}

/** 画像 1 枚を解析する仕事。手順は [BackgroundAnalysis] にある。 */
class AnalysisWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
  override suspend fun doWork(): Result {
    val documentUri = inputData.getString(KEY_DOCUMENT_URI) ?: return Result.failure()
    val mode = inputData.getString(KEY_MODE)?.let { name -> AnalysisMode.entries.firstOrNull { it.name == name } }
    val analysis = applicationContext.appContainer.backgroundAnalysis
    return when (analysis.run(id.toString(), documentUri, mode ?: AnalysisMode.New, runAttemptCount)) {
      BackgroundAnalysisResult.Done -> Result.success()
      BackgroundAnalysisResult.Failed -> Result.failure()
      BackgroundAnalysisResult.RetryWhenConnected -> Result.retry()
    }
  }

  companion object {
    const val KEY_DOCUMENT_URI = "document_uri"
    const val KEY_MODE = "mode"
  }
}
