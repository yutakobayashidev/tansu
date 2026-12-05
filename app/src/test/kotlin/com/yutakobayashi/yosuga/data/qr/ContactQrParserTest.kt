package com.yutakobayashi.yosuga.data.qr

import com.yutakobayashi.yosuga.domain.PropertyValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactQrParserTest {
  private fun values(vararg raw: String) = raw.map { PropertyValue.of(it)!! }

  private fun value(raw: String) = PropertyValue.of(raw)!!

  @Test
  fun vCardReadsEveryFieldAndSortsPhonesByType() {
    val contact =
      ContactQrParser.parse(
        listOf(
            "BEGIN:VCARD",
            "VERSION:3.0",
            "FN:検証 花子",
            "N:検証;花子;;;",
            "ORG:株式会社見本システムズ;開発部",
            "TITLE:主任",
            "TEL;TYPE=work,voice:03-0000-0000",
            "TEL;TYPE=cell:090-0000-0000",
            "TEL;TYPE=\"work,fax\":03-0000-0001",
            "EMAIL;TYPE=work:hanako.kensho@example.com",
            "ADR;TYPE=work:;;千代田1-1;千代田区;東京都;100-0000;日本",
            "URL:https://example.com/",
            "NOTE:使わない",
            "END:VCARD",
          )
          .joinToString("\r\n")
      )!!

    assertEquals(
      QrContact(
        fn = value("検証 花子"),
        nameFromN = value("検証 花子"),
        n = value("検証;花子"),
        org = value("株式会社見本システムズ"),
        orgUnit = value("開発部"),
        title = value("主任"),
        tel = values("03-0000-0000"),
        telCell = values("090-0000-0000"),
        fax = values("03-0000-0001"),
        email = values("hanako.kensho@example.com"),
        adr = value("千代田1-1 千代田区 東京都 100-0000 日本"),
        url = values("https://example.com/"),
      ),
      contact,
    )
  }

  @Test
  fun vCardHandlesFoldingEscapesGroupsAndTelUris() {
    val contact =
      ContactQrParser.parse(
        "BEGIN:VCARD\nVERSION:4.0\nFN:Jane\n  Doe\nitem1.EMAIL:jane@example.com\n" +
          "ORG:Example\\, Inc.\nTEL;VALUE=uri;TYPE=cell:tel:+81-90-0000-0000\nTITLE:R\\;D\\nLead\nEND:VCARD"
      )!!

    assertEquals(value("Jane Doe"), contact.fn)
    assertEquals(values("jane@example.com"), contact.email)
    assertEquals(value("Example, Inc."), contact.org)
    assertNull(contact.orgUnit)
    assertEquals(values("+81-90-0000-0000"), contact.telCell)
    assertEquals(value("R;D\nLead"), contact.title)
  }

  @Test
  fun vCard21ReadsBareTypesAndQuotedPrintable() {
    val contact =
      ContactQrParser.parse(
        "BEGIN:VCARD\r\nVERSION:2.1\r\n" +
          "FN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=E6=A4=9C=E8=A8=BC=20=\r\n=E8=8A=B1=E5=AD=90\r\n" +
          "TEL;CELL:090-0000-0000\r\nTEL;FAX:03-0000-0001\r\nTEL:03-0000-0000\r\nEND:VCARD"
      )!!

    assertEquals(value("検証 花子"), contact.fn)
    assertEquals(values("090-0000-0000"), contact.telCell)
    assertEquals(values("03-0000-0001"), contact.fax)
    assertEquals(values("03-0000-0000"), contact.tel)
  }

  @Test
  fun meCardReadsNameFromNAndKeepsPhonesUntyped() {
    val contact =
      ContactQrParser.parse(
        "MECARD:N:検証,花子;SOUND:けんしょう,はなこ;TEL:03-0000-0000;TEL:090-0000-0000;" +
          "EMAIL:hanako@example.com;URL:https\\://example.com/;ADR:東京都千代田区;ORG:見本\\;システムズ;NOTE:x;;"
      )!!

    assertEquals(
      QrContact(
        nameFromN = value("検証 花子"),
        n = value("検証;花子"),
        org = value("見本;システムズ"),
        tel = values("03-0000-0000", "090-0000-0000"),
        email = values("hanako@example.com"),
        adr = value("東京都千代田区"),
        url = values("https://example.com/"),
      ),
      contact,
    )
  }

  @Test
  fun nameKeysIgnoreSpacesAndMatchEitherOrderOfN() {
    val contact = ContactQrParser.parse("MECARD:N:Doe,Jane;;")!!

    assertEquals(setOf("doejane", "janedoe"), contact.nameKeys)
  }

  @Test
  fun otherTextIsNotAContact() {
    assertFalse(ContactQrParser.isContact("https://example.com/"))
    assertNull(ContactQrParser.parse("WIFI:S:example;;"))
    assertTrue(ContactQrParser.isContact("  begin:vcard\nEND:VCARD"))
  }

  @Test
  fun qrCodeFallsBackToTheShapeOfTheValue() {
    assertEquals(QrCode.Contact("MECARD:N:A;;"), QrCode.of("MECARD:N:A;;", isContact = false, url = null))
    assertEquals(QrCode.Url("https://example.com/"), QrCode.of("https://example.com/", isContact = false, url = "https://example.com/"))
    assertEquals(QrCode.Other, QrCode.of("hello", isContact = false, url = null))
  }
}
