package com.yutakobayashi.yosuga.siwc.debug

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.yutakobayashi.yosuga.siwc.AccessTokenResult
import com.yutakobayashi.yosuga.siwc.SiwcSignInLauncher
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * SIWC のサインイン・更新・サインアウトを実機で確かめる debug 専用の画面。
 *
 * トークン・認可コード・client_id の値は表示しない。表示するのは状態・失敗の種類・期限の時刻だけである。
 *
 * 確認用の画面なので、文言は翻訳の対象にしない。
 */
@SuppressLint("SetTextI18n")
class SiwcDebugActivity : Activity() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private lateinit var launcher: SiwcSignInLauncher
  private lateinit var status: TextView
  private lateinit var detail: TextView

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    launcher = SiwcSignInLauncher.get(this)
    status = TextView(this).apply { textSize = 20f }
    detail = TextView(this)
    val root =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 160, 48, 48)
        addView(TextView(this@SiwcDebugActivity).apply { text = "SIWC debug"; textSize = 24f })
        addView(status)
        addView(detail)
        addView(button("サインイン") { launcher.start(this@SiwcDebugActivity) })
        addView(button("トークンを更新") { refresh() })
        addView(button("サインアウト") { launcher.signOut() })
      }
    setContentView(root)

    scope.launch {
      combine(launcher.session.state, launcher.lastResult, launcher.lastSignOutResult, ::Triple).collect {
        (state, result, signOutResult) ->
        status.text = "状態: ${state.javaClass.simpleName}"
        val expiresAt = launcher.session.accessTokenExpiresAtMillis()
        detail.text =
          buildString {
            append("直近のサインイン: ")
            append(result?.toString() ?: "なし")
            append("\n直近のサインアウト: ")
            append(signOutResult?.toString() ?: "なし")
            append("\nアクセストークンの期限: ")
            append(expiresAt?.let { DateFormat.getDateTimeInstance().format(Date(it)) } ?: "なし")
          }
      }
    }
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private fun refresh() {
    scope.launch {
      val result = launcher.session.accessToken(forceRefresh = true)
      val label =
        when (result) {
          is AccessTokenResult.Available -> "更新できた"
          else -> result.toString()
        }
      detail.append("\nトークンの更新: $label")
    }
  }

  private fun button(label: String, onClick: () -> Unit): Button =
    Button(this).apply {
      text = label
      layoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      setOnClickListener { onClick() }
    }
}
