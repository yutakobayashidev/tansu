package com.yutakobayashi.yosuga.siwc

import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisImage
import com.yutakobayashi.yosuga.data.analysis.CardReading
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.BufferedSource

/** Responses API の要求本文の組み立てと、SSE 応答の読み取り。指示文とスキーマは [CardReading] のものを詰める。 */
internal object ResponsesProtocol {
  /**
   * 要求本文。
   *
   * 指示文は `instructions` に置き、system ロールのメッセージは送らない。`temperature` と
   * `max_output_tokens` も送らない。SIWC で受け付けるかを確かめていないため（実験記録 E1–E3）。
   * [images] は 1 枚か、表と裏の 2 枚（ADR 0014）で、1 つの user メッセージに順に並べる。
   */
  fun requestBody(model: String, images: List<AnalysisImage>): String =
    buildJsonObject {
        put("model", model)
        put("instructions", CardReading.instructions(images.size))
        putJsonArray("input") {
          addJsonObject {
            put("role", "user")
            putJsonArray("content") {
              for (image in images) {
                addJsonObject {
                  put("type", "input_image")
                  put("image_url", CardReading.dataUrl(image))
                }
              }
            }
          }
        }
        putJsonObject("text") {
          putJsonObject("format") {
            put("type", "json_schema")
            put("name", CardReading.SCHEMA_NAME)
            put("strict", true)
            put("schema", CardReading.schema)
          }
        }
        put("store", false)
        put("stream", true)
      }
      .toString()

  /**
   * SSE の応答を `response.completed` などの終端イベントまで読む。
   *
   * 本文は `response.output_text.done` の `text` から読み、無ければ `response.completed` の `output` から読む。
   * 終端イベントの前に本文が終わったら途中切断として [AnalysisFailure.Network] を返す。読み取り中の
   * [IOException] は呼び出し側で [AnalysisFailure.Network] になる。ストリームの途中で届いた `response.failed` や
   * `error` は、ストリームが始まる前のエラー本文と同じ [failureFor] で分類する。
   *
   * @throws IOException 応答本文を読めなかった。
   */
  fun readStream(source: BufferedSource, diagnostics: ResponsesDiagnostics): AnalysisClientResult {
    val stream = StreamState(diagnostics)
    val data = mutableListOf<String>()
    while (true) {
      val line = source.readUtf8Line()
      if (line == null || line.isEmpty()) {
        if (data.isNotEmpty()) {
          stream.accept(data.joinToString("\n"))?.let { return it }
          data.clear()
        }
        if (line == null) return AnalysisClientResult.Failed(AnalysisFailure.Network)
        continue
      }
      // `event:` の名前は `data` の `type` と同じなので読まない。`:` で始まる行はコメント。
      if (line.startsWith("data:")) data += line.removePrefix("data:").removePrefix(" ")
    }
  }

  /**
   * ストリームが始まる前に返った 2xx でない応答を、共通の失敗分類に写す。
   *
   * 本文は `{"error": {"code": ...}}` の形とは限らない。`{"detail": "..."}` の文字列は診断用の文で、分類には使わない。
   */
  fun errorResponseFailure(statusCode: Int, body: String, diagnostics: ResponsesDiagnostics): AnalysisFailure {
    val error = parseObject(body)?.let { errorObject(it) ?: errorObject(it["error"]) ?: errorObject(it["detail"]) }
    return failureFor(statusCode, error, diagnostics)
  }

  /**
   * 失敗を共通の分類に写す（ADR 0007）。対応は公式の Errors and recovery に合わせる（2026-12-03 照合）。
   *
   * エラーコードを先に見て、コードが無いか対応の決まっていないコードなら HTTP 状態で決める。ストリームの途中で
   * 届いた失敗には HTTP 状態が無い（[statusCode] が `null`）ので、知らないコードは [AnalysisFailure.InvalidResponse] になる。
   * どの分類でも自動では送り直さない。
   */
  private fun failureFor(statusCode: Int?, error: JsonObject?, diagnostics: ResponsesDiagnostics): AnalysisFailure {
    val code = error?.string("code")
    if (code == UNSUPPORTED_CAPABILITY) diagnostics.unsupportedCapability(error.string("param"))
    return code?.let(::failureForCode)
      ?: when (statusCode) {
        401 -> AnalysisFailure.ReauthenticationRequired
        // 地域などのポリシーによる拒否。付与スコープの不足とは限らず、サインインし直しても直らない。
        403 -> AnalysisFailure.Restricted
        429 -> AnalysisFailure.RateLimited
        503 -> AnalysisFailure.TemporarilyUnavailable
        else -> AnalysisFailure.InvalidResponse
      }
  }

