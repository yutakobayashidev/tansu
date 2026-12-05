package com.yutakobayashi.yosuga.data.qr

import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * ML Kit のバーコードスキャンで QR コードを読む（ADR 0013）。
 *
 * モデルは Google Play 開発者サービスから取得する版を使う。取得できていない端末では `MlKitException` で
 * 失敗し、呼ぶ側は QR 無しで解析を続ける。読み取りは端末内で行い、外部へは送信しない。
 */
class MlKitQrCodeScanner : QrCodeScanner {
  override suspend fun scan(image: ByteArray): List<QrCode> {
    val bitmap = BitmapFactory.decodeByteArray(image, 0, image.size) ?: throw IOException("Unreadable image")
    val scanner = BarcodeScanning.getClient(OPTIONS)
    try {
      return scanner.process(InputImage.fromBitmap(bitmap, 0)).await().map { barcode ->
        QrCode.of(
          rawValue = barcode.rawValue,
          isContact = barcode.valueType == Barcode.TYPE_CONTACT_INFO,
          url = if (barcode.valueType == Barcode.TYPE_URL) barcode.url?.url ?: barcode.rawValue else null,
        )
      }
    } finally {
      scanner.close()
    }
  }

  private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
  }

  private companion object {
    val OPTIONS: BarcodeScannerOptions = BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
  }
}
