package dev.yutakobayashi.tansu.siwc

import dev.yutakobayashi.tansu.data.analysis.AnalysisClientResult
import dev.yutakobayashi.tansu.data.analysis.AnalysisFailure
import dev.yutakobayashi.tansu.data.analysis.AnalysisImage
import dev.yutakobayashi.tansu.data.analysis.CardReading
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
   */
  fun requestBody(model: String, image: AnalysisImage): String =
    buildJsonObject {
        put("model", model)
        put("instructions", CardReading.INSTRUCTIONS)
        putJsonArray("input") {
          addJsonObject {
            put("role", "user")
            putJsonArray("content") {
              addJsonObject {
                put("type", "input_image")
                put("image_url", CardReading.dataUrl(image))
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
   * [IOException] は呼び出し側で [AnalysisFailure.Network] になる。
   *
   * @throws IOException 応答本文を読めなかった。
   */
  fun readStream(source: BufferedSource): AnalysisClientResult {
    val stream = StreamState()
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

  /** エラー本文（`{"error": {"code": ...}}` など）の SIWC 固有のコードを、共通の失敗分類に写す。 */
  fun errorCodeFailure(body: String): AnalysisFailure? =
    parseObject(body)?.let { errorCode(it) ?: errorCode(it["error"]) ?: errorCode(it["detail"]) }?.let(::failureFor)

  /**
   * SIWC 固有のエラーコードを共通の分類に写す（ADR 0007）。
   *
   * 利用上限は [AnalysisFailure.UsageLimitReached]、プラン未有効は [AnalysisFailure.PlanUnavailable] にする。
   */
  private fun failureFor(code: String): AnalysisFailure? =
    when (code) {
      "subscription_sharing_usage_limit_exceeded" -> AnalysisFailure.UsageLimitReached
      "subscription_sharing_usage_unavailable" -> AnalysisFailure.PlanUnavailable
      else -> null
    }

  private class StreamState {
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
        "response.failed" -> failed((event["response"] as? JsonObject)?.get("error"))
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

    private fun failed(error: JsonElement?): AnalysisClientResult =
      AnalysisClientResult.Failed(errorCode(error)?.let(::failureFor) ?: AnalysisFailure.InvalidResponse)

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

  private fun errorCode(element: JsonElement?): String? = (element as? JsonObject)?.string("code")

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
