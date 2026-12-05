package com.yutakobayashi.yosuga.data.card

import com.yutakobayashi.yosuga.domain.Analysis
import com.yutakobayashi.yosuga.domain.AnalysisProvenance
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.CopiedFileRef
import com.yutakobayashi.yosuga.domain.ImageProgress
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.QrValue
import com.yutakobayashi.yosuga.domain.SavedCard
import com.yutakobayashi.yosuga.domain.SocialProfile
import com.yutakobayashi.yosuga.domain.SourceImage
import com.yutakobayashi.yosuga.domain.Uid
import java.util.UUID

internal fun SourceImage.toEntity() = SourceImageEntity(contentHash.value, copiedFile.value)

internal fun SourceImageEntity.toDomain() =
  SourceImage(ContentHash(contentHash), CopiedFileRef(copiedFile))

internal fun AnalysisEntity.toDomain(candidates: List<CandidateEntity>): Analysis =
  Analysis(ContentHash(sourceImage), status.toDomain { candidates.map { it.toDomain() } })

/** 候補は `確認待ち` のときだけ [candidates] で読む。 */
private fun StoredAnalysisStatus.toDomain(candidates: () -> List<Candidate>): AnalysisStatus =
  when (this) {
    StoredAnalysisStatus.NOT_ANALYZED -> AnalysisStatus.NotAnalyzed
    StoredAnalysisStatus.ANALYZING -> AnalysisStatus.Analyzing
    StoredAnalysisStatus.AWAITING_REVIEW -> AnalysisStatus.AwaitingReview(candidates())
    StoredAnalysisStatus.COMPLETED -> AnalysisStatus.Completed
    StoredAnalysisStatus.FAILED -> AnalysisStatus.Failed
  }

/** 候補を読まずに進み具合だけを求める。 */
internal fun StoredAnalysisStatus.toProgress(): ImageProgress = ImageProgress.of(toDomain { emptyList() })

internal fun Candidate.toEntity(position: Int) = CandidateEntity(
  sourceImage = sourceImage.value,
  position = position,
  fn = fn?.value,
  details = details.toColumns(),
  // 並びを固定し、同じ候補が同じ JSON になるようにする。
  qrValues = qrValues.map { StoredQrValue(it.field.name, it.value.value) }.sortedWith(compareBy({ it.field }, { it.value })),
)

internal fun CandidateEntity.toDomain() = Candidate(
  sourceImage = ContentHash(sourceImage),
  fn = PropertyValue.of(fn),
  details = details.toDomain(),
  // 知らない項目名（新しい版が書いた値）と空の値は読み飛ばす。
  qrValues =
    qrValues.mapNotNullTo(HashSet()) { stored ->
      val field = CardField.entries.firstOrNull { it.name == stored.field } ?: return@mapNotNullTo null
      PropertyValue.of(stored.value)?.let { QrValue(field, it) }
    },
)

internal fun Card.toEntity(
  sourceImage: ContentHash,
  provenance: ProvenanceColumns? = null,
  createdAt: Long? = null,
  editedFields: Set<CardField> = emptySet(),
) = CardEntity(
  uid = uid.toString(),
  sourceImage = sourceImage.value,
  fn = fn.value,
  details = details.toColumns(),
  provenance = provenance,
  createdAt = createdAt,
  // 並びを固定し、同じ集合が同じ JSON になるようにする。
  editedFields = editedFields.map { it.name }.sorted(),
)

/** 手で直した項目。知らない名前（新しい版が書いた値）は読み飛ばす。 */
internal fun CardEntity.editedFieldSet(): Set<CardField> =
  editedFields.mapNotNullTo(LinkedHashSet()) { name -> CardField.entries.firstOrNull { it.name == name } }

internal fun AnalysisProvenance.toColumns() = ProvenanceColumns(model, promptVersion, analyzedAtMillis)

internal fun ProvenanceColumns.toDomain() = AnalysisProvenance(model, promptVersion, analyzedAt)

internal fun CardEntity.toDomain(): Card = Card.of(
  uid = Uid(UUID.fromString(uid)),
  fn = requireNotNull(PropertyValue.of(fn)) { "Stored card has an empty FN" },
  details = details.toDomain(),
)

internal fun SavedCardRow.toDomain() = SavedCard(
  card = card.toDomain(),
  sourceImage = ContentHash(card.sourceImage),
  readCandidateCount = candidateCount,
  provenance = card.provenance?.toDomain(),
  registeredAtMillis = card.createdAt,
)

private fun CardDetails.toColumns() = DetailsColumns(
  fnAlt = fnAlt?.value,
  n = n?.value,
  org = org?.value,
  orgAlt = orgAlt?.value,
  orgUnit = orgUnit?.value,
  title = title?.value,
  tel = tel.map { it.value },
  telCell = telCell.map { it.value },
  fax = fax.map { it.value },
  email = email.map { it.value },
  adr = adr?.value,
  urls = url.map { it.value },
  social = social.map { StoredSocialProfile(it.service?.value, it.value.value) },
  note = note?.value,
)

private fun DetailsColumns.toDomain() = CardDetails.fromRaw(
  fnAlt = fnAlt,
  n = n,
  org = org,
  orgAlt = orgAlt,
  orgUnit = orgUnit,
  title = title,
  tel = tel,
  telCell = telCell,
  fax = fax,
  email = email,
  adr = adr,
  url = urls,
  social = social.mapNotNull { SocialProfile.of(it.service, it.value) },
  note = note,
)
