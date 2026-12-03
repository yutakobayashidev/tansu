package dev.yutakobayashi.tansu.siwc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SiwcTokenClientTest {
  @Test
  fun `OAuth のエラーコードを読む`() {
    assertEquals("invalid_grant", SiwcTokenClient.parseError("""{"error":"invalid_grant"}"""))
    assertEquals("invalid_grant", SiwcTokenClient.parseError("""{"error":{"code":"invalid_grant","message":"x"}}"""))
    assertNull(SiwcTokenClient.parseError("<html>"))
    assertNull(SiwcTokenClient.parseError(null))
  }

  @Test
  fun `access_token の無い成功応答は読めないものとして扱う`() {
    assertNull(SiwcTokenClient.parseSuccess("""{"token_type":"Bearer"}"""))
    assertNull(SiwcTokenClient.parseSuccess("not json"))
  }
}
