import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
}

// Version identity is driven by CI and falls back to a strictly increasing local
// value. Never reuse a versionCode: the package manager refuses to install an
// APK whose versionCode is not greater than the installed one.
val lexiVersionCode = providers.gradleProperty("lexivoice.versionCode").orNull
  ?.toIntOrNull() ?: 3
val lexiVersionName = providers.gradleProperty("lexivoice.versionName").orNull
  ?.takeIf { it.isNotBlank() } ?: "0.0.3"

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    // Permanent, owned application ID. It becomes immutable on the first Play
    // upload, so it is settled before release.
    applicationId = "app.lexivoice.reader"
    minSdk = 26
    // Google Play has required API 36 for new apps and updates since 31 Aug 2026.
    targetSdk = 36
    versionCode = lexiVersionCode
    versionName = lexiVersionName
    // Every edition except `foss` can update itself from the GitHub releases page.
    buildConfigField("boolean", "IN_APP_UPDATER", "true")
    // The official EPUBCheck validator is a 21 MB download of JavaScript from a CDN. The
    // F-Droid build does not offer it: an app that fetches code at runtime is a policy
    // question there, and the built-in structural check still runs.
    buildConfigField("boolean", "EPUBCHECK", "true")

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Two editions of the same app:
  //
  //   standard — "LexiVoice". Declares no All Files Access, so it stays
  //              Play-compliant exactly as it ships today.
  //   pro      — "LexiVoice Pro". Adds MANAGE_EXTERNAL_STORAGE so EPUBs anywhere
  //              on the device are discovered automatically, for sideload and
  //              GitHub distribution.
  //
  // They have different applicationIds so both can be installed side by side.
  // The consequence worth knowing: separate IDs mean separate sandboxes, so each
  // edition keeps its own library and reading progress.
  //
  // The Kotlin is shared. Only the manifest and the feature flag differ, so there
  // is no BuildConfig.FLAVOR branching anywhere in the app.
  flavorDimensions += "edition"
  productFlavors {
    create("standard") {
      dimension = "edition"
      applicationId = "app.lexivoice.reader"
      resValue("bool", "feature_all_files_scan", "false")
    }
    // The build F-Droid ships. Same application id and the same features as `standard`, minus
    // the in-app updater: F-Droid delivers updates itself, and an app that downloads and
    // installs APKs is both a policy problem there and a way to bypass its checks. The
    // permission is removed in app/src/foss/AndroidManifest.xml and the settings card is
    // hidden behind this flag.
    create("foss") {
      dimension = "edition"
      applicationId = "app.lexivoice.reader"
      resValue("bool", "feature_all_files_scan", "false")
      buildConfigField("boolean", "IN_APP_UPDATER", "false")
      buildConfigField("boolean", "EPUBCHECK", "false")
    }
    create("pro") {
      dimension = "edition"
      applicationId = "app.lexivoice.reader.pro"
      resValue("bool", "feature_all_files_scan", "true")
    }
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
      // v2 is the minimum for API 24+. v3 carries proof-of-rotation, so enabling
      // it now keeps the signing key rotatable later. v1 is unnecessary at
      // minSdk 26 and only adds size.
      enableV1Signing = false
      enableV2Signing = true
      enableV3Signing = true
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      // R8 shrinking is what keeps the unused Material icon classes, the unused
      // Coil/Media3 surface and dead code out of the shipped APK.
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
    // Test builds: release signing, but no R8 and no resource shrinking.
    // R8 is the most expensive step of a release build, and an APK you are only
    // going to install and poke at does not need it. Use `assembleStandardFast`
    // when you want a testable APK in a hurry; keep `assembleStandardRelease`
    // for anything that ships.
    create("fast") {
      initWith(getByName("release"))
      isMinifyEnabled = false
      isShrinkResources = false
      matchingFallbacks += listOf("release")
      signingConfig = signingConfigs.getByName("release")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
    // AGP 9 disables custom resource values by default; the edition flavours use
    // resValue for the feature_all_files_scan flag.
    resValues = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      // android.util.Log and the rest of the stubbed android.jar throw "not mocked" by
      // default. These are plain JVM tests over pure Kotlin; they log, they do not touch
      // the framework, so returning zero values is the right trade.
      isReturnDefaultValues = true
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// The bytecode target is pinned, not inherited from whichever JDK runs Gradle. AGP normally
// derives jvmTarget from targetCompatibility, but saying it out loud means a CI move to
// JDK 21 (or a contributor on 21) cannot silently change what the APK is compiled to —
// and the sources keep building on JDK 17, which F-Droid's builders use.
kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_11)
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.recyclerview)
  implementation(libs.androidx.documentfile)
  implementation(libs.androidx.media)
  implementation(libs.jsoup)
  implementation(libs.jump3r)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.common)
  implementation(libs.androidx.webkit)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // implementation(libs.firebase.firestore)
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  // The android.jar shipped to unit tests stubs org.json, so every JSONObject/JSONArray call
  // throws "not mocked". The sync-map and cast-persistence tests exercise real JSON, so give
  // them the real implementation on the test classpath.
  testImplementation(libs.org.json)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}


// The opt-in regression probe must not reuse a cached run where it was skipped.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
  inputs.property("lexiKnownBugProbes", providers.environmentVariable("LEXIVOICE_KNOWN_BUG_PROBES").orElse("false"))
}
