package com.yutakobayashi.yosuga.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.siwc.AccessTokenResult
import com.yutakobayashi.yosuga.siwc.SiwcAccount
import com.yutakobayashi.yosuga.siwc.SiwcCredentialStore
import com.yutakobayashi.yosuga.siwc.SiwcCredentials
import com.yutakobayashi.yosuga.siwc.SiwcEndpoints
import com.yutakobayashi.yosuga.siwc.SiwcModelPreference
import com.yutakobayashi.yosuga.siwc.SiwcModelStore
import com.yutakobayashi.yosuga.siwc.SiwcModelsResult
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcome
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcomeStore
import com.yutakobayashi.yosuga.siwc.SiwcRevocationClient
import com.yutakobayashi.yosuga.siwc.SiwcSession
import com.yutakobayashi.yosuga.siwc.SiwcSignInLauncher
import com.yutakobayashi.yosuga.siwc.SiwcStoredState
import com.yutakobayashi.yosuga.siwc.SiwcTokens
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * サインアウトのボタンから、MockWebServer の revocation エンドポイントの応答に応じた表示までを通して確かめる。
 *
 * `yosuga.siwc=true` のビルドだけで走る。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class SiwcSignOutScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private val server = MockWebServer()
  private val revocationResponses = ArrayDeque<MockResponse>()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val store =
    object : SiwcCredentialStore {
      var stored: SiwcStoredState? = signedIn()

      override fun read(): SiwcStoredState? = stored

      override fun write(state: SiwcStoredState) {
        stored = state
      }

      override fun clear() {
        stored = null
      }
    }

  @Before
  fun setUp() {
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
          when (request.path) {
            DISCOVERY_PATH ->
              MockResponse().setBody("""{"revocation_endpoint":"${server.url(REVOCATION_PATH)}"}""")
            REVOCATION_PATH -> synchronized(revocationResponses) { revocationResponses.removeFirstOrNull() } ?: MockResponse()
            else -> MockResponse().setResponseCode(404)
          }
      }
    server.start()
  }

  @After
  fun tearDown() {
    scope.cancel()
    server.shutdown()
  }

  private fun string(id: Int) = composeTestRule.activity.getString(id)

  /** サインイン済みの設定画面を出し、サインアウトを押す。 */
  private fun signOut(vararg responses: MockResponse) {
    synchronized(revocationResponses) { revocationResponses.addAll(responses) }
    val discoveryUrl = server.url(DISCOVERY_PATH).toString()
    val session =
      SiwcSession(
        store = store,
        endpoints = SiwcEndpoints("https://auth.invalid/authorize", "https://auth.invalid/token", discoveryUrl),
        revocationClient = SiwcRevocationClient(discoveryUrl, timeoutMillis = 2_000),
        sleep = {},
      )
    val launcher = SiwcSignInLauncher(composeTestRule.activity, session, scope)
    val viewModel =
      SiwcSettingsViewModel(
        authState = session.state,
        lastSignInResult = launcher.lastResult,
        modelPreference = SiwcModelPreference(NoModelStore),
        accessToken = { AccessTokenResult.SignedOut },
        listModels = { SiwcModelsResult.NetworkError },
        isSigningOut = launcher.isSigningOut,
        lastSignOutResult = launcher.lastSignOutResult,
        signOut = launcher::signOut,
        planWelcome = SiwcPlanWelcome(DismissedPlanWelcomeStore),
      )
    composeTestRule.setContent {
      val uiState by viewModel.uiState.collectAsStateWithLifecycle()
      YosugaTheme {
        SiwcSettingsContent(
          uiState = uiState,
          onSignIn = {},
          onAcceptConsent = {},
          onDismissConsent = {},
          onSignOut = viewModel::signOut,
          onSelectModel = {},
          onReloadModels = {},
          onUseApiKey = {},
        )
      }
    }
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.SIGN_OUT).performClick()
    // サインアウトが終わると、サインインのボタンに置き換わる。
    composeTestRule.waitUntil(timeoutMillis = 10_000) {
      composeTestRule.onAllNodesWithTag(SiwcSettingsTestTags.SIGN_IN).fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText(string(R.string.siwc_status_signed_out)).assertIsDisplayed()
    assertNull(store.stored!!.selected!!.tokens)
  }

  private fun revocationRequestCount(): Int =
    generateSequence { server.takeRequest(0, TimeUnit.SECONDS) }.count { it.path == REVOCATION_PATH }

  @Test
  fun revoked_showsNoNotice() {
    signOut(MockResponse())

    assertEquals(1, revocationRequestCount())
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.REVOCATION_UNCONFIRMED).assertDoesNotExist()
  }

  @Test
  fun serverErrorThenRevoked_retriesAndShowsNoNotice() {
    signOut(MockResponse().setResponseCode(503), MockResponse())

    assertEquals(2, revocationRequestCount())
    composeTestRule.onNodeWithTag(SiwcSettingsTestTags.REVOCATION_UNCONFIRMED).assertDoesNotExist()
  }

  @Test
  fun serverErrorUntilLimit_showsUnconfirmedNotice() {
    signOut(*Array(5) { MockResponse().setResponseCode(500) })

    assertEquals(1 + SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS.size, revocationRequestCount())
    composeTestRule.onNodeWithText(string(R.string.siwc_sign_out_revocation_unconfirmed)).assertIsDisplayed()
  }

  @Test
  fun networkFailureUntilLimit_showsUnconfirmedNotice() {
    signOut(*Array(5) { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) })

    assertEquals(1 + SiwcSession.DEFAULT_REVOCATION_RETRY_DELAYS_MILLIS.size, revocationRequestCount())
    composeTestRule.onNodeWithText(string(R.string.siwc_sign_out_revocation_unconfirmed)).assertIsDisplayed()
  }

  private object NoModelStore : SiwcModelStore {
    override fun read(): String? = null

    override fun write(model: String) = Unit
  }

  /** サインアウトの確認に関係しないので、初回の案内は閉じた扱いにする。 */
  private object DismissedPlanWelcomeStore : SiwcPlanWelcomeStore {
    override fun isDismissed(): Boolean = true

    override fun markDismissed() = Unit
  }

  private companion object {
    const val DISCOVERY_PATH = "/.well-known/openid-configuration"
    const val REVOCATION_PATH = "/oauth/revoke"
    const val CLIENT_ID = "oaiapp_test"

    fun signedIn() =
      SiwcStoredState(
        hostId = "urn:uuid:00000000-0000-4000-8000-000000000001",
        registrations =
          listOf(
            SiwcCredentials(
              CLIENT_ID,
              SiwcTokens("access-0", "refresh-0", Long.MAX_VALUE, "chatgpt.tokens.use.direct offline_access openid"),
              SiwcAccount("https://auth.openai.com", "user-subject-1", "test-user@example.invalid"),
              "stored-id-token",
            )
          ),
        selectedClientId = CLIENT_ID,
      )
  }
}
