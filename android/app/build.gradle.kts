import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

abstract class RustlsVerifierVersion : ValueSource<String, RustlsVerifierVersion.Params> {
  interface Params : ValueSourceParameters {
    val lockFile: RegularFileProperty
  }

  override fun obtain(): String {
    val file = parameters.lockFile.get().asFile
    if (!file.exists()) return "0.2.0"
    val lines = file.readLines()
    val idx = lines.indexOfFirst { it.trim() == "name = \"rustls-platform-verifier-android\"" }
    if (idx < 0) return "0.2.0"
    val versionLine = lines.drop(idx + 1).firstOrNull { it.trimStart().startsWith("version = ") }
    val match = Regex("\"([^\"]+)\"").find(versionLine ?: "")
    return match?.groupValues?.getOrNull(1) ?: "0.2.0"
  }
}

val rustlsVerifierVersion = providers.of(RustlsVerifierVersion::class.java) {
  parameters.lockFile.set(rootProject.layout.projectDirectory.file("../Cargo.lock"))
}

android {
  namespace = "io.github.jaimepa17.sonoraremix"
  compileSdk = 36

  defaultConfig {
    applicationId = "io.github.jaimepa17.sonoraremix"
    minSdk = 26
    targetSdk = 35
    versionCode = providers.environmentVariable("SONORA_VERSION_CODE").orNull?.toIntOrNull() ?: 2060
    versionName = providers.environmentVariable("SONORA_VERSION_NAME").orNull ?: "0.2.6"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  val keystorePath = providers.environmentVariable("SONORA_KEYSTORE_PATH").orNull
  if (!keystorePath.isNullOrBlank()) {
    signingConfigs {
      create("release") {
        storeFile = file(keystorePath)
        storePassword = providers.environmentVariable("SONORA_KEYSTORE_PASSWORD").orNull
        keyAlias = providers.environmentVariable("SONORA_KEY_ALIAS").orNull
        keyPassword = providers.environmentVariable("SONORA_KEY_PASSWORD").orNull
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (!keystorePath.isNullOrBlank()) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    shaders = false
  }

  packaging {
    jniLibs {
      useLegacyPackaging = true
    }
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }

  sourceSets["main"].jniLibs.srcDir("src/soloist/jniLibs")
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.browser)
  implementation(libs.androidx.documentfile)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.androidx.palette.ktx)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.glance.appwidget)
  implementation(libs.androidx.glance.material3)
  implementation(libs.haze)
  implementation(libs.haze.materials)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.guava)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)
  debugImplementation(libs.androidx.compose.ui.tooling)
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Media & Images
  implementation(libs.androidx.media3.common)
  implementation(libs.androidx.media3.session)
  implementation(libs.coil.compose)
  implementation(libs.coil.network.okhttp)

  // UniFFI + TLS Platform Verifier
  implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
  implementation("org.rustls:rustls-platform-verifier:${rustlsVerifierVersion.get()}")

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation("org.json:json:20240303")

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // QR generation
  implementation(libs.zxing.core)
}
