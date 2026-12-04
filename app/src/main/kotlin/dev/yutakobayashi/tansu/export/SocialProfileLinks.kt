package dev.yutakobayashi.tansu.export

import dev.yutakobayashi.tansu.domain.SocialProfile

/**
 * 印字された SNS のハンドルから、プロフィールの URL を決まった規則で組み立てる（ADR 0011）。
 *
 * 組み立てるのは、サービスが印字されていて規則を用意したものか、`@user@host` の形（Mastodon などの
 * 分散型 SNS）に限る。サービスが分からないハンドルや、規則の無いサービスでは `null` を返し、推測しない。
 * 規則は保存せず書き出すたびに当てるので、URL の形が変わっても規則を直せば過去の名刺にも反映される。
 */
internal object SocialProfileLinks {
  private val FEDIVERSE = Regex("""^@?([A-Za-z0-9_]+)@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)$""")
  private val HANDLE = Regex("""^[A-Za-z0-9._-]+$""")

  /** サービス名（小文字）ごとの規則。LinkedIn は個人（`/in/`）と会社（`/company/`）を区別できないので持たない。 */
  private val RULES: Map<String, (String) -> String> =
    mapOf(
      "x" to { h -> "https://x.com/$h" },
      "twitter" to { h -> "https://x.com/$h" },
      "instagram" to { h -> "https://www.instagram.com/$h/" },
      "github" to { h -> "https://github.com/$h" },
      "threads" to { h -> "https://www.threads.com/@$h" },
      "youtube" to { h -> "https://www.youtube.com/@$h" },
      "tiktok" to { h -> "https://www.tiktok.com/@$h" },
      "bluesky" to { h -> "https://bsky.app/profile/$h" },
      "facebook" to { h -> "https://www.facebook.com/$h" },
    )

  /** [profile] の値がすでに URL なら、その URL。 */
  fun printedUrl(profile: SocialProfile): String? = profile.value.value.trim().takeIf(::isWebUrl)

  /** ハンドルから組み立てた URL。組み立てられなければ `null`。値がすでに URL なら `null`。 */
  fun derivedUrl(profile: SocialProfile): String? {
    val value = profile.value.value.trim()
    if (isWebUrl(value)) return null
    FEDIVERSE.matchEntire(value)?.let { match ->
      val (user, host) = match.destructured
      return "https://$host/@$user"
    }
    val rule = profile.service?.value?.trim()?.lowercase()?.let(RULES::get) ?: return null
    val handle = value.removePrefix("@")
    return if (HANDLE.matches(handle)) rule(handle) else null
  }

  private fun isWebUrl(value: String): Boolean =
    value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)
}
