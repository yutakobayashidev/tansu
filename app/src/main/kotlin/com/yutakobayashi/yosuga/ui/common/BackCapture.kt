package com.yutakobayashi.yosuga.ui.common

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.capture.CapturedPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 裏を足せなかった理由（ADR 0016）。 */
enum class BackAdditionFailure {
  /** フォルダに書き込む権限が無い。 */
  NotWritable,

  /** フォルダに元の画像が無い。 */
  OriginalMissing,

  /** スキャナを開けなかった。 */
  ScanFailed,

  /** 裏を保存できなかった。 */
  Failed;

  @StringRes
  fun message(): Int =
    when (this) {
      NotWritable -> R.string.back_add_not_writable
      OriginalMissing -> R.string.back_add_original_missing
      ScanFailed -> R.string.capture_scan_failed
      Failed -> R.string.back_add_failed
    }
}

/**
 * 裏を 1 ページだけ撮るスキャナを開く関数を返す（ADR 0016）。
 *
 * 撮ったら [onCaptured] を、スキャナを開けなければ [onFailed] を呼ぶ。撮らずに閉じたら何も呼ばない。
 * 使えない端末では、返した関数を呼んでも [onFailed] になる。ボタンは [canCaptureBack] が真のときだけ出す。
 */
@Composable
fun rememberBackCapture(onCaptured: (CapturedPage) -> Unit, onFailed: () -> Unit): () -> Unit {
  val scanner = LocalContext.current.appContainer.documentScanner
  val activity = LocalActivity.current
  val scope = rememberCoroutineScope()
  val launcher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
      val pages = if (result.resultCode == Activity.RESULT_OK) scanner.pages(result.data) else emptyList()
      pages.firstOrNull()?.let(onCaptured)
    }
  return {
    scope.launch {
      try {
        val intent = scanner.scanIntent(checkNotNull(activity), pageLimit = 1)
        launcher.launch(IntentSenderRequest.Builder(intent).build())
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        onFailed()
      }
    }
  }
}

/** この端末で裏を撮れそうか。スキャナを使えない端末では「裏を撮って解析」を出さない。 */
@Composable
fun canCaptureBack(): Boolean = LocalContext.current.appContainer.documentScanner.isAvailable()
