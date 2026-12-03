package dev.yutakobayashi.tansu.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.yutakobayashi.tansu.R
import dev.yutakobayashi.tansu.data.auth.AuthMethodSelection
import dev.yutakobayashi.tansu.data.auth.AuthMethodSelectionStore
import dev.yutakobayashi.tansu.data.auth.ByoAuthMethod
import dev.yutakobayashi.tansu.data.auth.SiwcDependencies
import dev.yutakobayashi.tansu.data.auth.buildAuthMethodRegistry
import dev.yutakobayashi.tansu.siwc.Siwc
import dev.yutakobayashi.tansu.siwc.SiwcAuthState
import dev.yutakobayashi.tansu.siwc.SiwcSignInError
import dev.yutakobayashi.tansu.ui.home.HomeTestTags
import dev.yutakobayashi.tansu.ui.review.ReviewScreen
import dev.yutakobayashi.tansu.ui.review.ReviewTestTags
import dev.yutakobayashi.tansu.ui.review.ReviewUiState
import dev.yutakobayashi.tansu.ui.theme.TansuTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** `tansu.siwc=true` のビルドだけで走る。認証方式の登録は実際の配線を使う。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// 一般的なスマホの画面。Robolectric の既定（320x470dp）では画面外になる要素がある。
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class FlaggedAuthMethodScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private fun string(id: Int) = composeTestRule.activity.getString(id)

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private lateinit var selection: AuthMethodSelection

  private class InMemoryStore : AuthMethodSelectionStore {
    var stored: String? = null

    override fun read(): String? = stored

    override fun write(id: String) {
      stored = id
    }
  }

  @Before
  fun setUp() {
    val context = composeTestRule.activity
    // 端末に残ったサインインを消し、未サインインから始める。
    runBlocking { SiwcDependencies.get(context).launcher.session.signOut() }
    // BYO は設定済みとする。選んだ方式だけを見ることを確かめるため。
    val byo = ByoAuthMethod({ null }, MutableStateFlow(true))
    selection = AuthMethodSelection(buildAuthMethodRegistry(byo, context), InMemoryStore(), scope)
  }

  @After
  fun tearDown() {
    scope.cancel()
  }

  @Test
  fun signedOutChatGpt_disablesAnalysisEvenWhenByoIsConfigured() {
    // AC13: 選んだ認証方式（ChatGPT）が使えなければ、BYO が設定済みでも解析ボタンは無効。
    composeTestRule.runOnUiThread { selection.select("siwc") }
    composeTestRule.setContent {
      val ready by selection.isReady.collectAsState()
      val selected by selection.selectedId.collectAsState()
      CompositionLocalProvider(LocalSelectedAuthMethod provides selected) {
        TansuTheme {
          ReviewScreen(
            title = "card.jpg",
            state = ReviewUiState.NotAnalyzed(),
            isSettingsComplete = ready,
            onBack = {},
            onOpenSettings = {},
            onAnalyze = {},
            onSelect = { _, _ -> },
            onSave = {},
          )
        }
      }
    }

    composeTestRule.onNodeWithTag(ReviewTestTags.ANALYZE_BUTTON).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(HomeTestTags.SETTINGS_REQUIRED_NOTICE).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_settings_required_body)).assertIsDisplayed()

    // API キーに戻すと、設定済みの BYO で解析できる。
    composeTestRule.runOnUiThread { selection.select(ByoAuthMethod.ID) }
    composeTestRule.onNodeWithTag(ReviewTestTags.ANALYZE_BUTTON).assertIsEnabled()
    composeTestRule.onNodeWithTag(HomeTestTags.SETTINGS_REQUIRED_NOTICE).assertDoesNotExist()
  }

  @Test
  fun settings_showChoiceAndChatGptSignInWithConsent() {
    composeTestRule.setContent {
      val selected by selection.selectedId.collectAsState()
      TansuTheme {
        SettingsScreen(
          uiState = SettingsUiState(),
          onBack = {},
          onBaseUrlChange = {},
          onModelChange = {},
          onApiKeyChange = {},
          onSave = {},
          onCheckConnection = {},
          authMethods = selection.methods.map { it.id },
          selectedAuthMethod = selected,
          onSelectAuthMethod = selection::select,
        )
      }
    }

    composeTestRule.onNodeWithTag(SettingsTestTags.AUTH_METHOD).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SettingsTestTags.authMethodOption(ByoAuthMethod.ID)).assertIsSelected()
    composeTestRule.onNodeWithTag(SettingsTestTags.BASE_URL).assertIsDisplayed()

    composeTestRule.onNodeWithTag(SettingsTestTags.authMethodOption("siwc")).performClick()

    composeTestRule.onNodeWithTag(SettingsTestTags.BASE_URL).assertDoesNotExist()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.STATUS).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_status_signed_out)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_OUT).assertDoesNotExist()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.MODEL).assertIsNotEnabled()

    // サインインの前に、名刺画像の送り先と利用枠の説明を出す。キャンセルならブラウザを開かない。
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_IN).performClick()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.CONSENT).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_consent_cancel)).performClick()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.CONSENT).assertDoesNotExist()
    composeTestRule.onNodeWithText(string(R.string.siwc_status_signed_out)).assertIsDisplayed()
  }

  @Test
  fun planUsageDisabled_offersApiKeyOrAllowAgainWithoutSignInError() {
    // #62: 同意を断った・スコープが付与されなかったときは、サインインの失敗にせず、API キーかもう一度許可かを選ばせる。
    composeTestRule.runOnUiThread { selection.select("siwc") }
    var signInRequests = 0
    composeTestRule.setContent {
      val selected by selection.selectedId.collectAsState()
      TansuTheme {
        SettingsScreen(
          uiState = SettingsUiState(),
          onBack = {},
          onBaseUrlChange = {},
          onModelChange = {},
          onApiKeyChange = {},
          onSave = {},
          onCheckConnection = {},
          authMethods = selection.methods.map { it.id },
          selectedAuthMethod = selected,
          onSelectAuthMethod = selection::select,
          methodSettings = {
            SiwcSettingsContent(
              uiState = SiwcSettingsUiState(authState = SiwcAuthState.PlanUsageDisabled, model = Siwc.DEFAULT_MODEL),
              onSignIn = { signInRequests += 1 },
              onAcceptConsent = {},
              onDismissConsent = {},
              onSignOut = {},
              onSelectModel = {},
              onReloadModels = {},
              onUseApiKey = { selection.select(ByoAuthMethod.ID) },
            )
          },
        )
      }
    }

    composeTestRule.onNodeWithText(string(R.string.siwc_status_plan_usage_disabled)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.PLAN_USAGE_DISABLED).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_IN_ERROR).assertDoesNotExist()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.MODEL).assertIsNotEnabled()
    composeTestRule.onNodeWithText(string(R.string.siwc_model_requires_plan_usage)).assertIsDisplayed()

    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.ALLOW_AGAIN).performClick()
    assertEquals(1, signInRequests)

    // API キーを使うと、BYO の設定に切り替わる。
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.USE_API_KEY).performClick()
    composeTestRule.onNodeWithTag(SettingsTestTags.authMethodOption(ByoAuthMethod.ID)).assertIsSelected()
    composeTestRule.onNodeWithTag(SettingsTestTags.BASE_URL).assertIsDisplayed()
  }

  @Test
  fun siwcSettings_showAccountMismatchGuidanceWhenReauthenticating() {
    // 再サインインで別のアカウントが選ばれたら、前回と同じアカウントを選ぶよう案内する。
    composeTestRule.setContent {
      TansuTheme {
        SiwcSettingsContent(
          uiState =
            SiwcSettingsUiState(
              authState = SiwcAuthState.ReauthRequired,
              signInError = SiwcSignInError.AccountMismatch,
            ),
          onSignIn = {},
          onAcceptConsent = {},
          onDismissConsent = {},
          onSignOut = {},
          onSelectModel = {},
          onReloadModels = {},
          onUseApiKey = {},
        )
      }
    }

    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_IN_ERROR).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_error_account_mismatch)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_IN).assertIsEnabled()
    // 案内どおりにサインアウトできる。
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_OUT).assertIsDisplayed()
  }

  @Test
  fun siwcSettings_showRevocationUnconfirmedAfterSignOut() {
    // ChatGPT 側の解除を確かめられなかったら、ChatGPT の設定から切断できると案内する。
    var uiState by mutableStateOf(SiwcSettingsUiState(authState = SiwcAuthState.SignedIn, isSigningOut = true))
    composeTestRule.setContent {
      TansuTheme {
        SiwcSettingsContent(
          uiState = uiState,
          onSignIn = {},
          onAcceptConsent = {},
          onDismissConsent = {},
          onSignOut = {},
          onSelectModel = {},
          onReloadModels = {},
          onUseApiKey = {},
        )
      }
    }

    // revoke の再試行中は、もう一度押せない。
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_OUT).assertIsNotEnabled()
    composeTestRule.onNodeWithText(string(R.string.siwc_signing_out)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.REVOCATION_UNCONFIRMED).assertDoesNotExist()

    uiState = SiwcSettingsUiState(authState = SiwcAuthState.SignedOut, isRevocationUnconfirmed = true)
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.REVOCATION_UNCONFIRMED).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_sign_out_revocation_unconfirmed)).assertIsDisplayed()

    // revoke できたら何も出さない。
    uiState = SiwcSettingsUiState(authState = SiwcAuthState.SignedOut)
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.REVOCATION_UNCONFIRMED).assertDoesNotExist()
  }
}
