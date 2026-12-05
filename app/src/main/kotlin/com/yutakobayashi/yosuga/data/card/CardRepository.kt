package com.yutakobayashi.yosuga.data.card

import androidx.room.withTransaction
import com.yutakobayashi.yosuga.data.card.StoredAnalysisStatus.ANALYZING
import com.yutakobayashi.yosuga.data.card.StoredAnalysisStatus.AWAITING_REVIEW
import com.yutakobayashi.yosuga.data.card.StoredAnalysisStatus.COMPLETED
import com.yutakobayashi.yosuga.data.card.StoredAnalysisStatus.FAILED
import com.yutakobayashi.yosuga.data.card.StoredAnalysisStatus.NOT_ANALYZED
import com.yutakobayashi.yosuga.domain.Analysis
import com.yutakobayashi.yosuga.domain.AnalysisProvenance
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.fieldsDifferingFrom
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.CardEdits
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.ImageProgress
import com.yutakobayashi.yosuga.domain.SavedCard
import com.yutakobayashi.yosuga.domain.SourceImage
import com.yutakobayashi.yosuga.domain.TwoSidedCard
import com.yutakobayashi.yosuga.domain.Uid
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 名刺画像の取り込みから、解析の状態遷移、名刺の確定までを保存する。
 *
 * 名刺画像の複製は、参照する名刺が 0 件になった時点（レビューを終えたとき、または名刺を削除したとき）で消す。
 * 複製から作った共有用の写しも同時に消す。両面の名刺（ADR 0014）では、表の複製を消すときに裏の複製も消す。
 * ファイルの書き込みと削除が食い違わないよう、変更はすべて直列に実行する。
 */
