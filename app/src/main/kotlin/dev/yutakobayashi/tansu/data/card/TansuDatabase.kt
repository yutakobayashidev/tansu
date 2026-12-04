package dev.yutakobayashi.tansu.data.card

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.AutoMigrationSpec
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
  // 版 13 を最初の版として扱う。それより前の版からの移行は持たない。表を変えるときは、ここから移行を足す。
  version = 14,
  autoMigrations = [
    // 名刺を最初に保存した時刻（`created_at`）の列を足す。既存の名刺は、解析した時刻を引き継ぐ。
    AutoMigration(from = 13, to = 14, spec = TansuDatabase.RegisteredAtFromAnalysis::class),
  ],
)
@TypeConverters(Converters::class)
abstract class TansuDatabase : RoomDatabase() {
  class RegisteredAtFromAnalysis : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
      db.execSQL("UPDATE card SET created_at = analyzed_at")
    }
  }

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
