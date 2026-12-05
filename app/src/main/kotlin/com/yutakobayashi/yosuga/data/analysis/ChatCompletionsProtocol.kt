package com.yutakobayashi.yosuga.data.analysis

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Chat Completions の要求本文の組み立てと、応答の読み取り。指示文とスキーマは [CardReading] のものを詰める。 */
internal object ChatCompletionsProtocol {
  private val responseJson = Json { ignoreUnknownKeys = true }

  /** [images] は 1 枚か、表と裏の 2 枚（ADR 0014）。1 つの user メッセージに順に並べる。 */
  fun requestBody(model: String, images: List<AnalysisImage>): String =
    buildJsonObject {
        put("model", model)
        putJsonArray("messages") {
          addJsonObject {
            put("role", "system")
            put("content", CardReading.instructions(images.size))
          }
          addJsonObject {
            put("role", "user")
            putJsonArray("content") {
              for (image in images) {
                addJsonObject {
                  put("type", "image_url")
                  putJsonObject("image_url") { put("url", CardReading.dataUrl(image)) }
                }
              }
            }
          }
        }
        putJsonObject("response_format") {
          put("type", "json_schema")
          putJsonObject("json_schema") {
            put("name", CardReading.SCHEMA_NAME)
            put("strict", true)
            put("schema", CardReading.schema)
          }
        }
      }
      .toString()

  /**
   * 応答本文から名刺の一覧を取り出す。期待した形でなければ `null` を返す。
   *
   * 拒否（`refusal`）や、出力の上限で打ち切られた応答（`finish_reason = length`）も期待した形ではない。
   */
  fun parseResponse(body: String): List<ReadCard>? =
    try {
      val choice = responseJson.decodeFromString<ChatCompletion>(body).choices.singleOrNull()
      val content = choice?.message?.content
      if (choice == null || content == null || choice.message.refusal != null || choice.finishReason == "length") {
        null
      } else {
        CardReading.parseCards(content)
      }
    } catch (_: SerializationException) {
      null
    } catch (_: IllegalArgumentException) {
      null
    }

  @Serializable
  private data class ChatCompletion(val choices: List<Choice>)

  @Serializable
  private data class Choice(
    val message: Message,
    @SerialName("finish_reason") val finishReason: String? = null,
  )

  @Serializable
  private data class Message(val content: String? = null, val refusal: String? = null)
}
