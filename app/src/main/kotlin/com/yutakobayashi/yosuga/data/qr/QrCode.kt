package com.yutakobayashi.yosuga.data.qr

/**
 * 名刺画像から読んだ QR コード 1 つ（ADR 0013）。
 *
 * 値の種類は ML Kit の判定（`Barcode.valueType`）に従う。連絡先と URL 以外は使わないので、種類を区別しない。
 */
sealed interface QrCode {
  /** vCard か MECARD の連絡先。[rawValue] は QR に入っていた文字列そのもの。 */
  data class Contact(val rawValue: String) : QrCode

  data class Url(val url: String) : QrCode

  /** テキスト・Wi-Fi など、名刺の項目に使わない値。 */
  data object Other : QrCode

  companion object {
    /**
     * ML Kit が連絡先と判定しなかった値でも、vCard か MECARD の形をしていれば連絡先として扱う。
     *
     * @param isContact ML Kit が連絡先（`TYPE_CONTACT_INFO`）と判定した。
     * @param url ML Kit が URL（`TYPE_URL`）と判定したときの URL。
     */
    fun of(rawValue: String?, isContact: Boolean, url: String?): QrCode {
      val raw = rawValue.orEmpty()
      return when {
        isContact || ContactQrParser.isContact(raw) -> Contact(raw)
        !url.isNullOrBlank() -> Url(url)
        else -> Other
      }
    }
  }
}

/**
 * 名刺画像の QR コードを端末内で読む。
 *
 * 外部へは送信しない。読めなかった・使えないときは例外を投げてよく、呼ぶ側は QR 無しで解析を続ける。
 */
fun interface QrCodeScanner {
  /** [image] は解析に送る画像のバイト列。QR コードが無ければ空のリストを返す。 */
  suspend fun scan(image: ByteArray): List<QrCode>

  companion object {
    /** QR を読まない。 */
    val NONE = QrCodeScanner { emptyList() }
  }
}