class CardRepository(
  private val database: YosugaDatabase,
  private val files: SourceImageFiles,
  private val sharedImages: SharedImageFiles,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  /** 今の時刻（エポックからのミリ秒）。名刺を最初に保存した時刻に使う。 */
  private val now: () -> Long = System::currentTimeMillis,
) {
  private val dao = database.cardDao()
  private val mutex = Mutex()

  /**
   * 名刺画像を取り込み、その解析を返す。[input] は読み切って閉じる。
   *
   * 同じ内容の名刺画像が既にあれば、新しい解析を作らず既存の解析を返す。
   */
  suspend fun import(input: InputStream): Analysis = write {
    val image = files.copy(input)
    database.withTransaction {
      dao.insertSourceImage(image.toEntity())
      dao.insertAnalysis(AnalysisEntity(image.contentHash.value, NOT_ANALYZED))
      loadAnalysis(image.contentHash)
    }
  }

  /**
   * 両面の名刺の表と裏の組を記録する（ADR 0014）。撮影した画像をフォルダに保存した時点で呼ぶ。
   *
   * 同じ表の組が既にあれば、新しい裏で置き換える。
   */
  suspend fun recordTwoSided(card: TwoSidedCard): Unit = write {
    dao.insertTwoSided(TwoSidedCardEntity(card.front.value, card.back.value))
  }

  /** 表か裏が [hashes] のいずれかである組。 */
  suspend fun twoSided(hashes: Collection<ContentHash>): List<TwoSidedCard> = withContext(ioDispatcher) {
    hashes
      .map { it.value }
      .distinct()
      .chunked(QUERY_CHUNK / 2)
      .flatMap { dao.twoSided(it) }
      .distinct()
      .map { TwoSidedCard(ContentHash(it.frontImage), ContentHash(it.backImage)) }
  }

  /** [front] が両面の名刺の表なら、裏の内容ハッシュを返す。 */
  suspend fun backOf(front: ContentHash): ContentHash? = withContext(ioDispatcher) {
    dao.backOf(front.value)?.let(::ContentHash)
  }

  /**
   * 両面の名刺の表 [front] について、取り込み済みの裏の名刺画像を返す。片面か、裏をまだ取り込んでいなければ `null`。
   */
  suspend fun backImage(front: ContentHash): SourceImage? = withContext(ioDispatcher) {
    dao.backOf(front.value)?.let { dao.sourceImage(it) }?.toDomain()
  }

  /**
   * 両面の名刺の表 [front] の裏を取り込む。[input] は読み切って閉じる。
   *
   * 裏は表と一緒に解析するので、裏だけの解析は作らない。取り込んだ内容が記録した裏と違えば
   * （読む間にファイルが変わったなど）、取り込まずに [IOException] を投げる。
   */
  suspend fun importBack(front: ContentHash, input: InputStream): SourceImage = write {
    val back = checkNotNull(dao.backOf(front.value)) { "$front is not the front of a two-sided card" }
    val image = files.copy(input)
    if (image.contentHash.value != back) {
      if (dao.sourceImage(image.contentHash.value) == null) files.delete(image.copiedFile)
      throw IOException("The back of $front has changed")
    }
    dao.insertSourceImage(image.toEntity())
    image
  }

  suspend fun analysis(sourceImage: ContentHash): Analysis? = withContext(ioDispatcher) {
    database.withTransaction { loadAnalysisOrNull(sourceImage) }
  }

  /**
   * [sourceImages] それぞれの進み具合を返す。取り込んでいない名刺画像は [ImageProgress.Unprocessed]。
   */
  suspend fun progress(sourceImages: Collection<ContentHash>): Map<ContentHash, ImageProgress> =
    withContext(ioDispatcher) {
      val chunks = sourceImages.map { it.value }.distinct().chunked(QUERY_CHUNK)
      val saved = chunks.flatMapTo(HashSet()) { dao.sourceImagesWithCards(it) }
      val stored = chunks
        .flatMap { dao.analyses(it) }
        .associate { analysis ->
          val progress = analysis.status.toProgress()
          // 保存済みの名刺がある画像は、解析し直しの途中や失敗でも `完了` として見せる（ADR 0016）。
          // 名刺は、新しい結果を確認して保存するまで残っている。
          analysis.sourceImage to
            if (progress == ImageProgress.Unprocessed && analysis.sourceImage in saved) ImageProgress.Completed else progress
        }
      sourceImages.associateWith { stored[it.value] ?: ImageProgress.Unprocessed }
    }

  suspend fun sourceImage(contentHash: ContentHash): SourceImage? = withContext(ioDispatcher) {
    dao.sourceImage(contentHash.value)?.toDomain()
  }

  fun file(image: SourceImage): File = files.resolve(image.copiedFile)

  suspend fun cards(sourceImage: ContentHash): List<Card> = withContext(ioDispatcher) {
    dao.cards(sourceImage.value).map { it.toDomain() }
  }

  /** すべての保存済みの名刺を、保存した順に返す。 */
  suspend fun savedCards(): List<SavedCard> = withContext(ioDispatcher) {
    dao.savedCards().map { it.toDomain() }
  }

  /**
   * `未解析` または `失敗` の解析を `解析中` にする。
   *
   * [again] が真なら、`確認待ち`・`完了` の解析も `解析中` に戻し、解析し直す（ADR 0016）。
   * 確認待ちだった候補は捨てる。保存済みの名刺は、解析し直した結果を確定するまで残す。
   */
  suspend fun startAnalysis(sourceImage: ContentHash, again: Boolean = false): Unit = write {
    val from = if (again) listOf(NOT_ANALYZED, FAILED, AWAITING_REVIEW, COMPLETED) else listOf(NOT_ANALYZED, FAILED)
    // 確認待ちだった候補は、ここでは消さない。新しい読み取り結果を記録するときに置き換える。
    // 解析し直しが失敗しても、前の読み取り結果に戻れる（[restorePreviousResult]）。
    transition(sourceImage, from = from, to = ANALYZING)
  }

  /**
   * `解析中` の解析に読み取り結果を記録し、`確認待ち` にする。候補が 0 件なら該当なし。
   *
   * 候補の件数も記録する。レビューの後も残り、書き出しで `PHOTO` を埋め込むかを決める。
   */
  suspend fun recordReadResult(
    sourceImage: ContentHash,
    candidates: List<Candidate>,
    provenance: AnalysisProvenance? = null,
  ): Unit =
    write {
      require(candidates.all { it.sourceImage == sourceImage }) {
        "Candidates must come from the analyzed source image"
      }
      database.withTransaction {
        transition(sourceImage, from = listOf(ANALYZING), to = AWAITING_REVIEW)
        // 保存済みの名刺があるのは、解析し直したとき（ADR 0016）。その名刺の `PHOTO` の有無を決める件数は、
        // 解析し直した結果を確定するまで変えない。
        if (dao.cardCount(sourceImage.value) == 0) dao.setCandidateCount(sourceImage.value, candidates.size)
        // この読み取り結果の由来（ADR 0017）。確定した名刺には、確定のときに写す。
        dao.setProvenance(sourceImage.value, provenance?.model, provenance?.promptVersion, provenance?.analyzedAtMillis)
        // 解析し直したときは、前の読み取り結果の候補が残っている。新しい結果で置き換える。
        dao.deleteCandidates(sourceImage.value)
        dao.insertCandidates(candidates.mapIndexed { index, candidate -> candidate.toEntity(index) })
      }
    }

  /** `解析中` の解析を `失敗` にする。解析し直しの前に確認待ちだった候補は残す。 */
  suspend fun recordFailure(sourceImage: ContentHash): Unit = write {
    transition(sourceImage, from = listOf(ANALYZING), to = FAILED)
  }

  /**
   * リクエストを送れなかった解析を、送る前の状態に戻す（ADR 0023）。
   *
   * 初めての解析なら `未解析` に戻す。相手に何も届いていないので、失敗した解析として残さない。列は、あとで
   * 送り直してよい。解析し直し（候補か保存済みの名刺がある）なら `失敗` にし、ほかの失敗と同じに扱う。
   */
  suspend fun recordNotSent(sourceImage: ContentHash): Unit = write {
    database.withTransaction {
      val fresh = dao.candidateCount(sourceImage.value) == 0 && dao.cardCount(sourceImage.value) == 0
      transition(sourceImage, from = listOf(ANALYZING), to = if (fresh) NOT_ANALYZED else FAILED)
    }
  }

  /**
   * `失敗` の解析に、解析し直す前の読み取り結果（候補）が残っているか。
   *
   * 確認待ちの名刺に裏を足して解析し直し、それが失敗したときに残る（ADR 0016）。
   */
  suspend fun hasPreviousResult(sourceImage: ContentHash): Boolean = withContext(ioDispatcher) {
    database.withTransaction { hasPreviousResultInTransaction(sourceImage) }
  }

  /**
   * `失敗` の解析を、残っている前の読み取り結果の `確認待ち` に戻す。戻せたら `true`。
   *
   * 前の読み取り結果は、足した裏を含まない。利用者が選んだときだけ呼ぶ。
   */
  suspend fun restorePreviousResult(sourceImage: ContentHash): Boolean = write {
    database.withTransaction {
      if (!hasPreviousResultInTransaction(sourceImage)) return@withTransaction false
      transition(sourceImage, from = listOf(FAILED), to = AWAITING_REVIEW)
      true
    }
  }

  private suspend fun hasPreviousResultInTransaction(sourceImage: ContentHash): Boolean =
    dao.analysis(sourceImage.value)?.status == FAILED && dao.candidateCount(sourceImage.value) > 0

  /**
   * `確認待ち` の解析のレビューを終え、確定した [cards] を保存して `完了` にする。
   *
   * 名刺画像を参照する名刺が 0 件なら、名刺画像と解析を消し、複製したファイルも削除する。
   *
   * 解析し直した名刺画像（ADR 0016）に保存済みの名刺があれば、[cards] で置き換える。氏名（`FN` か `fn_alt`）が
   * 一致する名刺は `UID` を引き継ぎ、連絡先アプリへ取り込み直したときに同じ人が 2 件にならないようにする。
   * [cards] が 0 件なら置き換えず、保存済みの名刺を残す。「保存せずに閉じる」で名刺を失わせない。
   */
  suspend fun completeReview(
    sourceImage: ContentHash,
    cards: List<Card>,
    merges: List<Card> = emptyList(),
    keptSeparate: List<Pair<Uid, Uid>> = emptyList(),
    edited: Map<Uid, Set<CardField>> = emptyMap(),
  ): ReviewOutcome = write {
    val discarded = database.withTransaction {
      val reviewed = dao.candidates(sourceImage.value).size
      val provenance = dao.analysis(sourceImage.value)?.provenance
      transition(sourceImage, from = listOf(AWAITING_REVIEW), to = COMPLETED)
      dao.deleteCandidates(sourceImage.value)
      val previousRows = dao.cards(sourceImage.value)
      val previous = previousRows.map { it.toDomain() }
      // 解析し直して同じ UID を引き継ぐ名刺は、最初に保存した時刻も引き継ぐ。
      val createdAt = previousRows.associate { it.uid to it.createdAt }
      val savedAt = now()
      // 置き換わる名刺にまとめてつないでいた画像（ADR 0019）。同じ UID が残る名刺には、つなぎ直す。
      val links = previous.associate { it.uid to dao.mergedImages(it.uid.toString()) }
      var unlinked = emptyList<String>()
      val storedUids = HashMap<Uid, Uid>()
      if (previous.isEmpty() || cards.isNotEmpty() || merges.isNotEmpty()) {
        if (previous.isNotEmpty()) {
          dao.deleteCards(sourceImage.value)
          dao.setCandidateCount(sourceImage.value, reviewed)
        }
        val saved = cards.keepingUidsOf(previous)
        dao.insertCards(
          cards.zip(saved).map { (before, card) ->
            val uid = card.uid.toString()
            // 手で直した値を残した項目は、手で直した項目として覚え続ける（ADR 0024）。
            card.toEntity(
              sourceImage,
              provenance,
              if (uid in createdAt) createdAt[uid] else savedAt,
              edited[before.uid].orEmpty(),
            )
          }
        )
        // 解析し直した名刺は、前の名刺の UID を引き継ぐことがある。「別人」の組も、保存した UID で覚える。
        cards.zip(saved).forEach { (before, after) -> storedUids[before.uid] = after.uid }
        val kept = saved.mapTo(HashSet()) { it.uid }
        for ((uid, images) in links) {
          if (uid in kept) {
            dao.insertMergedImages(images.map { CardMergedImageEntity(uid.toString(), it) })
          } else {
            unlinked = unlinked + images
          }
        }
      }
      // 保存済みの名刺とまとめた候補（ADR 0019）。保存済みの名刺を書き換え、この名刺画像をつなぐ。
      for (merged in merges) {
        val existing = checkNotNull(dao.card(merged.uid.toString())) { "Card ${merged.uid} to merge into is missing" }
        // 由来は、残す名刺の名刺画像を解析したときのものを保つ。
        dao.updateCard(
          merged.toEntity(ContentHash(existing.sourceImage), existing.provenance, existing.createdAt, existing.editedFieldSet())
        )
        if (existing.sourceImage != sourceImage.value) {
          dao.insertMergedImages(listOf(CardMergedImageEntity(merged.uid.toString(), sourceImage.value)))
        }
      }
      // 置き換えで消えた名刺がまとめていた画像は、まとめ先が 1 件に決まるなら、そこへつなぎ直して残す。
      merges.singleOrNull()?.let { target ->
        val own = checkNotNull(dao.card(target.uid.toString())).sourceImage
        dao.insertMergedImages((unlinked.distinct() - own).map { CardMergedImageEntity(target.uid.toString(), it) })
      }
      dao.insertKeptSeparate(keptSeparate.map { (a, b) -> keptSeparateEntity(storedUids[a] ?: a, storedUids[b] ?: b) })
      discardIfUnreferenced(sourceImage) + unlinked.distinct().flatMap { discardIfUnreferenced(ContentHash(it)) }
    }
    discarded.forEach(::deleteFiles)
    _revision.update { it + 1 }
    if (discarded.isEmpty()) ReviewOutcome.CardsSaved else ReviewOutcome.SourceImageDiscarded
  }

  /** 名刺が 1 件以上残っている名刺画像と、その名刺。最後に名刺を保存した画像から並べる。 */
  suspend fun savedImages(): List<SavedImage> = withContext(ioDispatcher) {
    database.withTransaction {
      dao.sourceImagesWithCards().map { image ->
        val cards = dao.cards(image.contentHash)
        SavedImage(
          image.toDomain(),
          cards.map { it.toDomain() },
          back = dao.backOf(image.contentHash)?.let { dao.sourceImage(it) }?.toDomain(),
          registeredAt = cards.mapNotNull { row -> row.createdAt?.let { Uid(UUID.fromString(row.uid)) to it } }.toMap(),
        )
      }
    }
  }

  /**
   * [sourceImage] から保存した名刺 [uid] を削除する（ADR 0005）。
   *
   * 名刺画像を参照する名刺が 0 件になったら、名刺画像と解析を消し、アプリ内の複製も削除する。
   * フォルダにある原本は、このクラスからは読み書きしないので残る。
   */
  suspend fun deleteCard(sourceImage: ContentHash, uid: Uid): CardDeletionOutcome = write {
    var ownDiscarded = false
    val discarded = database.withTransaction {
      val merged = dao.mergedImages(uid.toString())
      check(dao.deleteCard(sourceImage.value, uid.toString()) == 1) {
        "Card $uid of $sourceImage does not exist"
      }
      // 名刺を消すと、まとめてつないでいた名刺画像のつながりも消える。ほかから使われていなければ一緒に消す。
      val own = discardIfUnreferenced(sourceImage)
      ownDiscarded = own.isNotEmpty()
      own + merged.flatMap { discardIfUnreferenced(ContentHash(it)) }
    }
    discarded.forEach(::deleteFiles)
    _revision.update { it + 1 }
    when {
      ownDiscarded -> CardDeletionOutcome.SourceImageDiscarded
      dao.cardCount(sourceImage.value) == 0 -> CardDeletionOutcome.NoCardsLeft
      else -> CardDeletionOutcome.CardsRemain
    }
  }

  /**
   * 名刺画像 [sourceImage] にかかわるアプリ内のデータをすべて消す（ADR 0016）。
   *
   * 保存した名刺・解析・候補・複製・共有用の写しと、表と裏の組の記録を消す。裏の名刺画像も、
   * ほかから参照されていなければ消す。取り込んでいない画像なら、組の記録だけを消す。
   * フォルダの画像は、このクラスからは読み書きしない。
   */
  suspend fun purge(sourceImage: ContentHash): Unit = write {
    val discarded = database.withTransaction {
      val removed =
        if (dao.sourceImage(sourceImage.value) == null) {
          emptyList()
        } else {
          val merged = dao.cards(sourceImage.value).flatMap { dao.mergedImages(it.uid) }.distinct()
          dao.deleteCards(sourceImage.value)
          // この名刺画像が、ほかの名刺にまとめてつながっていれば、そのつながりも外す。
          dao.deleteMergedImageLinks(sourceImage.value)
          discardIfUnreferenced(sourceImage, force = true) + merged.flatMap { discardIfUnreferenced(ContentHash(it)) }
        }
      dao.deleteTwoSided(sourceImage.value)
      removed
    }
    discarded.forEach(::deleteFiles)
    _revision.update { it + 1 }
  }

  /**
   * 保存済みの名刺 [absorbed] を、[merged] にまとめる（ADR 0019）。[merged] の `UID` の名刺が残る。
   *
   * [absorbed] の名刺は消し、その名刺画像（とまとめてつないでいた画像）は残す名刺につなぐ。
   * 名刺画像は消えないので、昔の名刺を画像詳細から見返せる。
   */
  suspend fun mergeCards(merged: Card, absorbed: Uid): Unit = write {
    require(merged.uid != absorbed) { "A card cannot be merged into itself" }
    database.withTransaction {
      val survivor = checkNotNull(dao.card(merged.uid.toString())) { "Card ${merged.uid} is missing" }
      val gone = checkNotNull(dao.card(absorbed.toString())) { "Card $absorbed is missing" }
      // 消える名刺の画像と、それにつないでいた画像を、残す名刺につなぎ直す。古いつながりは名刺と一緒に消える。
      val images = (listOf(gone.sourceImage) + dao.mergedImages(absorbed.toString())).distinct() - survivor.sourceImage
      dao.insertMergedImages(images.map { CardMergedImageEntity(merged.uid.toString(), it) })
      check(dao.deleteCardByUid(absorbed.toString()) == 1)
      // 同じ人を最初に保存した時刻として、古いほうを残す。
      val createdAt = listOfNotNull(survivor.createdAt, gone.createdAt).minOrNull()
      dao.updateCard(
        merged.toEntity(ContentHash(survivor.sourceImage), survivor.provenance, createdAt, survivor.editedFieldSet())
      )
    }
    _revision.update { it + 1 }
  }

  /** 保存済みの名刺 [uid]。無ければ `null`。 */
  suspend fun card(uid: Uid): Card? = withContext(ioDispatcher) { dao.card(uid.toString())?.toDomain() }

  /**
   * 保存済みの名刺を、利用者が手で直した内容 [card] に書き換える（ADR 0024）。`UID` で名刺を選ぶ。
   *
   * 値が変わった項目を、手で直した項目として覚える。解析し直した結果を確認するときに、その値を残せる。
   * 名刺が無ければ `false`。値が何も変わっていなければ、何もしない。
   */
  suspend fun editCard(card: Card): Boolean = write {
    val changed =
      database.withTransaction {
        val stored = dao.card(card.uid.toString()) ?: return@withTransaction null
        val fields = card.fieldsDifferingFrom(stored.toDomain())
        if (fields.isNotEmpty()) {
          dao.updateCard(
            card.toEntity(
              ContentHash(stored.sourceImage),
              stored.provenance,
              stored.createdAt,
              stored.editedFieldSet() + fields,
            )
          )
        }
        fields
      } ?: return@write false
    if (changed.isNotEmpty()) _revision.update { it + 1 }
    true
  }

  /**
   * 解析し直した名刺 [cards] のうち、手で直した項目を持つ保存済みの名刺を引き継ぐものと、その名刺（ADR 0024）。
   *
   * キーは [cards] の中の `UID` である。引き継ぐ相手は、[completeReview] が `UID` を引き継ぐ相手と同じである。
   */
  suspend fun editsToCarryOver(sourceImage: ContentHash, cards: List<Card>): Map<Uid, CardEdits> =
    withContext(ioDispatcher) {
      database.withTransaction {
        val rows = dao.cards(sourceImage.value)
        val previous = rows.map { it.toDomain() }
        val editedByUid = rows.associate { it.uid to it.editedFieldSet() }
        val byUid = previous.associateBy { it.uid }
        cards.zip(cards.keepingUidsOf(previous)).mapNotNull { (before, after) ->
          val old = byUid[after.uid] ?: return@mapNotNull null
          val fields = editedByUid[old.uid.toString()].orEmpty()
          if (fields.isEmpty()) null else before.uid to CardEdits(old, fields)
        }.toMap()
      }
    }

  /** 名刺 [uid] にまとめてつないだ名刺画像（ADR 0019）。つないだ順。 */
  suspend fun mergedImages(uid: Uid): List<SourceImage> = withContext(ioDispatcher) {
    dao.mergedImages(uid.toString()).mapNotNull { dao.sourceImage(it)?.toDomain() }
  }

  /**
   * 名刺画像 [sourceImage] がほかの名刺にまとめられていれば、その名刺の名刺画像（ADR 0019）。
   *
   * まとめられた側の名刺画像は名刺を持たないので、画像詳細は、まとめ先の名刺画像で開く。
   */
  suspend fun mergedInto(sourceImage: ContentHash): ContentHash? = withContext(ioDispatcher) {
    dao.imagesMergedInto(sourceImage.value).firstOrNull()?.let(::ContentHash)
  }

  /**
   * 名刺画像 [sourceImage] を消すと一緒に消える、まとめた側の名刺画像（ADR 0019）。
   *
   * [sourceImage] の名刺だけがつないでいて、自分の名刺を持たない名刺画像である。
   */
  suspend fun mergedImagesOnlyOf(sourceImage: ContentHash): List<ContentHash> = withContext(ioDispatcher) {
    database.withTransaction {
      dao.cards(sourceImage.value)
        .flatMap { dao.mergedImages(it.uid) }
        .distinct()
        .filter { merged -> dao.cardCount(merged) == 0 && dao.imagesMergedInto(merged).all { it == sourceImage.value } }
        .map(::ContentHash)
    }
  }

  /** 名刺画像 [sourceImage] の名刺を最初に保存した時刻（エポックからのミリ秒）。分からない名刺は載らない。 */
  suspend fun registeredAt(sourceImage: ContentHash): Map<Uid, Long> = withContext(ioDispatcher) {
    dao.cards(sourceImage.value).mapNotNull { row -> row.createdAt?.let { Uid(UUID.fromString(row.uid)) to it } }.toMap()
  }

  /** 利用者が「別人」と答えた名刺の組（ADR 0019）。 */
  suspend fun keptSeparate(): Set<Set<Uid>> = withContext(ioDispatcher) {
    dao.keptSeparate().mapTo(HashSet()) { setOf(Uid(UUID.fromString(it.firstUid)), Uid(UUID.fromString(it.secondUid))) }
  }

  /** 名刺 [first] と [second] を別人として覚える。重複の候補に二度と出さない。 */
  suspend fun keepSeparate(first: Uid, second: Uid): Unit = write { dao.insertKeptSeparate(listOf(keptSeparateEntity(first, second))) }

  private fun keptSeparateEntity(a: Uid, b: Uid): KeptSeparateEntity {
    val (first, second) = listOf(a.toString(), b.toString()).sorted()
    return KeptSeparateEntity(first, second)
  }

  /**
   * 名刺画像 [sourceImage] の複製から、共有シートへ渡すファイルを作る。
   *
   * 名刺画像がもう無いか、画像として読めなければ `null` を返す。名刺の削除と直列に実行するので、
   * 複製を消した後に写しだけが作られることはない。
   */
  suspend fun shareImage(sourceImage: ContentHash): SharedImage? = write {
    dao.sourceImage(sourceImage.value)?.toDomain()?.let { sharedImages.prepare(files.resolve(it.copiedFile)) }
  }

  /**
   * 名刺画像を参照する名刺が 0 件なら、名刺画像の行を消し（解析と候補も連鎖して消える）、消した名刺画像を返す。
   * 両面の名刺の表なら、ほかから参照されていない裏の名刺画像も消して一緒に返す。何も消さなければ空を返す。
   *
   * 複製のファイルは、呼び出し側がトランザクションをコミットしてから消す。巻き戻ったときに、
   * 行が残っているのにファイルだけが無い状態を作らないためである。表と裏の組の記録は消さない。
   */
  private suspend fun discardIfUnreferenced(sourceImage: ContentHash, force: Boolean = false): List<SourceImage> {
    if (dao.cardCount(sourceImage.value) != 0) return emptyList()
    // まとめた名刺につながっている名刺画像（ADR 0019）は残す。
    if (dao.mergedImageCount(sourceImage.value) != 0) return emptyList()
    // 解析し直している最中か、その確認待ち（ADR 0016）なら、名刺画像と候補を残す。確認の続きができる。
    val status = dao.analysis(sourceImage.value)?.status
    if (!force && (status == ANALYZING || status == AWAITING_REVIEW)) return emptyList()
    val image = dao.sourceImage(sourceImage.value)?.toDomain() ?: return emptyList()
    dao.deleteSourceImage(sourceImage.value)
    val back = dao.backOf(sourceImage.value)?.let { discardBackIfUnreferenced(it, sourceImage.value) }
    return listOfNotNull(image, back)
  }

  /**
   * 表 [front] を消した後で、裏 [back] の名刺画像がどこからも参照されていなければ消して返す。
   *
   * 同じ内容の画像が別に取り込まれて解析や名刺を持つ場合と、別の表の裏でもある場合は残す。
   */
  private suspend fun discardBackIfUnreferenced(back: String, front: String): SourceImage? {
    val image = dao.sourceImage(back)?.toDomain() ?: return null
    val referenced =
      dao.analysis(back) != null || dao.cardCount(back) != 0 || dao.otherFrontsWithBack(back, front) != 0
    if (referenced) return null
    dao.deleteSourceImage(back)
    return image
  }

  /** 消した名刺画像の複製と、そこから作った共有用の写しを削除する。 */
  private fun deleteFiles(image: SourceImage) {
    files.delete(image.copiedFile)
    sharedImages.delete(image.copiedFile)
  }

  /** 氏名が [previous] の名刺と一致する名刺に、その `UID` を引き継ぐ。[previous] の名刺は 1 回ずつしか使わない。 */
  private fun List<Card>.keepingUidsOf(previous: List<Card>): List<Card> {
    val remaining = previous.toMutableList()
    val matched =
      map { card ->
        val keys = card.nameKeys()
        val match = remaining.firstOrNull { old -> old.nameKeys().any { it in keys } } ?: return@map card to false
        remaining -= match
        Card.of(match.uid, card.fn, card.details) to true
      }
    // 氏名で対応が付かなかった名刺が、新旧 1 件ずつだけ残ったら、同じ人とみなす。新しいモデルが氏名を
    // 少し違って読んでも（旧字体・空白など）、同期先で同じ人が 2 件にならないようにする（ADR 0017）。
    val unmatched = matched.count { !it.second }
    val last = remaining.singleOrNull()
    return matched.map { (card, isMatched) ->
      if (!isMatched && unmatched == 1 && last != null) Card.of(last.uid, card.fn, card.details) else card
    }
  }

  private fun Card.nameKeys(): Set<String> =
    listOfNotNull(fn.value, details.fnAlt?.value).mapTo(HashSet()) { it.filterNot(Char::isWhitespace).lowercase() }

  /**
   * 表 [front] に、後から撮った裏 [back] を結び付ける（ADR 0016）。既に裏があれば置き換える。
   */
  suspend fun attachBack(front: ContentHash, back: ContentHash): Unit = write {
    require(front != back) { "The back must differ from the front" }
    database.withTransaction {
      if (dao.replaceBack(front.value, back.value) == 0) dao.insertTwoSided(TwoSidedCardEntity(front.value, back.value))
    }
  }

  private val _revision = MutableStateFlow(0)

  /**
   * 保存済みの名刺が変わるたびに増える番号。連絡先との同期（ADR 0018）が、変わったことを知るのに使う。
   */
  val revision: StateFlow<Int> = _revision.asStateFlow()

  private suspend fun <T> write(block: suspend () -> T): T =
    withContext(ioDispatcher) { mutex.withLock { block() } }

  private suspend fun transition(
    sourceImage: ContentHash,
    from: List<StoredAnalysisStatus>,
    to: StoredAnalysisStatus,
  ) {
    val updated = dao.transition(sourceImage.value, from, to)
    check(updated == 1) {
      val current = dao.analysis(sourceImage.value)?.status
      "Analysis of $sourceImage cannot move from $current to $to"
    }
  }

  private suspend fun loadAnalysis(sourceImage: ContentHash): Analysis =
    checkNotNull(loadAnalysisOrNull(sourceImage)) { "Analysis of $sourceImage is missing" }

  private suspend fun loadAnalysisOrNull(sourceImage: ContentHash): Analysis? {
    val entity = dao.analysis(sourceImage.value) ?: return null
    return entity.toDomain(dao.candidates(sourceImage.value))
  }

  private companion object {
    /** SQLite のバインド変数の上限（既定 999）を超えないよう、IN 句を分ける件数。 */
    const val QUERY_CHUNK = 500
  }
}

