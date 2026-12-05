package com.yutakobayashi.yosuga.data.card

import androidx.room.TypeConverter
import kotlinx.serialization.json.Json

internal class Converters {
  @TypeConverter
  fun fromStringList(values: List<String>): String = Json.encodeToString(values)

  @TypeConverter
  fun toStringList(json: String): List<String> = Json.decodeFromString(json)

  @TypeConverter
  fun fromSocialProfiles(values: List<StoredSocialProfile>): String = Json.encodeToString(values)

  @TypeConverter
  fun toSocialProfiles(json: String): List<StoredSocialProfile> = Json.decodeFromString(json)

  @TypeConverter
  fun fromQrValues(values: List<StoredQrValue>): String = Json.encodeToString(values)

  @TypeConverter
  fun toQrValues(json: String): List<StoredQrValue> = Json.decodeFromString(json)
}
