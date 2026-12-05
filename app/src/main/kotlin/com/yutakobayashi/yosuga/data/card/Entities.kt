package com.yutakobayashi.yosuga.data.card

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** アプリ内へ複製した名刺画像。主キーは内容ハッシュなので、同じ内容の画像は 1 行にしかならない。 */
@Entity(tableName = "source_image")
internal data class SourceImageEntity(
  @PrimaryKey @ColumnInfo(name = "content_hash") val contentHash: String,
  @ColumnInfo(name = "copied_file") val copiedFile: String,
)

/**
 * 名刺画像 1 枚に対する解析。名刺画像と 1 対 1 で、主キーも内容ハッシュにする。
 *
 * 名刺画像を消すと解析と候補も消える。[candidateCount] は読み取り結果を記録したときの候補の件数で、
 * レビューで候補を消した後も残す。vCard の `PHOTO` を埋め込むかの判定に使う。
 */
@Entity(
  tableName = "analysis",
  foreignKeys = [
    ForeignKey(
      entity = SourceImageEntity::class,
      parentColumns = ["content_hash"],
      childColumns = ["source_image"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
internal data class AnalysisEntity(
  @PrimaryKey @ColumnInfo(name = "source_image") val sourceImage: String,
  val status: StoredAnalysisStatus,
  @ColumnInfo(name = "candidate_count") val candidateCount: Int? = null,
  /** 直近の読み取り結果の由来（ADR 0017）。記録する前の解析と、まだ読み取っていない解析では `null`。 */
  @Embedded val provenance: ProvenanceColumns? = null,
)

/** 解析の由来（ADR 0017）。`analysis` と `card` に同じ列で持つ。 */
internal data class ProvenanceColumns(
  val model: String?,
  @ColumnInfo(name = "prompt_version") val promptVersion: String,
  @ColumnInfo(name = "analyzed_at") val analyzedAt: Long,
)

internal enum class StoredAnalysisStatus {
  NOT_ANALYZED,
  ANALYZING,
  AWAITING_REVIEW,
  COMPLETED,
  FAILED,
}

/**
 * スキャナで 2 ページ撮った、両面の名刺の表と裏の組（ADR 0014）。どちらも内容ハッシュで、主キーは表。
 *
 * 撮影して保存した時点で記録するので、取り込む前の画像も載る。名刺画像を参照しないのは
 * [com.yutakobayashi.yosuga.data.folder.FolderImageHashEntity] と同じ理由で、名刺画像を消しても組は残る。
 * フォルダに表と裏が残っている限り、一覧で裏を隠し、解析で 2 枚を送り続けるためである。
 */
@Entity(tableName = "two_sided_card", indices = [Index("back_image")])
internal data class TwoSidedCardEntity(
  @PrimaryKey @ColumnInfo(name = "front_image") val frontImage: String,
  @ColumnInfo(name = "back_image") val backImage: String,
)

/** 確認待ちの候補。解析が返した順序を [position] で保つ。 */
@Entity(
  tableName = "candidate",
  primaryKeys = ["source_image", "position"],
  foreignKeys = [
    ForeignKey(
      entity = AnalysisEntity::class,
      parentColumns = ["source_image"],
      childColumns = ["source_image"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
internal data class CandidateEntity(
  @ColumnInfo(name = "source_image") val sourceImage: String,
  val position: Int,
  val fn: String?,
  @Embedded val details: DetailsColumns,
  /** QR コードから読んだ値（ADR 0013）。レビュー画面で印を出すために、候補と一緒に残す。 */
  @ColumnInfo(name = "qr_values", defaultValue = "[]") val qrValues: List<StoredQrValue> = emptyList(),
)

/** QR コードから読んだ値 1 つ。[CandidateEntity.qrValues] に JSON 配列で収める。[field] は `CardField` の名前。 */
@kotlinx.serialization.Serializable
internal data class StoredQrValue(val field: String, val value: String)

/**
 * 確定した名刺。由来する名刺画像を参照する。
 *
 * 名刺が残っている名刺画像は消せない（`RESTRICT`）。
 */
@Entity(
  tableName = "card",
  foreignKeys = [
    ForeignKey(
      entity = SourceImageEntity::class,
      parentColumns = ["content_hash"],
      childColumns = ["source_image"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [Index("source_image")],
)
internal data class CardEntity(
  @PrimaryKey val uid: String,
  @ColumnInfo(name = "source_image") val sourceImage: String,
  val fn: String,
  @Embedded val details: DetailsColumns,
  /**
   * この名刺を読んだ解析の由来（ADR 0017）。解析し直しても、確定して置き換えるまでは変わらないよう、
   * `analysis` とは別に持つ。記録する前に保存した名刺では `null`。
   */
  @Embedded val provenance: ProvenanceColumns? = null,
  /**
   * この名刺を最初に保存した時刻（エポックからのミリ秒）。解析し直しても、ほかの名刺をまとめても変えない。
   */
  @ColumnInfo(name = "created_at") val createdAt: Long? = null,
  /**
   * 利用者が手で直した項目の名前（[com.yutakobayashi.yosuga.domain.CardField]、ADR 0024）。解析し直した結果を
   * 確認するときに、手で直した値を残せるようにする。知らない名前は読み飛ばす。
   */
  @ColumnInfo(name = "edited_fields", defaultValue = "[]") val editedFields: List<String> = emptyList(),
)

/** `FN` 以外の項目。複数の値を持てる項目は、JSON 配列で 1 列に収める。 */
internal data class DetailsColumns(
  @ColumnInfo(name = "fn_alt") val fnAlt: String?,
  val n: String?,
  val org: String?,
  @ColumnInfo(name = "org_alt") val orgAlt: String?,
  @ColumnInfo(name = "org_unit") val orgUnit: String?,
  val title: String?,
  val tel: List<String>,
  @ColumnInfo(name = "tel_cell", defaultValue = "[]") val telCell: List<String>,
  @ColumnInfo(defaultValue = "[]") val fax: List<String>,
  val email: List<String>,
  val adr: String?,
  @ColumnInfo(defaultValue = "[]") val urls: List<String>,
  @ColumnInfo(defaultValue = "[]") val social: List<StoredSocialProfile>,
  val note: String?,
)

/** SNS のアカウント。[DetailsColumns.social] に JSON 配列で収める。 */
@kotlinx.serialization.Serializable
internal data class StoredSocialProfile(val service: String? = null, val value: String)

/** 保存済みの名刺と、取り込み元の解析が返した候補の件数。 */
internal data class SavedCardRow(
  @Embedded val card: CardEntity,
  @ColumnInfo(name = "candidate_count") val candidateCount: Int?,
)

/**
 * 同じ人の名刺をまとめたとき（ADR 0019）に、まとめた先の名刺 [uid] へつなぐ、まとめた側の名刺画像。
 *
 * 名刺は 1 枚の名刺画像（[CardEntity.sourceImage]）から作るが、まとめたあとも昔の名刺を見返せるよう、
 * まとめた側の画像もここで名刺につなげて残す。名刺を消すとつながりも消え（`CASCADE`）、
 * つながりの残る名刺画像は消せない（`RESTRICT`）。
 */
@Entity(
  tableName = "card_merged_image",
  primaryKeys = ["uid", "source_image"],
  foreignKeys = [
    ForeignKey(
      entity = CardEntity::class,
      parentColumns = ["uid"],
      childColumns = ["uid"],
      onDelete = ForeignKey.CASCADE,
    ),
    ForeignKey(
      entity = SourceImageEntity::class,
      parentColumns = ["content_hash"],
      childColumns = ["source_image"],
      onDelete = ForeignKey.RESTRICT,
    ),
  ],
  indices = [Index("source_image")],
)
internal data class CardMergedImageEntity(
  val uid: String,
  @ColumnInfo(name = "source_image") val sourceImage: String,
)

/**
 * 利用者が「別人」と答えた名刺の組（ADR 0019）。重複の候補として二度と出さない。[firstUid] は小さい方。
 *
 * 名刺を参照しない。消した名刺の組が残っても、照合に出てこないだけで害は無い。
 */
@Entity(tableName = "kept_separate", primaryKeys = ["first_uid", "second_uid"])
internal data class KeptSeparateEntity(
  @ColumnInfo(name = "first_uid") val firstUid: String,
  @ColumnInfo(name = "second_uid") val secondUid: String,
)
