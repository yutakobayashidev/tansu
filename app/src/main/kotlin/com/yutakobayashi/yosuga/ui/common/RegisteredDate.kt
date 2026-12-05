package com.yutakobayashi.yosuga.ui.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** 名刺を最初に保存した時刻を、端末の地域の書き方の日付にする。 */
internal fun registeredDate(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
  DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(millis).atZone(zone).toLocalDate())
