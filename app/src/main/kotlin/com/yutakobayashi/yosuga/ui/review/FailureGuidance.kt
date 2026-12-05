package com.yutakobayashi.yosuga.ui.review

import androidx.annotation.StringRes
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure

/**
 * 解析が失敗したときに、利用者へ示す次の行動。
 *
 * @property message 失敗の理由と次の行動を書いた文言。
 * @property opensUsagePage ChatGPT の使用量の設定（[CHATGPT_USAGE_URL]）を開くボタンを、主な操作として出す。
 * @property opensSettings 設定画面で直せる、または別の認証方式に切り替えられる失敗なら `true`。設定を開くボタンを出す。
 */
data class FailureGuidance(
  @StringRes val message: Int,
  val opensUsagePage: Boolean = false,
  val opensSettings: Boolean = false,
)

/** ChatGPT の使用量の設定。利用上限に達したときに開く。 */
const val CHATGPT_USAGE_URL = "https://chatgpt.com/settings/usage"

/** 解析の列が覚えている理由を、案内に使う形にする。画像を読めなかった理由は、案内では区別しない。 */
fun QueuedAnalysisFailure.toFailure(): Failure =
  when (this) {
    is QueuedAnalysisFailure.Analysis -> Failure.Analysis(reason)
    QueuedAnalysisFailure.NotConfigured -> Failure.NotConfigured
    QueuedAnalysisFailure.Unavailable,
    QueuedAnalysisFailure.Unexpected,
    QueuedAnalysisFailure.Interrupted -> Failure.Unknown
  }

/**
 * 失敗の分類から案内を選ぶ。分類だけを見て選び、どの認証方式で失敗したかは見ない（ADR 0007）。
 *
 * どの失敗でも自動では再試行せず、利用者が解析ボタンを押し直す。
 */
fun Failure.guidance(): FailureGuidance =
  when (this) {
    is Failure.Analysis ->
      when (reason) {
        AnalysisFailure.Authentication -> FailureGuidance(R.string.review_failed_authentication)
        AnalysisFailure.NotSent,
        AnalysisFailure.Network -> FailureGuidance(R.string.review_failed_network)
        AnalysisFailure.RateLimited -> FailureGuidance(R.string.review_failed_rate_limited)
        // 上限が戻る時刻はエラーコードからは分からないので示さない。使用量は ChatGPT の設定で確かめてもらう。
        // 設定で API キーの接続へ切り替えることもできる。
        AnalysisFailure.UsageLimitReached ->
          FailureGuidance(R.string.review_failed_usage_limit, opensUsagePage = true, opensSettings = true)
        // 資格情報は残っている。時間を置いて、利用者が解析を押し直す。
        AnalysisFailure.TemporarilyUnavailable -> FailureGuidance(R.string.review_failed_temporarily_unavailable)
        // 同じ要求もサインインも繰り返させず、API キーの接続へ切り替える道を示す。
        AnalysisFailure.AccountNotEligible ->
          FailureGuidance(R.string.review_failed_account_not_eligible, opensSettings = true)
        // サインインし直しても直らないので、サインインには誘導しない。
        AnalysisFailure.Restricted -> FailureGuidance(R.string.review_failed_restricted, opensSettings = true)
        AnalysisFailure.ReauthenticationRequired ->
          FailureGuidance(R.string.review_failed_reauthentication, opensSettings = true)
        AnalysisFailure.PlanUsageNotAllowed ->
          FailureGuidance(R.string.review_failed_plan_usage_not_allowed, opensSettings = true)
        AnalysisFailure.InvalidResponse -> FailureGuidance(R.string.review_failed_invalid_response)
        AnalysisFailure.UnreadableImage -> FailureGuidance(R.string.review_failed_unreadable_image)
      }
    Failure.NotConfigured -> FailureGuidance(R.string.review_failed_not_configured)
    Failure.Unknown -> FailureGuidance(R.string.review_failed_unknown)
  }
