package com.yutakobayashi.yosuga.data.analysis

import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** 解析が読み取った名刺 1 件分の項目。値は応答の文字列のままで、空の値もここでは落とさない。 */
@Serializable
data class ReadCard(
  val fn: String?,
  @SerialName("fn_alt") val fnAlt: String?,
  val n: String?,
  val org: String?,
  @SerialName("org_alt") val orgAlt: String?,
  @SerialName("org_unit") val orgUnit: String?,
  val title: String?,
  val tel: List<String>,
  @SerialName("tel_cell") val telCell: List<String>,
  val fax: List<String>,
  val email: List<String>,
  val adr: String?,
  val url: List<String>,
  val social: List<ReadSocialProfile>,
  val note: String?,
)

/** 名刺に印字された SNS のアカウント。サービス名が印字されていなければ [service] は `null`（ADR 0011）。 */
@Serializable
data class ReadSocialProfile(val service: String?, val value: String)

/** `json_schema` の応答形式で受け取る本体。 */
@Serializable
private data class ReadCards(val cards: List<ReadCard>)

/**
 * 名刺の読み取りで、どのプロトコルでも同じにする指示文・スキーマ・本体の読み取り。
 *
 * 各解析クライアントは、ここにある値を自分のプロトコルの要求本文に詰めるだけにする（ADR 0007）。
 */
object CardReading {
  const val SCHEMA_NAME = "business_cards"

  const val INSTRUCTIONS =
    "You read business cards in a photo. Return one element in `cards` for every business card " +
      "visible in the image, including cards that are partly visible. Copy text exactly as printed: " +
      "do not translate, guess, complete or normalize values. Use null for a property that is not " +
      "printed and an empty array when there is no number or email of that kind. If no business card is visible, " +
      "return an empty `cards` array. Property names follow vCard 4.0. `fn` is the person's name as " +
      "printed in the largest type on the card. `fn_alt` is the same person's name when it is also " +
      "printed in a different script (for example kanji and Latin letters); use null if it is not. " +
      "Copy both as printed: do not transliterate a name into another script or guess either value. " +
      "`n` is the name in `fn` split into the five vCard N components, separated by semicolons: " +
      "family name;given name;additional names;honorific prefixes;honorific suffixes. Keep every semicolon " +
      "and leave a component empty when the card has none, for example `山田;太郎;;;` for 山田 太郎 and " +
      "`Yamada;Taro;;;` for Taro Yamada. Use the same script as `fn`. Split only where the card shows the " +
      "boundary, by a space in `fn` or by the spelling in `fn_alt`; if you cannot tell where the family " +
      "name ends, use null for `n`. " +
      "`org` is the organization name as printed in the largest type, `org_alt` is the same organization's " +
      "name when it is also printed in a different script or language (for example Japanese and English), " +
      "otherwise null, and `org_unit` is the department or division printed with it; " +
      "`title` is only the job title. `tel_cell` holds phone numbers labelled as mobile (for example " +
      "Mobile, Cell, M, 携帯), `fax` holds numbers labelled as fax (for example FAX, F), and `tel` holds " +
      "every other phone number. Decide the kind only from a printed label and copy each number without it. " +
      "`url` holds every website address printed. `social` holds social media accounts: `value` is the " +
      "handle or profile URL as printed, and `service` is the service name (for example X, Instagram, " +
      "LinkedIn, GitHub) when its name or logo is printed next to it, otherwise null. Put a social media " +
      "profile URL in `social`, not in `url`. `email` holds every email address printed. `adr` is the postal " +
      "address as printed, on one line, including the postal code. `note` holds printed text about the " +
      "person that fits no other property, such as qualifications, achievements, interests or a slogan. " +
      "Write one line per printed heading in the form `heading: item, item`, or one line per item when " +
      "there is no heading. Do not repeat in `note` a value that is already in another property, and do " +
      "not add text that is not printed. Use null for `note` when there is nothing of that kind."

