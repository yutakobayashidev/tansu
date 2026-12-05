package com.yutakobayashi.yosuga

import android.app.Application
import android.content.Context
import androidx.work.WorkManager
import com.yutakobayashi.yosuga.data.analysis.AnalysisClientProvider
import com.yutakobayashi.yosuga.data.analysis.AnalysisQueue
import com.yutakobayashi.yosuga.data.analysis.AnalysisRunner
import com.yutakobayashi.yosuga.data.analysis.AnalysisStep
import com.yutakobayashi.yosuga.data.analysis.BackgroundAnalysis
import com.yutakobayashi.yosuga.data.analysis.StartedWorkMarkers
import com.yutakobayashi.yosuga.data.analysis.WorkManagerAnalysisQueue
import com.yutakobayashi.yosuga.data.auth.AuthMethodSelection
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod
import com.yutakobayashi.yosuga.data.auth.SharedPreferencesAuthMethodSelectionStore
import com.yutakobayashi.yosuga.data.auth.buildAuthMethodRegistry
import com.yutakobayashi.yosuga.data.capture.DocumentScanner
import com.yutakobayashi.yosuga.data.capture.MlKitDocumentScanner
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.data.contacts.AndroidContactsAccess
import com.yutakobayashi.yosuga.data.contacts.ContactsSync
import com.yutakobayashi.yosuga.data.contacts.PersistentContactSyncStore
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.SafFolderAccess
import com.yutakobayashi.yosuga.data.folder.SharedPreferencesFolderStore
import com.yutakobayashi.yosuga.data.qr.MlKitQrCodeScanner
import com.yutakobayashi.yosuga.data.qr.QrCodeScanner
import com.yutakobayashi.yosuga.data.settings.ByoSettingsRepository
import com.yutakobayashi.yosuga.data.settings.ConnectionChecker
import com.yutakobayashi.yosuga.data.settings.KeystoreSecretCipher
import com.yutakobayashi.yosuga.data.settings.ModelsEndpointConnectionChecker
import com.yutakobayashi.yosuga.data.settings.SharedPreferencesByoSettingsStore
import com.yutakobayashi.yosuga.export.CardExporter
import com.yutakobayashi.yosuga.ui.detail.CopiedImages
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class YosugaApplication : Application() {
  val container: AppContainer by lazy { AppContainer(this) }
}

/** アプリ全体で共有する依存。 */
class AppContainer(context: Context) {
  val byoSettingsRepository: ByoSettingsRepository by lazy {
    ByoSettingsRepository(
      store =
        SharedPreferencesByoSettingsStore(
          context.getSharedPreferences(SharedPreferencesByoSettingsStore.FILE_NAME, Context.MODE_PRIVATE)
        ),
      cipher = KeystoreSecretCipher(),
      ioDispatcher = Dispatchers.IO,
    )
  }

  /** アプリのプロセスと同じ寿命で動かす処理のスコープ。 */
  private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private val byoAuthMethod: ByoAuthMethod by lazy {
    ByoAuthMethod(byoSettingsRepository, byoSettingsRepository.isComplete)
  }

  /** 選んだ認証方式。選べる方式は BYO と、`yosuga.siwc=true` のビルドだけに入る SIWC。 */
  val authMethodSelection: AuthMethodSelection by lazy {
    AuthMethodSelection(
      registry = buildAuthMethodRegistry(byoAuthMethod, context),
      store =
        SharedPreferencesAuthMethodSelectionStore(
          context.getSharedPreferences(SharedPreferencesAuthMethodSelectionStore.FILE_NAME, Context.MODE_PRIVATE)
        ),
      scope = appScope,
    )
  }

  val connectionChecker: ConnectionChecker by lazy {
    ModelsEndpointConnectionChecker(byoSettingsRepository, Dispatchers.IO)
  }

  /** プロセスごとに 1 つだけ開く。[YosugaDatabase.build] を参照。 */
  private val database: YosugaDatabase by lazy {
    YosugaDatabase.build(context) {
      // DB を作り直したら、名刺画像の行も消えている。行を失った複製と共有用の写しを消す。
      File(context.filesDir, SOURCE_IMAGE_DIRECTORY).deleteRecursively()
      File(context.cacheDir, SHARED_IMAGE_DIRECTORY).deleteRecursively()
    }
  }

  val cardRepository: CardRepository by lazy {
    CardRepository(
      database,
      SourceImageFiles(File(context.filesDir, SOURCE_IMAGE_DIRECTORY)),
      SharedImageFiles(File(context.cacheDir, SHARED_IMAGE_DIRECTORY)),
      Dispatchers.IO,
    )
  }

