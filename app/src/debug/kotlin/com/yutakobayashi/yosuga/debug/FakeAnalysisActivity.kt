package com.yutakobayashi.yosuga.debug

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.yutakobayashi.yosuga.MainActivity
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.analysis.AnalysisClient
import com.yutakobayashi.yosuga.data.analysis.AnalysisClientProvider
import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.ReadCard
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod
import com.yutakobayashi.yosuga.data.qr.QrCode
import com.yutakobayashi.yosuga.data.qr.QrCodeScanner
import kotlinx.coroutines.launch

/**
 * 解析クライアントを、HTTP を使わず固定の読み取り結果を返す偽物に差し替える。debug ビルド専用。
 *
 * レビュー画面のタップ数（AC19）を E2E で測るために使う。接続先の設定が未完了なら、
 * 架空の値で埋めて解析ボタンを押せるようにする。差し替えはプロセスが終わるまで続くので、
 * 終わったらアプリを開き直す（`MainActivity` を起動する）。Maestro の `launchApp` は
 * プロセスを止めるため、この deep link の後には使わない。
 *
 * ```
 * adb shell am start -W -a android.intent.action.VIEW \
 *   -d 'yosuga-debug://fake-analysis?fixture=three-people'
 * ```
 *
 * `fixture` は `three-people`（3 人）、`needs-attention`（`FN` 空と形式不正の `EMAIL`）、
 * `same-fn`（`FN` が一致する 2 人）、`no-card`（該当なし）、`alternate-script`（氏名を漢字とローマ字で併記した 1 人）、
 * `qr-card`（`.maestro/fixtures/qr/card-qr.jpg` の読み取り。`EMAIL` を読み違え、携帯と URL を落とした 1 人）、
 * `demo-ja`・`demo-en`（README の画面写真用。項目をひととおり埋めた 1 人）。
 * QR コードの読み取りは差し替えないので、`qr-card` は QR 入りの画像と組み合わせると QR の値が重なる。
 *
 * `qr=card-qr` を足すと、QR コードの読み取りも ML Kit を使わず、`card-qr.jpg` の QR と同じ vCard を返す偽物にする。
 * ML Kit のモデルを取得できない端末（Google Play ストアの無いエミュレータなど）で、QR の印を確かめるのに使う。
 * 付けなければ ML Kit で読む。
 * 値はすべて架空。
 *
 * `fixture` の代わりに `failure` を渡すと、読み取り結果ではなくその失敗を返す。値は `usage-limit`（利用上限）、
 * `plan-unavailable`（プラン未有効）、`reauthentication`（再サインインが必要）。失敗の案内（AC25）を確かめるのに使う。
 */
class FakeAnalysisActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val fixture = intent.data?.getQueryParameter("fixture")
    val failure = intent.data?.getQueryParameter("failure")
    val qr = intent.data?.getQueryParameter("qr")
    val name = failure ?: fixture
    lifecycleScope.launch {
      val result = runCatching {
        install(
          if (failure != null) {
            AnalysisClientResult.Failed(requireNotNull(FAILURES[failure]) { "Unknown failure: $failure" })
          } else {
            AnalysisClientResult.Read(requireNotNull(FIXTURES[fixture]) { "Unknown fixture: $fixture" })
          },
          qr?.let { requireNotNull(QR_FIXTURES[it]) { "Unknown QR fixture: $it" } },
        )
      }
      result.exceptionOrNull()?.let { Log.e(TAG, "Failed to install fake analysis $name", it) }
      if (result.isSuccess) {
        Log.i(TAG, "Installed fake analysis $name")
        startActivity(
          Intent(this@FakeAnalysisActivity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
      }
      setResult(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED)
      finish()
    }
  }

  private suspend fun install(analysisResult: AnalysisClientResult, qrCodes: List<QrCode>?) {
    val container = appContainer
    val settings = container.byoSettingsRepository
    if (!settings.summary.value.isComplete) {
      settings.save(baseUrl = "https://api.example.invalid/v1", model = "fake-model", apiKey = "sk-fake")
    }
    // SIWC を選んでいてもレビュー画面の解析ボタンを押せるよう、設定を済ませた BYO を選ぶ。
    container.authMethodSelection.select(ByoAuthMethod.ID)
    container.analysisClientOverride = AnalysisClientProvider { AnalysisClient { analysisResult } }
    container.qrCodeScannerOverride = qrCodes?.let { codes -> QrCodeScanner { codes } }
  }

  private companion object {
    const val TAG = "YosugaFakeAnalysis"

    fun card(fn: String?, org: String? = null, email: List<String> = emptyList(), fnAlt: String? = null) =
      ReadCard(
        fn = fn,
        fnAlt = fnAlt,
        n = null,
        org = org,
        orgAlt = null,
        orgUnit = null,
        title = null,
        tel = emptyList(),
        telCell = emptyList(),
        fax = emptyList(),
        email = email,
        adr = null,
        url = emptyList(),
        social = emptyList(),
        note = null,
      )

    val FIXTURES =
      mapOf(
        "three-people" to
          listOf(
            card("山田 太郎", "株式会社サンプル商事", listOf("taro.yamada@example.co.jp")),
            card("Jane Doe", "Example Widgets Inc.", listOf("jane.doe@example.com")),
            card("佐藤 花子", "架空大学"),
          ),
        "needs-attention" to
          listOf(card("", "株式会社サンプル商事"), card("鈴木 一郎", "株式会社サンプル商事", listOf("ichiro.suzuki@@example"))),
        "same-fn" to listOf(card("山田 太郎", "株式会社サンプル商事"), card("山田 太郎", "架空大学")),
        "no-card" to emptyList(),
        "alternate-script" to listOf(card("検証 花子", "株式会社見本システムズ", fnAlt = "Hanako Kensho")),
        "qr-card" to
          listOf(
            card("検証 花子", "株式会社見本システムズ", listOf("hanako.kensh0@example.com"), fnAlt = "Hanako Kensho")
          ),
        // README の画面写真用。`.maestro/fixtures/demo/` の card-a.jpg と card-b.jpg の内容に合わせる。
        "demo-ja" to
          listOf(
            card("山田 太郎", "株式会社サンプル商事", listOf("taro.yamada@example.co.jp"), fnAlt = "Taro Yamada")
              .copy(
                orgUnit = "営業部",
                title = "部長",
                tel = listOf("03-0000-0000"),
                telCell = listOf("090-0000-0000"),
                adr = "〒100-0000 東京都千代田区架空町1-2-3 サンプルビル5F",
                url = listOf("www.example.co.jp"),
              )
          ),
        "demo-en" to
          listOf(
            card("Jane Doe", "Example Widgets Inc.", listOf("jane.doe@example.com"))
              .copy(
                orgUnit = "Product",
                title = "Product Manager",
                tel = listOf("+1 555 0100"),
                adr = "123 Example Street, Springfield",
                url = listOf("example.com"),
              )
          ),
      )

    /** `.maestro/fixtures/qr/card-qr.jpg` の QR に入っている vCard。 */
    val QR_FIXTURES =
      mapOf(
        "card-qr" to
          listOf(
            QrCode.Contact(
              listOf(
                  "BEGIN:VCARD",
                  "VERSION:3.0",
                  "FN:検証 花子",
                  "N:検証;花子;;;",
                  "ORG:株式会社見本システムズ;開発部",
                  "TITLE:主任",
                  "TEL;TYPE=work,voice:03-0000-0000",
                  "TEL;TYPE=cell:090-0000-0000",
                  "EMAIL:hanako.kensho@example.com",
                  "URL:https://example.com/",
                  "END:VCARD",
                )
                .joinToString("\r\n")
            )
          )
      )

    val FAILURES =
      mapOf(
        "usage-limit" to AnalysisFailure.UsageLimitReached,
        "temporarily-unavailable" to AnalysisFailure.TemporarilyUnavailable,
        "account-not-eligible" to AnalysisFailure.AccountNotEligible,
        "restricted" to AnalysisFailure.Restricted,
        "reauthentication" to AnalysisFailure.ReauthenticationRequired,
      )
  }
}
