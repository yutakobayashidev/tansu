package dev.yutakobayashi.tansu.data.card

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 古い版の DB を書き出し済みの schema（`app/schemas/`）から作り、今の版で開いて移行を確かめる。
 *
 * Room は開くときに移行を実行し、移行後の表が今のエンティティと一致しなければ例外を投げる。
 */
@RunWith(RobolectricTestRunner::class)
class TansuDatabaseMigrationTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private var database: TansuDatabase? = null

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
  }

  @After
  fun tearDown() {
    database?.close()
    context.deleteDatabase(DATABASE)
  }

  /** ADR 0008: `fn_alt` を加える前（版 3）に保存した名刺と候補は、`fn_alt` 無しで読める。 */
  @Test
  fun cardsSavedInVersion3AreReadWithoutAlternateName() = runTest {
    createDatabase(version = 3) { db ->
      db.insertOrThrow("source_image", null, ContentValues().apply {
        put("content_hash", HASH)
        put("copied_file", HASH)
      })
      db.insertOrThrow("analysis", null, ContentValues().apply {
        put("source_image", HASH)
        put("status", StoredAnalysisStatus.AWAITING_REVIEW.name)
        put("candidate_count", 2)
      })
      db.insertOrThrow("candidate", null, emptyDetails().apply {
        put("source_image", HASH)
        put("position", 0)
        put("fn", "鈴木 一郎")
      })
      db.insertOrThrow("card", null, emptyDetails().apply {
        put("uid", UID)
        put("source_image", HASH)
        put("fn", "山田 太郎")
        put("org", "株式会社サンプル商事")
      })
    }

    val dao = TansuDatabase.build(context, DATABASE).also { database = it }.cardDao()

    val card = dao.savedCards().single().toDomain().card
    assertEquals(UID, card.uid.toString())
    assertEquals("山田 太郎", card.fn.value)
    assertEquals("株式会社サンプル商事", card.details.org?.value)
    assertNull(card.details.fnAlt)
    val candidate = dao.candidates(HASH).single().toDomain()
    assertEquals("鈴木 一郎", candidate.fn?.value)
    assertNull(candidate.details.fnAlt)
  }

  /** ADR 0010: 部署・携帯・FAX の列を加える前（版 4）に保存した名刺は、それらが空のまま読める。 */
  @Test
  fun cardsSavedInVersion4AreReadWithoutOrgUnitOrPhoneKinds() = runTest {
    createDatabase(version = 4) { db ->
      db.insertOrThrow("source_image", null, ContentValues().apply {
        put("content_hash", HASH)
        put("copied_file", HASH)
      })
      db.insertOrThrow("card", null, emptyDetails().apply {
        put("uid", UID)
        put("source_image", HASH)
        put("fn", "山田 太郎")
        put("title", "営業部 部長")
        put("tel", "[\"03-0000-0000\",\"090-0000-0000\"]")
      })
    }

    val dao = TansuDatabase.build(context, DATABASE).also { database = it }.cardDao()

    val details = dao.savedCards().single().toDomain().card.details
    assertEquals("営業部 部長", details.title?.value)
    assertEquals(listOf("03-0000-0000", "090-0000-0000"), details.tel.map { it.value })
    assertNull(details.orgUnit)
    assertEquals(emptyList<String>(), details.telCell.map { it.value })
    assertEquals(emptyList<String>(), details.fax.map { it.value })
  }

  /** ADR 0011: URL を 1 つだけ持っていた版 5 の名刺は、その URL を 1 件目として読み、SNS は空になる。 */
  @Test
  fun cardsSavedInVersion5KeepTheirSingleUrl() = runTest {
    createDatabase(version = 5) { db ->
      db.insertOrThrow("source_image", null, ContentValues().apply {
        put("content_hash", HASH)
        put("copied_file", HASH)
      })
      db.insertOrThrow("card", null, emptyDetails().apply {
        put("uid", UID)
        put("source_image", HASH)
        put("fn", "山田 太郎")
        put("url", "https://www.example.co.jp/")
        put("tel_cell", "[]")
        put("fax", "[]")
      })
    }

    val dao = TansuDatabase.build(context, DATABASE).also { database = it }.cardDao()

    val details = dao.savedCards().single().toDomain().card.details
    assertEquals(listOf("https://www.example.co.jp/"), details.url.map { it.value })
    assertEquals(emptyList<Any>(), details.social)
  }

  /** ADR 0014: 表と裏の組の表を加える前（版 7）の名刺画像は、どれも片面として読め、移行後に組を記録できる。 */
  @Test
  fun imagesSavedInVersion7AreOneSidedAndPairsCanBeRecorded() = runTest {
    createDatabase(version = 7) { db ->
      db.insertOrThrow("source_image", null, ContentValues().apply {
        put("content_hash", HASH)
        put("copied_file", HASH)
      })
      db.insertOrThrow("analysis", null, ContentValues().apply {
        put("source_image", HASH)
        put("status", StoredAnalysisStatus.COMPLETED.name)
        put("candidate_count", 1)
      })
      db.insertOrThrow("card", null, emptyDetails().apply {
        put("uid", UID)
        put("source_image", HASH)
        put("fn", "山田 太郎")
        put("org_alt", "Sample Trading Co., Ltd.")
      })
    }

    val dao = TansuDatabase.build(context, DATABASE).also { database = it }.cardDao()

    val card = dao.savedCards().single().toDomain().card
    assertEquals("山田 太郎", card.fn.value)
    assertEquals("Sample Trading Co., Ltd.", card.details.orgAlt?.value)
    assertNull(dao.backOf(HASH))
    dao.insertTwoSided(TwoSidedCardEntity(HASH, BACK_HASH))
    assertEquals(BACK_HASH, dao.backOf(HASH))
    assertEquals(listOf(TwoSidedCardEntity(HASH, BACK_HASH)), dao.twoSided(listOf(BACK_HASH)))
  }

  /** ADR 0013: `qr_values` 列を加える前（版 8）の候補は、QR の印なしで読める。 */
  @Test
  fun candidatesSavedInVersion8HaveNoQrValues() = runTest {
    createDatabase(version = 8) { db ->
      db.insertOrThrow("source_image", null, ContentValues().apply {
        put("content_hash", HASH)
        put("copied_file", HASH)
      })
      db.insertOrThrow("analysis", null, ContentValues().apply {
        put("source_image", HASH)
        put("status", StoredAnalysisStatus.AWAITING_REVIEW.name)
        put("candidate_count", 1)
      })
      db.insertOrThrow("candidate", null, emptyDetails().apply {
        put("source_image", HASH)
        put("position", 0)
        put("fn", "山田 太郎")
      })
    }

    val dao = TansuDatabase.build(context, DATABASE).also { database = it }.cardDao()

    val candidate = dao.candidates(HASH).single().toDomain()
    assertEquals("山田 太郎", candidate.fn?.value)
    assertTrue(candidate.qrValues.isEmpty())
  }

  /** ADR 0017: 解析の由来の列を加える前（版 9）の名刺は、由来なしで読める。 */
  @Test
  fun cardsSavedInVersion9HaveNoProvenance() = runTest {
    createDatabase(version = 9) { db ->
      db.insertOrThrow("source_image", null, ContentValues().apply {
        put("content_hash", HASH)
        put("copied_file", HASH)
      })
      db.insertOrThrow("analysis", null, ContentValues().apply {
        put("source_image", HASH)
        put("status", StoredAnalysisStatus.COMPLETED.name)
        put("candidate_count", 1)
      })
      db.insertOrThrow("card", null, emptyDetails().apply {
        put("uid", UID)
        put("source_image", HASH)
        put("fn", "山田 太郎")
      })
    }

    val dao = TansuDatabase.build(context, DATABASE).also { database = it }.cardDao()

    val saved = dao.savedCards().single().toDomain()
    assertEquals("山田 太郎", saved.card.fn.value)
    assertNull(saved.provenance)
    assertNull(dao.analysis(HASH)!!.provenance)
  }

  /** ADR 0019: 重複をまとめる表を加える前（版 11）の名刺は、つないだ画像も「別人」の組も無しで読める。 */
  @Test
  fun cardsSavedInVersion11HaveNoMergedImages() = runTest {
    createDatabase(version = 11) { db ->
      db.insertOrThrow("source_image", null, ContentValues().apply {
        put("content_hash", HASH)
        put("copied_file", HASH)
      })
      db.insertOrThrow("analysis", null, ContentValues().apply {
        put("source_image", HASH)
        put("status", StoredAnalysisStatus.COMPLETED.name)
        put("candidate_count", 1)
      })
      db.insertOrThrow("card", null, emptyDetails().apply {
        put("uid", UID)
        put("source_image", HASH)
        put("fn", "山田 太郎")
      })
    }

    val dao = TansuDatabase.build(context, DATABASE).also { database = it }.cardDao()

    assertEquals("山田 太郎", dao.savedCards().single().toDomain().card.fn.value)
    assertTrue(dao.mergedImages(UID).isEmpty())
    assertTrue(dao.keptSeparate().isEmpty())
  }

  /** [version] の schema の表と索引を作り、Room が記録する版と識別ハッシュを書いてから [seed] で行を入れる。 */
  private fun createDatabase(version: Int, seed: (SQLiteDatabase) -> Unit) {
    val schema = Json.parseToJsonElement(schemaFile(version).readText()).jsonObject.getValue("database").jsonObject
    val file = context.getDatabasePath(DATABASE).apply { parentFile?.mkdirs() }
    SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
      schema.getValue("entities").jsonArray.map { it.jsonObject }.forEach { entity ->
        val table = entity.string("tableName")
        db.execSQL(entity.string("createSql").withTable(table))
        entity["indices"]?.jsonArray?.forEach { db.execSQL(it.jsonObject.string("createSql").withTable(table)) }
      }
      schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
      db.version = version
      seed(db)
    }
  }

  private fun schemaFile(version: Int): File {
    val directory = checkNotNull(System.getProperty("tansu.room.schemaDir")) { "tansu.room.schemaDir is not set" }
    return File(directory, "${TansuDatabase::class.java.name}/$version.json")
  }

  private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

  private fun String.withTable(table: String): String = replace("\${TABLE_NAME}", table)

  /** 版 3 の詳細列のうち `NOT NULL` のもの。`TEL` と `EMAIL` は JSON 配列で、空なら `[]`。 */
  private fun emptyDetails() = ContentValues().apply {
    put("tel", "[]")
    put("email", "[]")
  }

  private companion object {
    const val DATABASE = "migration-test.db"
    const val HASH = "0000000000000000000000000000000000000000000000000000000000000000"
    const val UID = "00000000-0000-4000-8000-000000000001"
    const val BACK_HASH = "1111111111111111111111111111111111111111111111111111111111111111"
  }
}
