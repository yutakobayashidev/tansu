package dev.yutakobayashi.tansu.domain

/**
 * 名刺に印字された SNS のアカウント（ADR 0011）。
 *
 * どちらも印字どおりに持ち、URL を組み立てたりサービスを推測したりしない。ハンドルからの URL は、
 * 書き出すときに決まった規則で組み立てる（`export.SocialProfileLinks`）。
 *
 * @property service サービス名（X・Instagram など）。名前かロゴが印字されていなければ `null`。
 * @property value 印字されたハンドル（`@taro` など）か URL。
 */
data class SocialProfile(val service: PropertyValue?, val value: PropertyValue) {
  companion object {
    /** 生の文字列から作る。値が空なら `null`。 */
    fun of(service: String?, value: String?): SocialProfile? =
      PropertyValue.of(value)?.let { SocialProfile(PropertyValue.of(service), it) }

    fun listOf(values: List<Pair<String?, String?>>): List<SocialProfile> = values.mapNotNull { (s, v) -> of(s, v) }
  }
}
