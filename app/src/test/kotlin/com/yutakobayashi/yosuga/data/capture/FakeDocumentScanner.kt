package com.yutakobayashi.yosuga.data.capture

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import java.io.ByteArrayInputStream

/** ML Kit を使わないスキャナ。[available] で端末が対応しているかを決める。 */
class FakeDocumentScanner(var available: Boolean = true) : DocumentScanner {
  override fun isAvailable(): Boolean = available

  override suspend fun scanIntent(activity: Activity, pageLimit: Int): IntentSender =
    if (available) error("テストでは撮影画面を開かない") else throw ScannerUnavailableException()

  override fun pages(result: Intent?): List<CapturedPage> = emptyList()
}

/** 中身が [bytes] のページ。 */
fun fakePage(bytes: ByteArray) = CapturedPage { ByteArrayInputStream(bytes) }
