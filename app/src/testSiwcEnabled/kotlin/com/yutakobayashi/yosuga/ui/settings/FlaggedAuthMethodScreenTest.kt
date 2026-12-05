package com.yutakobayashi.yosuga.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.auth.AuthMethodSelection
import com.yutakobayashi.yosuga.data.auth.AuthMethodSelectionStore
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod
import com.yutakobayashi.yosuga.data.auth.SiwcDependencies
import com.yutakobayashi.yosuga.data.auth.buildAuthMethodRegistry
import com.yutakobayashi.yosuga.siwc.AccessTokenResult
import com.yutakobayashi.yosuga.siwc.Siwc
import com.yutakobayashi.yosuga.siwc.SiwcAuthState
import com.yutakobayashi.yosuga.siwc.SiwcModelPreference
import com.yutakobayashi.yosuga.siwc.SiwcModelStore
import com.yutakobayashi.yosuga.siwc.SiwcModelsResult
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcome
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcomeStore
import com.yutakobayashi.yosuga.siwc.SiwcSignInError
import com.yutakobayashi.yosuga.siwc.SiwcSignInResult
import com.yutakobayashi.yosuga.ui.home.HomeTestTags
import com.yutakobayashi.yosuga.ui.review.Failure
import com.yutakobayashi.yosuga.ui.review.ReviewScreen
import com.yutakobayashi.yosuga.ui.review.ReviewTestTags
import com.yutakobayashi.yosuga.ui.review.ReviewUiState
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** `yosuga.siwc=true` のビルドだけで走る。認証方式の登録は実際の配線を使う。 */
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
        YosugaTheme {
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
      YosugaTheme {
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
      YosugaTheme {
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
      YosugaTheme {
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

  private val openedUris = mutableListOf<String>()
  private val uriHandler =
    object : UriHandler {
      override fun openUri(uri: String) {
        openedUris += uri
      }
    }

  private class InMemoryWelcomeStore : SiwcPlanWelcomeStore {
    var dismissed = false

    override fun isDismissed(): Boolean = dismissed

    override fun markDismissed() {
      dismissed = true
    }
  }

  private class InMemoryModelStore : SiwcModelStore {
    override fun read(): String? = null

    override fun write(model: String) = Unit
  }

  @Test
  fun firstSignIn_showsPlanWelcomeOnlyOnce() {
    // #63: 初めてサインインしたときだけ、ChatGPT のプランを使う案内を出す。OK で閉じたら、サインインし直しても出さない。
    val authState = MutableStateFlow<SiwcAuthState>(SiwcAuthState.SignedOut)
    val lastResult = MutableStateFlow<SiwcSignInResult?>(null)
    val welcomeStore = InMemoryWelcomeStore()
    fun newViewModel() =
      SiwcSettingsViewModel(
        authState = authState,
        lastSignInResult = lastResult,
        modelPreference = SiwcModelPreference(InMemoryModelStore()),
        accessToken = { AccessTokenResult.SignedOut },
        listModels = { SiwcModelsResult.NetworkError },
        isSigningOut = MutableStateFlow(false),
        lastSignOutResult = MutableStateFlow(null),
        signOut = {},
        planWelcome = SiwcPlanWelcome(welcomeStore),
      )
    val viewModel = MutableStateFlow(newViewModel())
    composeTestRule.setContent {
      val current by viewModel.collectAsState()
      val uiState by current.uiState.collectAsStateWithLifecycle()
      YosugaTheme {
        SiwcSettingsContent(
          uiState = uiState,
          onSignIn = {},
          onAcceptConsent = {},
          onDismissConsent = {},
          onSignOut = {},
          onSelectModel = {},
          onReloadModels = {},
          onUseApiKey = {},
          onDismissPlanWelcome = current::dismissPlanWelcome,
        )
      }
    }
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.PLAN_WELCOME).assertDoesNotExist()

    // 初回のサインインに成功すると案内が出る。
    composeTestRule.runOnUiThread {
      authState.value = SiwcAuthState.SignedIn
      lastResult.value = SiwcSignInResult.Success
    }
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.PLAN_WELCOME).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_plan_welcome_title)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_plan_welcome_body)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.PLAN_WELCOME_OK).performClick()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.PLAN_WELCOME).assertDoesNotExist()

    // サインアウトしてサインインし直しても、アプリを開き直しても出さない。
    composeTestRule.runOnUiThread {
      authState.value = SiwcAuthState.SignedOut
      lastResult.value = null
    }
    composeTestRule.runOnUiThread {
      viewModel.value = newViewModel()
      authState.value = SiwcAuthState.SignedIn
      lastResult.value = SiwcSignInResult.Success
    }
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.STATUS).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_status_signed_in)).assertIsDisplayed()
    composeTestRule.onAllNodesWithTag(SiwcSettingsTestTags.PLAN_WELCOME).assertCountEquals(0)
  }

  @Test
  fun siwcSettings_showContinueWithChatGptAndManageUsageLink() {
    composeTestRule.setContent {
      CompositionLocalProvider(LocalUriHandler provides uriHandler) {
        YosugaTheme {
          SiwcSettingsContent(
            uiState = SiwcSettingsUiState(model = Siwc.DEFAULT_MODEL),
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
    }

    composeTestRule.onNodeWithText("Continue with ChatGPT").assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.MANAGE_USAGE).performClick()
    assertEquals(listOf("https://chatgpt.com/settings/usage"), openedUris)
  }

  private fun showReview(authMethod: String, state: ReviewUiState, onOpenSettings: () -> Unit = {}) {
    composeTestRule.setContent {
      CompositionLocalProvider(LocalSelectedAuthMethod provides authMethod, LocalUriHandler provides uriHandler) {
        YosugaTheme {
          ReviewScreen(
            title = "card.jpg",
            state = state,
            isSettingsComplete = true,
            onBack = {},
            onOpenSettings = onOpenSettings,
            onAnalyze = {},
            onSelect = { _, _ -> },
            onSave = {},
          )
        }
      }
    }
  }

  @Test
  fun analysisWithChatGpt_showsUsingPlanAndManageUsageNearAnalyzeButton() {
    showReview("siwc", ReviewUiState.NotAnalyzed())

    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.USING_PLAN).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.siwc_using_plan)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.USING_PLAN_MANAGE_USAGE).performClick()
    assertEquals(listOf("https://chatgpt.com/settings/usage"), openedUris)
  }

  @Test
  fun analysisWithApiKey_doesNotShowUsingPlan() {
    showReview(ByoAuthMethod.ID, ReviewUiState.NotAnalyzed())

    composeTestRule.onNodeWithTag(ReviewTestTags.ANALYZE_BUTTON).assertIsEnabled()
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.USING_PLAN).assertDoesNotExist()
  }

  @Test
  fun usageLimit_primaryActionOpensChatGptUsageSettings() {
    // #63: 上限に達したら、主な操作は「使用量を管理」。API キーへの切り替え（設定を開く）はその下に副次的に出す。
    var settingsOpened = 0
    showReview("siwc", ReviewUiState.NotAnalyzed(Failure.Analysis(AnalysisFailure.UsageLimitReached))) {
      settingsOpened += 1
    }

    val primary = composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE_OPEN_USAGE)
    primary.assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.review_failed_usage_limit)).assertIsDisplayed()
    val primaryTop = primary.fetchSemanticsNode().boundsInRoot.top
    val secondaryTop =
      composeTestRule.onNodeWithTag(ReviewTestTags.FAILURE_OPEN_SETTINGS).fetchSemanticsNode().boundsInRoot.top
    assertTrue("使用量を管理が設定を開くより上にない", primaryTop < secondaryTop)

    primary.performClick()
    assertEquals(listOf("https://chatgpt.com/settings/usage"), openedUris)
    assertEquals(0, settingsOpened)
  }

  @Test
  fun siwcSettings_showRevocationUnconfirmedAfterSignOut() {
    // ChatGPT 側の解除を確かめられなかったら、ChatGPT の設定から切断できると案内する。
    var uiState by mutableStateOf(SiwcSettingsUiState(authState = SiwcAuthState.SignedIn, isSigningOut = true))
    composeTestRule.setContent {
      YosugaTheme {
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