  private fun failureForCode(code: String): AnalysisFailure? =
    when {
      code == "subscription_sharing_usage_limit_exceeded" -> AnalysisFailure.UsageLimitReached
      code == "subscription_sharing_usage_unavailable" || code == "subscription_sharing_user_unavailable" ->
        AnalysisFailure.TemporarilyUnavailable
      code == "subscription_sharing_user_not_eligible" -> AnalysisFailure.AccountNotEligible
      code == "subscription_sharing_invalid_user" -> AnalysisFailure.ReauthenticationRequired
      // 送った入力・モデルなどを受け付けなかった。同じ本文を送り直しても通らない。
      code == UNSUPPORTED_CAPABILITY -> AnalysisFailure.InvalidResponse
      code == "subscription_sharing_route_not_supported" || code.startsWith("chatpass_v2_") -> AnalysisFailure.Restricted
      else -> null
    }

  private const val UNSUPPORTED_CAPABILITY = "subscription_sharing_unsupported_capability"

  private class StreamState(private val diagnostics: ResponsesDiagnostics) {
    private val texts = mutableListOf<String>()
    private var refused = false

    /** イベント 1 件を読む。終端イベントなら結果を返し、続きを読むなら `null` を返す。 */
    fun accept(data: String): AnalysisClientResult? {
      val event = parseObject(data) ?: return invalid()
      return when (event.string("type")) {
        "response.output_text.done" -> {
          texts += event.string("text") ?: return invalid()
          null
        }
        "response.refusal.delta",
        "response.refusal.done" -> {
          refused = true
          null
        }
        "response.completed" -> complete(event["response"] as? JsonObject)
        "response.failed" -> failed(errorObject((event["response"] as? JsonObject)?.get("error")))
        "error" -> failed(event)
        "response.incomplete" -> invalid()
        else -> null
      }
    }

    private fun complete(response: JsonObject?): AnalysisClientResult {
      val outputs = response?.let(::outputTexts) ?: OutputTexts(emptyList(), refused = false)
      if (refused || outputs.refused) return invalid()
      val text = (texts.takeIf { it.isNotEmpty() } ?: outputs.texts).singleOrNull() ?: return invalid()
      val cards = CardReading.parseCards(text) ?: return invalid()
      return AnalysisClientResult.Read(cards)
    }

    private fun failed(error: JsonObject?): AnalysisClientResult =
      AnalysisClientResult.Failed(failureFor(statusCode = null, error, diagnostics))

    private fun invalid() = AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse)
  }

  private class OutputTexts(val texts: List<String>, val refused: Boolean)

  /** `response.output[]` のメッセージから `output_text` を集める。`refusal` があれば拒否として印を付ける。 */
  private fun outputTexts(response: JsonObject): OutputTexts {
    val parts =
      ((response["output"] as? JsonArray) ?: emptyList<JsonElement>())
        .mapNotNull { it as? JsonObject }
        .filter { it.string("type") == "message" }
        .flatMap { (it["content"] as? JsonArray) ?: emptyList<JsonElement>() }
        .mapNotNull { it as? JsonObject }
    return OutputTexts(
      texts = parts.filter { it.string("type") == "output_text" }.mapNotNull { it.string("text") },
      refused = parts.any { it.string("type") == "refusal" },
    )
  }

  private val json = Json { ignoreUnknownKeys = true }

  private fun parseObject(text: String): JsonObject? =
    try {
      json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
      null
    } catch (_: IllegalArgumentException) {
      null
    }

  /** `code` を持つエラーのオブジェクト。 */
  private fun errorObject(element: JsonElement?): JsonObject? = (element as? JsonObject)?.takeIf { it.string("code") != null }

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}

/** 開発者向けに残す診断。利用者には見せない。 */
fun interface ResponsesDiagnostics {
  /** `subscription_sharing_unsupported_capability` が返った。[param] は受け付けられなかった項目（`error.param`）。 */
  fun unsupportedCapability(param: String?)
}
