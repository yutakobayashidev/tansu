package com.yutakobayashi.yosuga.data.analysis

import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.qr.QrCode
import com.yutakobayashi.yosuga.data.qr.QrCodeScanner
import com.yutakobayashi.yosuga.data.qr.QrOverlay
import com.yutakobayashi.yosuga.domain.AnalysisProvenance
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.SocialProfile
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface AnalysisRunResult {
  /**
   * 読み取り結果を記録し、解析は `確認待ち` になった。候補が 0 件なら該当なし。
   *
   * [candidates] は QR コードの値を重ねた後のもので、QR から読んだ値の印（[Candidate.qrValues]）を持つ。
   */
  data class Read(val candidates: List<Candidate>) : AnalysisRunResult

  /** 解析は `失敗` になった。 */
  data class Failed(val failure: AnalysisFailure) : AnalysisRunResult

  /** 設定が未完了で、解析を始めなかった。解析の状態は変えない。 */
  data object NotConfigured : AnalysisRunResult
}

/**
 * 名刺画像 1 枚、または両面の名刺の表と裏の 2 枚を解析し、結果を [CardRepository] に記録する。
 *
 * 解析クライアントは、設定済みの認証方式から [clientProvider] 経由で受け取る。資格情報の型やプロトコルは
 * 参照しない（ADR 0007）。1 回の [run] で HTTP リクエストを高々 1 回だけ送る。自動リトライはしない。
 * 再試行は、利用者の操作で `失敗` の解析に対してもう一度 [run] を呼ぶことで行う。
 *
 * 表に組になった裏があり、その裏を取り込み済みなら、表と裏をこの順に 1 回の要求で送る（ADR 0014）。
 * 解析・候補・名刺は表の名刺画像に結び付ける。
 *
 * 送信の前に、送る画像それぞれの QR コードを [qrCodeScanner] で端末内で読み、読み取り結果に重ねる（ADR 0013）。
 * QR を読めなくても解析は続ける。
 */
class AnalysisRunner(
  private val repository: CardRepository,
  private val clientProvider: AnalysisClientProvider,
  private val imagePreparer: AnalysisImagePreparer = AnalysisImagePreparer(),
  private val qrCodeScanner: QrCodeScanner = QrCodeScanner.NONE,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  /**
   * `未解析` または `失敗` の解析を実行する。[again] が真なら、`確認待ち`・`完了` の解析もやり直す（ADR 0016）。
   */
  suspend fun run(sourceImage: ContentHash, again: Boolean = false): AnalysisRunResult {
    val client = clientProvider.analysisClient() ?: return AnalysisRunResult.NotConfigured
    val image = checkNotNull(repository.sourceImage(sourceImage)) { "Source image $sourceImage is missing" }
    val sides = listOfNotNull(image, repository.backImage(sourceImage))
    // 状態の書き込みは取り消さない。`解析中` にした直後や結果を記録する直前に取り消されても、
    // `解析中` のまま残さない（残ると、プロセスを始め直すまで解析し直せない）。
    withContext(NonCancellable) { repository.startAnalysis(sourceImage, again) }
    var qrCodes = emptyList<QrCode>()
    val result =
      try {
        val prepared = withContext(ioDispatcher) { sides.map { prepare(repository.file(it).readBytesOrNull()) } }
        if (prepared.any { it == null }) {
          AnalysisClientResult.Failed(AnalysisFailure.UnreadableImage)
        } else {
          val images = prepared.filterNotNull()
          qrCodes = images.flatMap { scanQrCodes(it) }
          client.analyze(images)
        }
      } catch (e: Throwable) {
        // 中断や想定外の例外で `解析中` のまま残さない。
        withContext(NonCancellable) { repository.recordFailure(sourceImage) }
        throw e
      }
    return withContext(NonCancellable) {
      when (result) {
        is AnalysisClientResult.Read ->
          try {
            val candidates = QrOverlay.apply(result.cards.map { it.toCandidate(sourceImage) }, qrCodes, sourceImage)
            val provenance = AnalysisProvenance(client.model, CardReading.VERSION, clock())
            repository.recordReadResult(sourceImage, candidates, provenance)
            AnalysisRunResult.Read(candidates)
          } catch (e: Exception) {
            // 結果を記録できなかった（保存領域の不足など）。`解析中` のまま残さず、解析し直せるようにする。
            runCatching { repository.recordFailure(sourceImage) }
            throw e
          }
        is AnalysisClientResult.Failed -> {
          if (result.failure == AnalysisFailure.NotSent) {
            // 相手に何も届いていない。送る前の状態に戻し、あとで送り直せるようにする（ADR 0023）。
            repository.recordNotSent(sourceImage)
          } else {
            repository.recordFailure(sourceImage)
          }
          AnalysisRunResult.Failed(result.failure)
        }
      }
    }
  }

  /** QR コードを読む。モデルが無い・読めない・時間がかかりすぎる場合は、QR 無しとして空を返す。 */
  private suspend fun scanQrCodes(image: AnalysisImage): List<QrCode> =
    try {
      withContext(ioDispatcher) { withTimeoutOrNull(QR_SCAN_TIMEOUT_MILLIS) { qrCodeScanner.scan(image.bytes) } }.orEmpty()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      emptyList()
    }

  private fun prepare(bytes: ByteArray?): AnalysisImage? = bytes?.let(imagePreparer::prepare)

  private fun java.io.File.readBytesOrNull(): ByteArray? =
    try {
      readBytes()
    } catch (_: IOException) {
      null
    }

  private companion object {
    /** QR の読み取りを待つ上限。モデルの取得待ちなどで解析の送信を遅らせすぎない。 */
    const val QR_SCAN_TIMEOUT_MILLIS = 5_000L
  }
}

private fun ReadCard.toCandidate(sourceImage: ContentHash): Candidate =
  Candidate.fromRaw(
    sourceImage = sourceImage,
    fn = fn,
    details =
      CardDetails.fromRaw(
        fnAlt = fnAlt,
        // `N` は `姓;名;…` の形でなければ使わない。区切りの無い値（氏名をそのまま入れたもの）を姓として扱うと、
        // 連絡先の「姓」に氏名の全体が入る。
        n = n?.takeIf { ';' in it },
        org = org,
        orgAlt = orgAlt,
        orgUnit = orgUnit,
        title = title,
        tel = tel,
        telCell = telCell,
        fax = fax,
        email = email,
        adr = adr,
        url = url,
        social = social.mapNotNull { SocialProfile.of(it.service, it.value) },
        note = note,
      ),
  )
