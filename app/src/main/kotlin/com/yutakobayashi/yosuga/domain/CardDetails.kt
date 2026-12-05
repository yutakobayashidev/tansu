package com.yutakobayashi.yosuga.domain

/**
 * `FN` 以外の任意項目の集合。候補と名刺で共有する。
 *
 * 各項目は [PropertyValue] なので空の値を持たない。電話番号と `EMAIL` は複数保持できる。
 *
 * @property fnAlt 同じ人物の氏名が `FN` と別の文字（漢字とローマ字など）でも印字されているときの、その表記（ADR 0008）。
 * @property orgAlt 同じ組織の名前が別の文字・言語（日本語と英語など）でも印字されているときの、その表記（ADR 0012）。
 * @property orgUnit 部署名。vCard では `ORG` の 2 つ目の要素になる（ADR 0010）。
 * @property tel 携帯・FAX と示されていない電話番号。vCard では `TEL;TYPE=work,voice`（ADR 0010）。
 * @property telCell 携帯と示された電話番号。vCard では `TEL;TYPE=cell`。
 * @property fax FAX と示された番号。vCard では `TEL;TYPE=work,fax`。
 * @property url 印字されたウェブサイトの URL。複数持てる（ADR 0011）。
 * @property social 印字された SNS のアカウント（ADR 0011）。
 */
data class CardDetails(
  val fnAlt: PropertyValue? = null,
  val n: PropertyValue? = null,
  val org: PropertyValue? = null,
  val orgAlt: PropertyValue? = null,
  val orgUnit: PropertyValue? = null,
  val title: PropertyValue? = null,
  val tel: List<PropertyValue> = emptyList(),
  val telCell: List<PropertyValue> = emptyList(),
  val fax: List<PropertyValue> = emptyList(),
  val email: List<PropertyValue> = emptyList(),
  val adr: PropertyValue? = null,
  val url: List<PropertyValue> = emptyList(),
  val social: List<SocialProfile> = emptyList(),
  val note: PropertyValue? = null,
) {
  companion object {
    val EMPTY = CardDetails()

    /** 解析結果などの生の文字列から作る。空の値は落とし、値の整形や補完はしない。 */
    fun fromRaw(
      fnAlt: String? = null,
      n: String? = null,
      org: String? = null,
      orgAlt: String? = null,
      orgUnit: String? = null,
      title: String? = null,
      tel: List<String?> = emptyList(),
      telCell: List<String?> = emptyList(),
      fax: List<String?> = emptyList(),
      email: List<String?> = emptyList(),
      adr: String? = null,
      url: List<String?> = emptyList(),
      social: List<SocialProfile> = emptyList(),
      note: String? = null,
    ): CardDetails = CardDetails(
      fnAlt = PropertyValue.of(fnAlt),
      n = PropertyValue.of(n),
      org = PropertyValue.of(org),
      orgAlt = PropertyValue.of(orgAlt),
      orgUnit = PropertyValue.of(orgUnit),
      title = PropertyValue.of(title),
      tel = PropertyValue.listOf(tel),
      telCell = PropertyValue.listOf(telCell),
      fax = PropertyValue.listOf(fax),
      email = PropertyValue.listOf(email),
      adr = PropertyValue.of(adr),
      url = PropertyValue.listOf(url),
      social = social,
      note = PropertyValue.of(note),
    )
  }
}
