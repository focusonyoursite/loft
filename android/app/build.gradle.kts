import java.io.StringReader
import java.util.Properties
import org.gradle.api.GradleException

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val keystoreProps = Properties().apply {
  val propsText =
    providers
      .fileContents(rootProject.layout.projectDirectory.file("keystore.properties"))
      .asText
      .orNull
  if (!propsText.isNullOrBlank()) {
    load(StringReader(propsText))
  }
}

fun releaseSigningValue(envName: String, propName: String): String? =
  providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }
    ?: keystoreProps.getProperty(propName)?.takeIf { it.isNotBlank() }

val releaseStorePath = releaseSigningValue("LOFT_ANDROID_KEYSTORE_PATH", "storeFile")
val releaseStorePassword = releaseSigningValue("LOFT_ANDROID_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = releaseSigningValue("LOFT_ANDROID_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = releaseSigningValue("LOFT_ANDROID_KEY_PASSWORD", "keyPassword")

val releaseSigningFields =
  listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
val hasAnyReleaseSigning = releaseSigningFields.any { it != null }
val hasCompleteReleaseSigning = releaseSigningFields.all { it != null }

if (hasAnyReleaseSigning && !hasCompleteReleaseSigning) {
  throw GradleException(
    "Incomplete Android release signing configuration. Provide all four values via " +
      "LOFT_ANDROID_KEYSTORE_PATH, LOFT_ANDROID_KEYSTORE_PASSWORD, LOFT_ANDROID_KEY_ALIAS, " +
      "LOFT_ANDROID_KEY_PASSWORD or android/keystore.properties.",
  )
}

android {
  namespace = "app.loft.android"
  compileSdk = 36
  defaultConfig {
    applicationId = "app.loft.android"
    minSdk = 31
    targetSdk = 36
    versionCode = 1
    versionName = "0.9.0"
  }

  testOptions {
    unitTests.isReturnDefaultValues = true
  }

  signingConfigs {
    if (hasCompleteReleaseSigning) {
      create("release") {
        storeFile = rootProject.file(releaseStorePath!!)
        storePassword = releaseStorePassword!!
        keyAlias = releaseKeyAlias!!
        keyPassword = releaseKeyPassword!!
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (hasCompleteReleaseSigning) {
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
    buildConfig = false
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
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

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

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

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // Networking (Gemini Live WebSocket & REST streaming)
  implementation(libs.okhttp)
}
