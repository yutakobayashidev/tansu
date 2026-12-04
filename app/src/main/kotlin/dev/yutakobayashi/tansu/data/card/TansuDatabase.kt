package dev.yutakobayashi.tansu.data.card

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.yutakobayashi.tansu.data.contacts.ContactSyncDao
import dev.yutakobayashi.tansu.data.contacts.ContactSyncEntity
import dev.yutakobayashi.tansu.data.folder.FolderImageHashDao
import dev.yutakobayashi.tansu.data.folder.FolderImageHashEntity

@Database(
  entities = [
    SourceImageEntity::class,
    AnalysisEntity::class,
    CandidateEntity::class,
    CardEntity::class,
    FolderImageHashEntity::class,
    TwoSidedCardEntity::class,
    ContactSyncEntity::class,
    CardMergedImageEntity::class,
    KeptSeparateEntity::class,
  ],
  version = 12,
  autoMigrations = [
    AutoMigration(from = 1, to = 2),
    AutoMigration(from = 2, to = 3),
    // `candidate` と `card` に `fn_alt` 列を `NULL` 許容で足す。既存の行は `fn_alt` 無しのまま読める。
    AutoMigration(from = 3, to = 4),
    // 部署（`org_unit`）と、携帯（`tel_cell`）・FAX（`fax`）の列を足す（ADR 0010）。既存の行は空のまま読める。
    AutoMigration(from = 4, to = 5),
    // URL を複数持つ `urls` と、SNS の `social` の列を足す（ADR 0011）。以前の `url` 列は読むだけにする。
    AutoMigration(from = 5, to = 6),
    // 組織名の別表記（`org_alt`）の列を `NULL` 許容で足す（ADR 0012）。
    AutoMigration(from = 6, to = 7),
    // 両面の名刺の表と裏の組（`two_sided_card`）の表を足す（ADR 0014）。既存の名刺画像はどれも片面として読める。
    AutoMigration(from = 7, to = 8),
    // 候補に、QR コードから読んだ値（`qr_values`）の列を足す（ADR 0013）。既存の候補は印なしで読める。
    AutoMigration(from = 8, to = 9),
    // 解析と名刺に、解析の由来（`model`・`prompt_version`・`analyzed_at`）の列を足す（ADR 0017）。
    // 既存の行は由来なしで読める。
    AutoMigration(from = 9, to = 10),
    // 連絡先との同期の記録（`contact_sync`）の表を足す（ADR 0018）。
    AutoMigration(from = 10, to = 11),
    // まとめた名刺の画像（`card_merged_image`）と、別人と答えた組（`kept_separate`）の表を足す（ADR 0019）。
    AutoMigration(from = 11, to = 12),
  ],
)
@TypeConverters(Converters::class)
abstract class TansuDatabase : RoomDatabase() {
  internal abstract fun cardDao(): CardDao

  internal abstract fun folderImageHashDao(): FolderImageHashDao

  internal abstract fun contactSyncDao(): ContactSyncDao

  companion object {
    const val NAME = "tansu.db"

    /**
     * データベースを開く。プロセスごとに 1 つだけ作ること。
     *
     * 開いた時点で `解析中` の解析は、前のプロセスが解析を終えずに落ちたものなので `失敗` にする。
     * 同じプロセスで 2 つ目を開くと、進行中の解析まで `失敗` になる。
     */
    fun build(context: Context, name: String = NAME): TansuDatabase =
      Room.databaseBuilder(context.applicationContext, TansuDatabase::class.java, name)
        .addCallback(FailInterruptedAnalyses)
        .build()
  }
}

/** 前のプロセスで `解析中` のまま残った解析を `失敗` に倒す。 */
internal object FailInterruptedAnalyses : RoomDatabase.Callback() {
  override fun onOpen(db: SupportSQLiteDatabase) {
    db.execSQL(
      "UPDATE analysis SET status = '${StoredAnalysisStatus.FAILED.name}' " +
        "WHERE status = '${StoredAnalysisStatus.ANALYZING.name}'",
    )
  }
}
