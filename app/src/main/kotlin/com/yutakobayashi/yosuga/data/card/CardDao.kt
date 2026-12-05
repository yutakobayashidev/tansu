package com.yutakobayashi.yosuga.data.card

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
internal interface CardDao {
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertSourceImage(entity: SourceImageEntity)

  @Query("SELECT * FROM source_image WHERE content_hash = :contentHash")
  suspend fun sourceImage(contentHash: String): SourceImageEntity?

  @Query("DELETE FROM source_image WHERE content_hash = :contentHash")
  suspend fun deleteSourceImage(contentHash: String)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertAnalysis(entity: AnalysisEntity)

  /** [sourceImages] のうち解析がある名刺画像について、その状態を返す。 */
  @Query("SELECT * FROM analysis WHERE source_image IN (:sourceImages)")
  suspend fun analyses(sourceImages: List<String>): List<AnalysisEntity>

  @Query("SELECT * FROM analysis WHERE source_image = :sourceImage")
  suspend fun analysis(sourceImage: String): AnalysisEntity?

  /** [from] のいずれかの状態にある解析だけを [to] へ移す。移した行数を返す。 */
  @Query(
    "UPDATE analysis SET status = :to WHERE source_image = :sourceImage AND status IN (:from)",
  )
  suspend fun transition(
    sourceImage: String,
    from: List<StoredAnalysisStatus>,
    to: StoredAnalysisStatus,
  ): Int

  @Query(
    "UPDATE analysis SET model = :model, prompt_version = :promptVersion, analyzed_at = :analyzedAt " +
      "WHERE source_image = :sourceImage",
  )
  suspend fun setProvenance(sourceImage: String, model: String?, promptVersion: String?, analyzedAt: Long?)

  @Query("UPDATE analysis SET candidate_count = :count WHERE source_image = :sourceImage")
  suspend fun setCandidateCount(sourceImage: String, count: Int)

  @Insert
  suspend fun insertCandidates(entities: List<CandidateEntity>)

  @Query("SELECT * FROM candidate WHERE source_image = :sourceImage ORDER BY position")
  suspend fun candidates(sourceImage: String): List<CandidateEntity>

  @Query("DELETE FROM candidate WHERE source_image = :sourceImage")
  suspend fun deleteCandidates(sourceImage: String)

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertCards(entities: List<CardEntity>)

  @Query("SELECT * FROM card WHERE source_image = :sourceImage ORDER BY rowid")
  suspend fun cards(sourceImage: String): List<CardEntity>

  /** すべての名刺を保存した順に返す。書き出しを繰り返しても同じ順になる。 */
  @Query(
    "SELECT card.*, analysis.candidate_count AS candidate_count FROM card " +
      "LEFT JOIN analysis ON analysis.source_image = card.source_image ORDER BY card.rowid",
  )
  suspend fun savedCards(): List<SavedCardRow>

  @Query("SELECT COUNT(*) FROM card WHERE source_image = :sourceImage")
  suspend fun cardCount(sourceImage: String): Int

  /** [sourceImages] のうち、保存済みの名刺を持つもの。 */
  @Query("SELECT DISTINCT source_image FROM card WHERE source_image IN (:sourceImages)")
  suspend fun sourceImagesWithCards(sourceImages: List<String>): List<String>

  @Query("SELECT COUNT(*) FROM candidate WHERE source_image = :sourceImage")
  suspend fun candidateCount(sourceImage: String): Int

  /** [sourceImage] から保存した名刺のうち [uid] の 1 件を消す。消した行数を返す。 */
  @Query("UPDATE two_sided_card SET back_image = :backImage WHERE front_image = :frontImage")
  suspend fun replaceBack(frontImage: String, backImage: String): Int

  @Query("DELETE FROM card WHERE source_image = :sourceImage")
  suspend fun deleteCards(sourceImage: String)

  @Query("DELETE FROM two_sided_card WHERE front_image = :frontImage")
  suspend fun deleteTwoSided(frontImage: String)

  @Query("SELECT * FROM card WHERE uid = :uid")
  suspend fun card(uid: String): CardEntity?

  /** 名刺の行を書き換える。`uid` で行を選ぶ。 */
  @Update
  suspend fun updateCard(entity: CardEntity): Int

  @Query("DELETE FROM card WHERE uid = :uid")
  suspend fun deleteCardByUid(uid: String): Int

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertMergedImages(entities: List<CardMergedImageEntity>)

  @Query("SELECT source_image FROM card_merged_image WHERE uid = :uid ORDER BY rowid")
  suspend fun mergedImages(uid: String): List<String>

  /** 名刺画像 [sourceImage] をつないでいる名刺の、名刺画像。 */
  @Query(
    "SELECT c.source_image FROM card_merged_image m JOIN card c ON c.uid = m.uid " +
      "WHERE m.source_image = :sourceImage ORDER BY m.rowid"
  )
  suspend fun imagesMergedInto(sourceImage: String): List<String>

  @Query("SELECT COUNT(*) FROM card_merged_image WHERE source_image = :sourceImage")
  suspend fun mergedImageCount(sourceImage: String): Int

  @Query("DELETE FROM card_merged_image WHERE source_image = :sourceImage")
  suspend fun deleteMergedImageLinks(sourceImage: String)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertKeptSeparate(entities: List<KeptSeparateEntity>)

  @Query("SELECT * FROM kept_separate")
  suspend fun keptSeparate(): List<KeptSeparateEntity>

  @Query("DELETE FROM card WHERE source_image = :sourceImage AND uid = :uid")
  suspend fun deleteCard(sourceImage: String, uid: String): Int

  /** 名刺が 1 件以上残っている名刺画像を、最後に名刺を保存した順の新しいものから返す。 */
  @Query(
    "SELECT source_image.* FROM source_image " +
      "JOIN card ON card.source_image = source_image.content_hash " +
      "GROUP BY source_image.content_hash ORDER BY MAX(card.rowid) DESC",
  )
  suspend fun sourceImagesWithCards(): List<SourceImageEntity>

  /** 同じ表を撮り直した場合に備え、表ごとに最後に撮った組だけを残す。 */
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertTwoSided(entity: TwoSidedCardEntity)

  /** 表か裏が [hashes] のいずれかである組。 */
  @Query("SELECT * FROM two_sided_card WHERE front_image IN (:hashes) OR back_image IN (:hashes)")
  suspend fun twoSided(hashes: List<String>): List<TwoSidedCardEntity>

  @Query("SELECT back_image FROM two_sided_card WHERE front_image = :frontImage")
  suspend fun backOf(frontImage: String): String?

  /** [backImage] を裏に持つ組のうち、表が [frontImage] でなく、その表の名刺画像が残っているものの数。 */
  @Query(
    "SELECT COUNT(*) FROM two_sided_card JOIN source_image ON source_image.content_hash = two_sided_card.front_image " +
      "WHERE two_sided_card.back_image = :backImage AND two_sided_card.front_image != :frontImage",
  )
  suspend fun otherFrontsWithBack(backImage: String, frontImage: String): Int
}