  /**
   * 2 枚の画像を送るときに [INSTRUCTIONS] へ足す文（ADR 0014）。2 枚は同じ名刺の表と裏で、同じ人の情報は
   * 1 件の候補にまとめるよう伝える。
   */
  const val TWO_SIDED_INSTRUCTIONS =
    " The images are the front and the back of the same business card, in that order. Treat them as one " +
      "card: combine what is printed about the same person on either side into one element of `cards`, " +
      "and do not return a separate element for the back."

  /** 送る画像の枚数に合わせた指示文。表と裏の 2 枚なら [TWO_SIDED_INSTRUCTIONS] を足す。 */
  fun instructions(imageCount: Int): String {
    require(imageCount in 1..MAX_IMAGES) { "A request carries one image or the front and back of one card" }
    return if (imageCount == 1) INSTRUCTIONS else INSTRUCTIONS + TWO_SIDED_INSTRUCTIONS
  }

  /** 1 回の要求に載せる画像の上限。両面の名刺の表と裏。 */
  const val MAX_IMAGES = 2

  /**
   * 指示文と出力スキーマの識別子。どちらかを変えると変わる（ADR 0017）。
   *
   * 解析の由来として記録し、どの版の指示で読んだ名刺かを後から見分けられるようにする。手で上げる番号にしないのは、
   * 上げ忘れると、違う指示で読んだ名刺が同じ版に見えるためである。
   */
  val VERSION: String by lazy {
    val text = listOf(INSTRUCTIONS, TWO_SIDED_INSTRUCTIONS, cardsSchema().toString()).joinToString("\u0000")
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
  }

  /** `json_schema` の厳格モードに合わせ、未知のキーや欠けたキーを応答不正として扱う。 */
  private val payloadJson = Json { ignoreUnknownKeys = false }

  /** 厳格モード（`strict: true`）で渡す JSON Schema。 */
  val schema: JsonObject by lazy { cardsSchema() }

  /** [image] を要求本文に埋め込む `data:` URL。 */
  fun dataUrl(image: AnalysisImage): String =
    "data:${image.mimeType};base64,${Base64.getEncoder().encodeToString(image.bytes)}"

  /** モデルが返した本体（`{"cards": [...]}`）を読む。スキーマに合わなければ `null` を返す。 */
  fun parseCards(payload: String): List<ReadCard>? =
    try {
      payloadJson.decodeFromString<ReadCards>(payload).cards
    } catch (_: SerializationException) {
      null
    } catch (_: IllegalArgumentException) {
      null
    }

  private fun cardsSchema(): JsonObject {
    val nullableString = buildJsonObject { put("type", JsonArray(listOf(JsonPrimitive("string"), JsonPrimitive("null")))) }
    val stringArray = buildJsonObject {
      put("type", "array")
      putJsonObject("items") { put("type", "string") }
    }
    val cardProperties =
      linkedMapOf(
        "fn" to nullableString,
        "fn_alt" to nullableString,
        "n" to nullableString,
        "org" to nullableString,
        "org_alt" to nullableString,
        "org_unit" to nullableString,
        "title" to nullableString,
        "tel" to stringArray,
        "tel_cell" to stringArray,
        "fax" to stringArray,
        "email" to stringArray,
        "adr" to nullableString,
        "url" to stringArray,
        "social" to
          buildJsonObject {
            put("type", "array")
            putJsonObject("items") {
              put("type", "object")
              putJsonObject("properties") {
                put("service", nullableString)
                putJsonObject("value") { put("type", "string") }
              }
              put("required", buildJsonArray { add(JsonPrimitive("service")); add(JsonPrimitive("value")) })
              put("additionalProperties", false)
            }
          },
        "note" to nullableString,
      )
    val card = buildJsonObject {
      put("type", "object")
      put("properties", JsonObject(cardProperties))
      put("required", JsonArray(cardProperties.keys.map(::JsonPrimitive)))
      put("additionalProperties", false)
    }
    return buildJsonObject {
      put("type", "object")
      putJsonObject("properties") {
        putJsonObject("cards") {
          put("type", "array")
          put("items", card)
        }
      }
      put("required", buildJsonArray { add(JsonPrimitive("cards")) })
      put("additionalProperties", false)
    }
  }
}