/** レビューを終えた結果。 */
enum class ReviewOutcome {
  /** 名刺が 1 件以上残り、名刺画像を保持した。 */
  CardsSaved,

  /** 名刺が 0 件になったため、名刺画像の複製を削除した。 */
  SourceImageDiscarded,
}

/** 保存済みの名刺を削除した結果。 */
enum class CardDeletionOutcome {
  /** 同じ名刺画像から保存した名刺が、まだ 1 件以上残っている。 */
  CardsRemain,

  /** 名刺が 0 件になったため、名刺画像の複製を削除した。フォルダの原本は残っている。 */
  SourceImageDiscarded,

  /**
   * 名刺は 0 件になったが、名刺画像は残した。解析し直している最中か、その確認待ちである（ADR 0016）。
   */
  NoCardsLeft,
}

/**
 * 名刺を 1 件以上保存した名刺画像と、そこから保存した名刺。[cards] は保存した順。
 *
 * [back] は両面の名刺（ADR 0014）の裏の名刺画像で、片面なら `null`。[image] が表になる。
 */
data class SavedImage(
  val image: SourceImage,
  val cards: List<Card>,
  val back: SourceImage? = null,
  /** 名刺を最初に保存した時刻（エポックからのミリ秒）。分からない名刺は載らない。 */
  val registeredAt: Map<Uid, Long> = emptyMap(),
)
