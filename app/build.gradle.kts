plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ksp)
  alias(libs.plugins.androidx.room)
}

val updateGoldens = providers.gradleProperty("updateGoldens").isPresent

// ADR 0006: SIWC は `yosuga.siwc=true` のときだけ組み込む。既定値は gradle.properties に置く。
val siwcEnabled = providers.gradleProperty("yosuga.siwc").map(String::toBoolean).getOrElse(false)
val siwcSourceSet = if (siwcEnabled) "siwcEnabled" else "siwcDisabled"

// ADR 0020: 版は gradle.properties の `yosuga.version`（x.y.z）だけで決める。versionCode はそこから作るので、
// 版を上げれば必ず増える。リリースのタグは `v` を付けた同じ値にする。
val appVersion = providers.gradleProperty("yosuga.version").get()
val appVersionCode =
  Regex("""(\d+)\.(\d{1,2})\.(\d{1,2})""").matchEntire(appVersion)?.destructured?.let { (major, minor, patch) ->
    major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt()
  } ?: error("yosuga.version must be x.y.z with minor and patch below 100, but was $appVersion")

android {
  namespace = "com.yutakobayashi.yosuga"
  compileSdk = 36
  defaultConfig {
    applicationId = "com.yutakobayashi.yosuga"
    minSdk = 26
    targetSdk = 36
    versionCode = appVersionCode
    versionName = appVersion
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // 依存ライブラリの一覧を APK に埋め込まない。Google Play だけが読める形式で、Play では配らない（ADR 0020）。
  dependenciesInfo {
    includeInApk = false
    includeInBundle = false
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    shaders = false
  }

  testOptions {
    unitTests.isIncludeAndroidResources = true
    unitTests.all { test ->
      // Golden と同じ値を testing/Golden.kt が読む。更新は `-PupdateGoldens` を付けて実行する。
      val goldenDir = layout.projectDirectory.dir("src/test/golden")
      test.inputs.dir(goldenDir).withPropertyName("goldens").withPathSensitivity(PathSensitivity.RELATIVE)
      test.inputs.property("updateGoldens", updateGoldens)
      test.systemProperty("yosuga.golden.dir", goldenDir.asFile.absolutePath)
      test.systemProperty(
        "yosuga.golden.actualDir",
        layout.buildDirectory.dir("golden-actual/${test.name}").get().asFile.absolutePath,
      )
      test.systemProperty("yosuga.golden.update", updateGoldens.toString())
    }
  }

  sourceSets {
    // 認証方式を登録する配線コードと、その方式の設定画面・文言だけを、フラグに応じて切り替える。
    val suffix = siwcSourceSet.replaceFirstChar(Char::uppercase)
    getByName("main").kotlin.directories.add("src/$siwcSourceSet/kotlin")
    getByName("main").res.directories.add("src/$siwcSourceSet/res")
    getByName("test").kotlin.directories.add("src/test$suffix/kotlin")
    getByName("androidTest").kotlin.directories.add("src/androidTest$suffix/kotlin")
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(21)
}

room {
  schemaDirectory("$projectDir/schemas")
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)
  testImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Persistence
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  ksp(libs.androidx.room.compiler)
  implementation(libs.kotlinx.serialization.json)

  // Network
  implementation(libs.okhttp)
  // アプリを閉じても解析を続け、起動時に残りを再開する（ADR 0023）
  implementation(libs.androidx.work.runtime.ktx)
  // 解析クライアントの型・スキーマ・指示文（ADR 0007）
  implementation(project(":analysis-core"))
  // 名刺の QR コードを端末内で読む。モデルは Google Play 開発者サービスから取得する版（ADR 0013）
  implementation(libs.mlkit.barcode.scanning)

  // 撮影（ADR 0014）。撮影画面は Google Play 開発者サービスが出すので、カメラの権限は要らない
  implementation(libs.mlkit.document.scanner)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.androidx.work.testing)
  // Compose の画面テストは Robolectric で JVM 上に回し、CI の単体テストに含める（#57）
  testImplementation(libs.androidx.compose.ui.test.junit4)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  if (siwcEnabled) {
    implementation(project(":siwc"))
  }
}
