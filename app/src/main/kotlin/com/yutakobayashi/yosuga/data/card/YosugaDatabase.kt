package com.yutakobayashi.yosuga.data.card

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.yutakobayashi.yosuga.data.contacts.ContactSyncDao
import com.yutakobayashi.yosuga.data.contacts.ContactSyncEntity
import com.yutakobayashi.yosuga.data.folder.FolderImageHashDao
import com.yutakobayashi.yosuga.data.folder.FolderImageHashEntity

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
  // 1.0.0 までは、移行を書かない（ADR 0020）。表を変えたら版を上げ、DB を作り直す（[build] を参照）。
  version = 1,
)
@TypeConverters(Converters::class)
abstract class YosugaDatabase : RoomDatabase() {
  internal abstract fun cardDao(): CardDao

  internal abstract fun folderImageHashDao(): FolderImageHashDao

  internal abstract fun contactSyncDao(): ContactSyncDao

  companion object {
    const val NAME = "yosuga.db"

    /**
     * データベースを開く。プロセスごとに 1 つだけ作ること。
     *
     * 開いた時点で `解析中` の解析は、前のプロセスが解析を終えずに落ちたものなので `失敗` にする。
     * 同じプロセスで 2 つ目を開くと、進行中の解析まで `失敗` になる。
     *
     * 1.0.0 までは、版が違う DB を移行せずに作り直す。保存した名刺と解析は消える。フォルダの画像は残る。
     * 作り直したら [onRecreated] を呼ぶ。呼び出し側は、行を失ったアプリ内の複製を消す。
     * リリースするときは、この作り直しをやめて、移行を書く（Issue #113）。
     */
    fun build(context: Context, name: String = NAME, onRecreated: () -> Unit = {}): YosugaDatabase =
      Room.databaseBuilder(context.applicationContext, YosugaDatabase::class.java, name)
        .fallbackToDestructiveMigration(dropAllTables = true)
        .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
        .addCallback(
          object : RoomDatabase.Callback() {
            override fun onDestructiveMigration(db: SupportSQLiteDatabase) = onRecreated()
          }
        )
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
