package com.yutakobayashi.yosuga.ui.settings

import com.yutakobayashi.yosuga.siwc.AccessTokenResult
import com.yutakobayashi.yosuga.siwc.SiwcAuthState
import com.yutakobayashi.yosuga.siwc.SiwcModelPreference
import com.yutakobayashi.yosuga.siwc.SiwcModelStore
import com.yutakobayashi.yosuga.siwc.SiwcModelsResult
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcome
import com.yutakobayashi.yosuga.siwc.SiwcPlanWelcomeStore
import com.yutakobayashi.yosuga.siwc.SiwcSignInError
import com.yutakobayashi.yosuga.siwc.SiwcSignInResult
import com.yutakobayashi.yosuga.siwc.SiwcSignOutResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** `yosuga.siwc=true` のビルドだけで走る。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SiwcSettingsViewModelTest {
  private val authState = MutableStateFlow<SiwcAuthState>(SiwcAuthState.SignedOut)
  private val lastResult = MutableStateFlow<SiwcSignInResult?>(null)
  private val isSigningOut = MutableStateFlow(false)
  private val lastSignOutResult = MutableStateFlow<SiwcSignOutResult?>(null)
  private val modelStore =
    object : SiwcModelStore {
      var stored: String? = null

      override fun read(): String? = stored

      override fun write(model: String) {
        stored = model
      }
    }
  private val welcomeStore =
    object : SiwcPlanWelcomeStore {
      var dismissed = false

      override fun isDismissed(): Boolean = dismissed

      override fun markDismissed() {
        dismissed = true
      }
    }
  private var modelsResult: SiwcModelsResult = SiwcModelsResult.Success(listOf("vision-a", "gpt-6.2-sol"))
  private var listCalls = 0
  private var signOutCalls = 0

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun viewModel() =
    SiwcSettingsViewModel(
      authState = authState,
      lastSignInResult = lastResult,
      modelPreference = SiwcModelPreference(modelStore),
      accessToken = { AccessTokenResult.Available("access-1") },
      listModels = { token ->
        assertEquals("access-1", token)
        listCalls += 1
        modelsResult
      },
      isSigningOut = isSigningOut,
      lastSignOutResult = lastSignOutResult,
      signOut = { signOutCalls += 1 },
      planWelcome = SiwcPlanWelcome(welcomeStore),
    )

  @Test
  fun `サインインしていなければモデル一覧を取得せず、既定のモデルを出す`() = runTest {
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

    val state = viewModel.uiState.value
    assertFalse(state.isSignedIn)
    assertEquals("gpt-6.2-sol", state.model)
    assertEquals(SiwcModelsState.Idle, state.models)
    assertEquals(0, listCalls)
  }

  @Test
  fun `サインインしたらモデル一覧を 1 回だけ取得し、選んだモデルを保存する`() = runTest {
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

    authState.value = SiwcAuthState.SignedIn

    assertEquals(SiwcModelsState.Loaded(listOf("vision-a", "gpt-6.2-sol")), viewModel.uiState.value.models)
    assertEquals(1, listCalls)
    viewModel.selectModel("vision-a")
    assertEquals("vision-a", viewModel.uiState.value.model)
    assertEquals("vision-a", modelStore.stored)
  }

  @Test
  fun `一覧に無いモデルを選んでいても選択肢に残し、取得に失敗したら再取得できる`() = runTest {
    modelStore.stored = "retired-model"
    modelsResult = SiwcModelsResult.NetworkError
    authState.value = SiwcAuthState.SignedIn
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

    assertEquals(SiwcModelsState.Failed, viewModel.uiState.value.models)

    modelsResult = SiwcModelsResult.Success(listOf("vision-a"))
    viewModel.reloadModels()

    assertEquals(listOf("retired-model", "vision-a"), viewModel.uiState.value.modelOptions)
    assertEquals(2, listCalls)
  }

  @Test
  fun `同意してからサインインを始める`() = runTest {
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    var started = 0

    viewModel.requestSignIn()
    assertTrue(viewModel.uiState.value.isConsentVisible)
    viewModel.dismissConsent()
    assertFalse(viewModel.uiState.value.isConsentVisible)
    assertEquals(0, started)

    viewModel.requestSignIn()
    viewModel.acceptConsent { started += 1 }
    assertFalse(viewModel.uiState.value.isConsentVisible)
    assertEquals(1, started)
  }

  @Test
  fun `サインインの失敗理由を出し、サインアウトはセッションに任せる`() = runTest {
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

    lastResult.value = SiwcSignInResult.Failure(SiwcSignInError.AuthorizationFailed("server_error"))
    assertEquals(SiwcSignInError.AuthorizationFailed("server_error"), viewModel.uiState.value.signInError)
    lastResult.value = SiwcSignInResult.Success
    assertNull(viewModel.uiState.value.signInError)
    // 同意を断ったのはサインインの失敗ではない。
    lastResult.value = SiwcSignInResult.PlanUsageDeclined
    assertNull(viewModel.uiState.value.signInError)

    viewModel.signOut()
    assertEquals(1, signOutCalls)
  }

  @Test
  fun `初回のサインインに成功したときだけ、プランを使う案内を出す`() = runTest {
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

    assertFalse(viewModel.uiState.value.isPlanWelcomeVisible)
    lastResult.value = SiwcSignInResult.PlanUsageDeclined
    assertFalse(viewModel.uiState.value.isPlanWelcomeVisible)

    authState.value = SiwcAuthState.SignedIn
    lastResult.value = SiwcSignInResult.Success
    assertTrue(viewModel.uiState.value.isPlanWelcomeVisible)

    viewModel.dismissPlanWelcome()
    assertFalse(viewModel.uiState.value.isPlanWelcomeVisible)
    assertTrue(welcomeStore.dismissed)

    // サインアウトしてサインインし直しても出さない。
    lastResult.value = null
    lastResult.value = SiwcSignInResult.Success
    assertFalse(viewModel.uiState.value.isPlanWelcomeVisible)
  }

  @Test
  fun `案内を閉じたことはプロセスをまたいで保つ`() = runTest {
    welcomeStore.dismissed = true
    lastResult.value = SiwcSignInResult.Success
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

    assertFalse(viewModel.uiState.value.isPlanWelcomeVisible)
  }

  @Test
  fun `サインアウト中の状態と、ChatGPT 側の解除を確かめられなかったことを出す`() = runTest {
    val viewModel = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

    isSigningOut.value = true
    assertTrue(viewModel.uiState.value.isSigningOut)
    assertFalse(viewModel.uiState.value.isRevocationUnconfirmed)

    isSigningOut.value = false
    lastSignOutResult.value = SiwcSignOutResult.RevocationUnconfirmed
    assertFalse(viewModel.uiState.value.isSigningOut)
    assertTrue(viewModel.uiState.value.isRevocationUnconfirmed)

    lastSignOutResult.value = SiwcSignOutResult.SignedOut
    assertFalse(viewModel.uiState.value.isRevocationUnconfirmed)
  }
}
