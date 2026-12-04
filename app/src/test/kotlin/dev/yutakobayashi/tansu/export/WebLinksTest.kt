package dev.yutakobayashi.tansu.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebLinksTest {
  @Test
  fun `スキームのある URL はそのまま URI にする`() {
    assertEquals("https://www.example.co.jp/", WebLinks.website("https://www.example.co.jp/"))
    assertEquals("http://example.com/a?b=1#c", WebLinks.website("http://example.com/a?b=1#c"))
    assertEquals("https://example.com:8443/path", WebLinks.website("HTTPS://Example.com:8443/path"))
  }

  @Test
  fun `スキームの無い書き方は DNS 名として正しければ https を補う（RFC 3986 4_5）`() {
    assertEquals("https://www.example.co.jp", WebLinks.website("www.example.co.jp"))
    assertEquals("https://example.com", WebLinks.website("example.com"))
    assertEquals("https://www.example.jp/recruit", WebLinks.website("www.example.jp/recruit"))
  }

  @Test
  fun `日本語のドメインは Punycode にし、ASCII 以外のパスはパーセントエンコードする`() {
    assertEquals("https://xn--r8jz45g.jp/", WebLinks.website("https://例え.jp/"))
    assertEquals("https://example.jp/%E6%8E%A1%E7%94%A8", WebLinks.website("example.jp/採用"))
  }

  @Test
  fun `URL と言えない印字は変換しない`() {
    assertNull(WebLinks.website("Ver.2.0"))
    assertNull(WebLinks.website("03-0000.1111"))
    assertNull(WebLinks.website("jiro@example.com"))
    assertNull(WebLinks.website("example"))
    assertNull(WebLinks.website("ftp://example.com/file"))
    assertNull(WebLinks.website("https://example.com:99999/"))
    assertNull(WebLinks.website("https://user@example.com/"))
    assertNull(WebLinks.website("example .com"))
  }

  @Test
  fun `SNS の欄はパスのある URL だけを URL とみなし、ハンドルやドメイン名だけのものは除く`() {
    assertEquals("https://linkedin.com/in/jane-doe-example", WebLinks.socialProfile("linkedin.com/in/jane-doe-example"))
    assertEquals("https://x.com/taro", WebLinks.socialProfile("https://x.com/taro"))
    assertNull(WebLinks.socialProfile("@taro.example.com"))
    assertNull(WebLinks.socialProfile("taro.sample"))
    assertNull(WebLinks.socialProfile("jiro-kensho"))
  }
}
