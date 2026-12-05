package com.yutakobayashi.yosuga.export

import com.yutakobayashi.yosuga.domain.SocialProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SocialProfileLinksTest {
  private fun derived(service: String?, value: String) = SocialProfileLinks.derivedUrl(SocialProfile.of(service, value)!!)

  @Test
  fun `サービス名があるハンドルは決まった規則で組み立てる`() {
    assertEquals("https://x.com/taro_sample", derived("X", "@taro_sample"))
    assertEquals("https://x.com/taro_sample", derived("twitter", "taro_sample"))
    assertEquals("https://www.instagram.com/taro.sample/", derived("Instagram", "@taro.sample"))
    assertEquals("https://github.com/taro-sample", derived("GitHub", "taro-sample"))
    assertEquals("https://www.threads.com/@taro", derived("Threads", "@taro"))
    assertEquals("https://www.youtube.com/@taro", derived("YouTube", "@taro"))
    assertEquals("https://www.tiktok.com/@taro", derived("TikTok", "@taro"))
    assertEquals("https://bsky.app/profile/taro.example.com", derived("Bluesky", "@taro.example.com"))
    assertEquals("https://www.facebook.com/taro.sample", derived("Facebook", "taro.sample"))
  }

  @Test
  fun `user@host の形はサービス名が無くてもそのホストの URL にする`() {
    assertEquals("https://social.example/@taro", derived(null, "@taro@social.example"))
    assertEquals("https://social.example/@taro", derived("Mastodon", "taro@social.example"))
  }

  @Test
  fun `サービスが分からない・規則が無い・形が合わないときは組み立てない`() {
    assertNull(derived(null, "@taro"))
    assertNull(derived("SomeSite", "@taro"))
    // 個人（/in/）と会社（/company/）を区別できない。
    assertNull(derived("LinkedIn", "taro-yamada"))
    assertNull(derived("X", "@taro yamada"))
  }

  @Test
  fun `印字された値が URL ならそのまま使い、組み立てない`() {
    val profile = SocialProfile.of("LinkedIn", "https://www.linkedin.com/in/jane-doe-example")!!

    assertEquals("https://www.linkedin.com/in/jane-doe-example", SocialProfileLinks.printedUrl(profile))
    assertNull(SocialProfileLinks.derivedUrl(profile))
  }
}
