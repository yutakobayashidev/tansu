package dev.yutakobayashi.tansu.data.auth

/** このビルドで選べる認証方式（ADR 0001）。 */
interface AuthMethod {
  /** 認証方式を区別する識別子。ビルド内で重複しない。 */
  val id: String
}

/** 利用者が用意した API キーと base URL で接続する方式。どのビルドにも含まれる。 */
object ByoAuthMethod : AuthMethod {
  override val id: String = "byo"
}

/** 登録された認証方式を、登録した順に保持する。 */
class AuthMethodRegistry {
  private val registered = LinkedHashMap<String, AuthMethod>()

  val methods: List<AuthMethod>
    get() = registered.values.toList()

  fun register(method: AuthMethod) {
    require(method.id !in registered) { "認証方式 ${method.id} は登録済み" }
    registered[method.id] = method
  }
}

/**
 * このビルドの認証方式を集める。BYO を先に登録し、続いて機能フラグで組み込まれた方式を登録する。
 *
 * [registerFlaggedAuthMethods] は Gradle property `tansu.siwc` に応じて別の source set から入る（ADR 0006）。
 */
fun buildAuthMethodRegistry(): AuthMethodRegistry =
  AuthMethodRegistry().apply {
    register(ByoAuthMethod)
    registerFlaggedAuthMethods(this)
  }