  /**
   * 解析クライアントを返す認証方式の差し替え。debug ビルドの E2E で、HTTP を使わない偽物を入れる。
   *
   * `null` なら選んだ認証方式を使う。
   * [analysisRunner] は解析のたびにこの値を読むので、差し替えた後に始めた解析から新しい値を使う。
   */
  @Volatile var analysisClientOverride: AnalysisClientProvider? = null

  /**
   * QR コードの読み取りの差し替え。debug ビルドの E2E で、ML Kit のモデルを取得できない端末（Google Play の無い
   * エミュレータなど）でも QR の値を重ねた画面を確かめるために使う。`null` なら ML Kit で読む。
   */
  @Volatile var qrCodeScannerOverride: QrCodeScanner? = null

  private val qrCodeScanner: QrCodeScanner by lazy { MlKitQrCodeScanner() }

  val analysisRunner: AnalysisRunner by lazy {
    AnalysisRunner(
      repository = cardRepository,
      clientProvider = { (analysisClientOverride ?: authMethodSelection).analysisClient() },
      qrCodeScanner = { image -> (qrCodeScannerOverride ?: qrCodeScanner).scan(image) },
      ioDispatcher = Dispatchers.IO,
    )
  }

  val cardExporter: CardExporter by lazy {
    CardExporter(cardRepository, File(context.cacheDir, EXPORT_DIRECTORY), ioDispatcher = Dispatchers.IO)
  }

  /** 連絡先との同期（ADR 0018）。同期先を選んでいなければ、何も読み書きしない。 */
  val contactsSync: ContactsSync by lazy {
    ContactsSync(
      cards = cardRepository,
      contacts = AndroidContactsAccess(context),
      store =
        PersistentContactSyncStore(
          context.getSharedPreferences(PersistentContactSyncStore.FILE_NAME, Context.MODE_PRIVATE),
          database,
        ),
      photo = cardExporter::photoOf,
      ioDispatcher = Dispatchers.IO,
    )
  }

  init {
    // 起動時と、保存済みの名刺が変わるたびに、連絡先へ写す。同期先を選んでいなければ何もしない。
    appScope.launch { cardRepository.revision.collect { contactsSync.sync() } }
  }

  /** 画像詳細と保存済みの一覧で共有し、画面を行き来しても縮小画像を読み直さない。 */
  val copiedImages: CopiedImages by lazy { CopiedImages(Dispatchers.IO) }

  /** 撮影に使うドキュメントスキャナ（ADR 0014）。 */
  val documentScanner: DocumentScanner by lazy { MlKitDocumentScanner(context) }

  val folderAccess: SafFolderAccess by lazy { SafFolderAccess(context.contentResolver) }

  val folderRepository: FolderRepository by lazy {
    FolderRepository(
      store =
        SharedPreferencesFolderStore(
          context.getSharedPreferences(SharedPreferencesFolderStore.FILE_NAME, Context.MODE_PRIVATE)
        ),
      access = folderAccess,
      database = database,
      cards = cardRepository,
      ioDispatcher = Dispatchers.IO,
    )
  }

  private val workManagerQueue: WorkManagerAnalysisQueue by lazy {
    WorkManagerAnalysisQueue(WorkManager.getInstance(context), appScope)
  }

  /**
   * 解析の列。画像 1 枚を WorkManager の仕事 1 つにし、アプリを閉じても続け、起動時に残りを再開する（ADR 0015・0023）。
   */
  val analysisQueue: AnalysisQueue
    get() = workManagerQueue

  /** WorkManager の仕事から呼ぶ、1 枚ぶんの解析（ADR 0023）。 */
  val backgroundAnalysis: BackgroundAnalysis by lazy {
    BackgroundAnalysis(
      step = AnalysisStep(folderRepository, analysisRunner),
      progress = workManagerQueue,
      markers =
        StartedWorkMarkers(context.getSharedPreferences(StartedWorkMarkers.FILE_NAME, Context.MODE_PRIVATE)),
    )
  }

  private companion object {
    const val SOURCE_IMAGE_DIRECTORY = "source-images"

    /** res/xml/export_paths.xml の `cache-path` と揃える。 */
    const val EXPORT_DIRECTORY = "exports"

    /** 共有する名刺画像の写し。[EXPORT_DIRECTORY] の下に置き、同じ `cache-path` で渡す。 */
    const val SHARED_IMAGE_DIRECTORY = "exports/images"
  }
}

val Context.appContainer: AppContainer
  get() = (applicationContext as YosugaApplication).container
