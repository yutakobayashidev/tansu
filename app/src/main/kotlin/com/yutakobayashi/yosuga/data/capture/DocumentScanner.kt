package com.yutakobayashi.yosuga.data.capture

import android.app.Activity
import android.app.ActivityManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.documentscanner.GmsDocumentScanner
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.FileNotFoundException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** この端末ではドキュメントスキャナを使えない（Google Play 開発者サービスが無い、RAM が足りないなど）。 */
class ScannerUnavailableException(cause: Throwable? = null) : Exception(cause)

/**
 * 名刺を撮るドキュメントスキャナ（ADR 0014）。テストで偽の実装に差し替えられるよう、ML Kit はここに閉じ込める。
 */
interface DocumentScanner {
  /** この端末でスキャナを使えそうか。`false` ならホーム画面に「撮影」を出さない。 */
  fun isAvailable(): Boolean

  /**
   * スキャナの撮影画面を開く [IntentSender] を返す。
   *
   * 使えない端末なら [ScannerUnavailableException]。
   *
   * @param pageLimit 撮れるページ数の上限。表と裏を撮るときは 2、裏だけを後から足すときは 1（ADR 0016）。
   */
  suspend fun scanIntent(activity: Activity, pageLimit: Int = MAX_PAGES): IntentSender

  /** 撮影画面の結果から、撮ったページを撮った順に返す。1 ページ目が表、2 ページ目が裏。 */
  fun pages(result: Intent?): List<CapturedPage>

  companion object {
    /** 1 回の撮影で撮れるページ数の上限。表と裏。 */
    const val MAX_PAGES = 2
  }
}

class MlKitDocumentScanner(private val context: Context) : DocumentScanner {
  private fun client(pageLimit: Int): GmsDocumentScanner =
    GmsDocumentScanning.getClient(
      GmsDocumentScannerOptions.Builder()
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        // 上限であり下限ではない。表だけ撮って完了すれば片面として扱う。
        .setPageLimit(pageLimit)
        .setGalleryImportAllowed(false)
        // SCANNER_MODE_FULL の汚れや影を消す処理は、印字を消してしまうおそれがあるので使わない。
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_BASE_WITH_FILTER)
        .build()
    )

  override fun isAvailable(): Boolean {
    val playServices = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
    if (playServices != ConnectionResult.SUCCESS) return false
    val activityManager = context.getSystemService(ActivityManager::class.java) ?: return false
    val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
    return memory.totalMem >= MIN_TOTAL_MEMORY_BYTES
  }

  override suspend fun scanIntent(activity: Activity, pageLimit: Int): IntentSender = suspendCancellableCoroutine { continuation ->
    client(pageLimit.coerceIn(1, DocumentScanner.MAX_PAGES))
      .getStartScanIntent(activity)
      .addOnSuccessListener { continuation.resume(it) }
      .addOnFailureListener { e ->
        val unsupported = e is MlKitException && e.errorCode == MlKitException.UNSUPPORTED
        continuation.resumeWithException(if (unsupported) ScannerUnavailableException(e) else e)
      }
  }

  override fun pages(result: Intent?): List<CapturedPage> {
    val pages = GmsDocumentScanningResult.fromActivityResultIntent(result)?.pages.orEmpty()
    val resolver: ContentResolver = context.contentResolver
    return pages.map { page ->
      CapturedPage { resolver.openInputStream(page.imageUri) ?: throw FileNotFoundException(page.imageUri.toString()) }
    }
  }

  private companion object {
    /** ML Kit のドキュメントスキャナは RAM が 1.7GB 未満の端末では使えない。 */
    const val MIN_TOTAL_MEMORY_BYTES = 1_700_000_000L
  }
}
