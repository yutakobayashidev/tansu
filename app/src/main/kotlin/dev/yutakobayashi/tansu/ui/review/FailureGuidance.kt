package dev.yutakobayashi.tansu.ui.review

import androidx.annotation.StringRes
import dev.yutakobayashi.tansu.R
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure

/**
 * 解析が失敗したときに、利用者へ示す次の行動。
 *
 * @property message 失敗の理由と次の行動を書いた文言。
 * @property opensSettings 設定画面で直せる失敗なら `true`。案内の下に設定を開くボタンを出す。
 */
data class FailureGuidance(@StringRes val message: Int, val opensSettings: Boolean = false)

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
        AnalysisFailure.Network -> FailureGuidance(R.string.review_failed_network)
        AnalysisFailure.RateLimited -> FailureGuidance(R.string.review_failed_rate_limited)
        // 時間を置くほかに、設定で API キーの接続へ切り替えられる。
        AnalysisFailure.UsageLimitReached -> FailureGuidance(R.string.review_failed_usage_limit, opensSettings = true)
        AnalysisFailure.PlanUnavailable -> FailureGuidance(R.string.review_failed_plan_unavailable, opensSettings = true)
        AnalysisFailure.ReauthenticationRequired ->
          FailureGuidance(R.string.review_failed_reauthentication, opensSettings = true)
        AnalysisFailure.InvalidResponse -> FailureGuidance(R.string.review_failed_invalid_response)
        AnalysisFailure.UnreadableImage -> FailureGuidance(R.string.review_failed_unreadable_image)
      }
    Failure.NotConfigured -> FailureGuidance(R.string.review_failed_not_configured)
    Failure.Unknown -> FailureGuidance(R.string.review_failed_unknown)
  }
