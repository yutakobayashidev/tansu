package com.yutakobayashi.yosuga.data.capture

import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** スキャナが返した 1 ページ。開くと JPEG を読める。 */
fun interface CapturedPage {
  /** 呼び出し側が閉じる。 */
  fun open(): InputStream
}

/**
 * 撮影した画像をフォルダに保存するときのファイル名（ADR 0014）。
 *
 * 1 ページ目（表）が `yosuga-<撮影日時>-1.jpg`、2 ページ目（裏）が `-2.jpg`。
 */
object CaptureFileNames {
  private val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

  fun of(takenAt: LocalDateTime, pageCount: Int): List<String> {
    val stamp = TIMESTAMP.format(takenAt)
    return (1..pageCount).map { page -> "yosuga-$stamp-$page.jpg" }
  }

  /** 後から足した裏（ADR 0016）の名前。表とは別の日時になるので、裏だと分かる `-2` を付ける。 */
  fun backOf(takenAt: LocalDateTime): String = "yosuga-${TIMESTAMP.format(takenAt)}-2.jpg"
}
