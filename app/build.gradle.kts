import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(localPropertiesFile.inputStream())
}

val baseApplicationId = "com.metrolist.music"
val applicationIdOverride = System.getenv("METROLIST_APPLICATION_ID")?.takeIf { it.isNotBlank() }
val appNameOverride = System.getenv("METROLIST_APP_NAME")?.takeIf { it.isNotBlank() }

/**
 * Name shown under the launcher icon.
 *
 * The fork is called "Meld - Improved"; `METROLIST_APP_NAME` exists so CI can label
 * per-PR and nightly builds without touching the source. Anything that sets it wins,
 * which is the behaviour every workflow already relies on.
 */
val defaultAppName = "Meld - Improved"
val buildCommit =
    System.getenv("METROLIST_BUILD_COMMIT")
        ?.trim()
        ?.takeIf { it.matches(Regex("[0-9a-fA-F]{7,40}")) }
        ?.take(7)
        ?.lowercase()
val debugKeystorePathOverride = System.getenv("METROLIST_DEBUG_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val debugKeystorePassword = System.getenv("METROLIST_DEBUG_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() } ?: "android"
val debugKeyAlias = System.getenv("METROLIST_DEBUG_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "androiddebugkey"
val debugKeyPassword = System.getenv("METROLIST_DEBUG_KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: "android"
val persistentDebugKeystoreFile = file("persistent-debug.keystore")
val workflowDebugKeystoreFile = debugKeystorePathOverride?.let(::file)

// Release signing. The keystore, alias and both passwords come from the environment so
// nothing sensitive is ever committed; CI writes the keystore out from a base64 secret
// before Gradle runs. `KEYSTORE_PASSWORD` is accepted alongside `STORE_PASSWORD` because
// the workflows have always exposed the former while this file read the latter, which is
// one of the reasons release builds came out unsigned.
val releaseKeystorePathOverride =
    System.getenv("METROLIST_RELEASE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val releaseKeystoreFile =
    releaseKeystorePathOverride?.let(::file) ?: file("keystore/release.keystore")
val releaseStorePassword =
    (System.getenv("STORE_PASSWORD") ?: System.getenv("KEYSTORE_PASSWORD"))?.takeIf { it.isNotBlank() }
val releaseKeyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
val releaseKeyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val canSignRelease =
    releaseKeystoreFile.exists() &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null

plugins {
    id("com.android.application")
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "com.metrolist.music"
    compileSdk = 37

    defaultConfig {
        applicationId = applicationIdOverride ?: "com.meld.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 30
        versionName = "0.9.2.2"
        val baseVersionName = requireNotNull(versionName)
        buildConfigField("String", "BASE_VERSION_NAME", "\"$baseVersionName\"")
        buildCommit?.let { versionName = "$baseVersionName+$it" }
        resValue("string", "app_name", appNameOverride ?: defaultAppName)

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        }

        // LastFM API keys from GitHub Secrets
        val lastFmKey = localProperties.getProperty("LASTFM_API_KEY") ?: System.getenv("LASTFM_API_KEY") ?: ""
        val lastFmSecret = localProperties.getProperty("LASTFM_SECRET") ?: System.getenv("LASTFM_SECRET") ?: ""

        buildConfigField("String", "LASTFM_API_KEY", "\"$lastFmKey\"")
        buildConfigField("String", "LASTFM_SECRET", "\"$lastFmSecret\"")
        buildConfigField("String", "ARCHITECTURE", "\"universal\"")

        // Host that serves Meld's /.well-known/assetlinks.json and the playlist landing page.
        // Declared once here because the manifest filter and the link builder must agree: a
        // mismatch means links silently never open the app. Override with a local.properties
        // entry (MELD_LINK_HOST) or the matching env var, e.g. for a test worker.
        //
        // The default is this fork's deployed worker, verified to serve assetlinks.json with
        // the release certificate in it. It is a *default* rather than the only value because
        // the whole point is that the hostname is chosen by whoever builds the app: a fork
        // that kept this one would be claiming links it cannot verify, and Android punishes
        // that silently by never opening them.
        //
        // Set MELD_LINK_HOST to an empty string to disable https links entirely and share
        // only meld:// links.
        val meldLinkHost =
            localProperties.getProperty("MELD_LINK_HOST")
                ?: System.getenv("MELD_LINK_HOST")
                ?: "meld-links.rahmanjimmy504.workers.dev"
        buildConfigField("String", "MELD_LINK_HOST", "\"$meldLinkHost\"")
        manifestPlaceholders["meldLinkHost"] = meldLinkHost
        // On-device (ML Kit) lyrics translation. Overridden per flavour: true for foss and
        // gms, false for izzy (the only F-Droid-compliant build, which must not pull in
        // proprietary Play Services dependencies).
        buildConfigField("Boolean", "OFFLINE_TRANSLATION_AVAILABLE", "false")
        buildConfigField("Long", "DISCORD_APP_ID", "1447278780795064401L")

        // Crash reporting target: GitHub repo (owner/name) where Issues are created,
        // and a fine-grained PAT with issues:write scoped to that repo only.
        // Both must be present at build time for reporting to be active at runtime.
        val crashRepo = localProperties.getProperty("CRASH_REPORT_REPO")
            ?: System.getenv("CRASH_REPORT_REPO") ?: "francescograzioso/Meld"
        val crashToken = localProperties.getProperty("CRASH_REPORT_TOKEN")
            ?: System.getenv("CRASH_REPORT_TOKEN") ?: ""
        buildConfigField("String", "CRASH_REPORT_REPO", "\"$crashRepo\"")
        buildConfigField("String", "CRASH_REPORT_TOKEN", "\"$crashToken\"")
    }

    flavorDimensions += listOf("variant")
    productFlavors {
        // FOSS - Updater, but no gcast
        create("foss") {
            dimension = "variant"
            isDefault = true
            buildConfigField("Boolean", "CAST_AVAILABLE", "false")
            buildConfigField("Boolean", "UPDATER_AVAILABLE", "true")
            buildConfigField("Boolean", "OFFLINE_TRANSLATION_AVAILABLE", "true")
        }

        // GMS - Updater and gcast
        create("gms") {
            dimension = "variant"
            buildConfigField("Boolean", "CAST_AVAILABLE", "true")
            buildConfigField("Boolean", "UPDATER_AVAILABLE", "true")
            buildConfigField("Boolean", "OFFLINE_TRANSLATION_AVAILABLE", "true")
        }

        // IzzyOnDroid - no gcast, no updater - the ONLY F-droid compliant build
        create("izzy") {
            dimension = "variant"
            buildConfigField("Boolean", "CAST_AVAILABLE", "false")
            buildConfigField("Boolean", "UPDATER_AVAILABLE", "false")
            // Intentionally absent: ML Kit is proprietary and pulls in Play Services.
            buildConfigField("Boolean", "OFFLINE_TRANSLATION_AVAILABLE", "false")
        }
    }

    signingConfigs {
        create("persistentDebug") {
            storeFile = persistentDebugKeystoreFile
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("workflowDebug") {
            storeFile = workflowDebugKeystoreFile ?: persistentDebugKeystoreFile
            storePassword = debugKeystorePassword
            keyAlias = debugKeyAlias
            keyPassword = debugKeyPassword
        }
        create("release") {
            storeFile = releaseKeystoreFile
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
        getByName("debug") {
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storePassword = "android"
            storeFile = file("${System.getProperty("user.home")}/.android/debug.keystore")
        }
    }

    buildTypes {
        release {
            // Without this the release APK is *unsigned*: `signingConfigs.create("release")`
            // existed but nothing referenced it, so `assembleFossRelease` produced an
            // unsigned artifact and CI had to post-sign it with an extra action. Signing
            // here keeps `apksigner verify` meaningful for the artifact Gradle produces.
            signingConfig = if (canSignRelease) signingConfigs.getByName("release") else null
            isMinifyEnabled = true
            isShrinkResources = true
            isCrunchPngs = false
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk {
                debugSymbolLevel = "NONE"
            }
        }
        debug {
            if (applicationIdOverride == null) {
                applicationIdSuffix = ".debug"
            }
            isDebuggable = true
            if (appNameOverride == null) {
                resValue("string", "app_name", "$defaultAppName Debug")
            }
            signingConfig =
                if (workflowDebugKeystoreFile != null) {
                    signingConfigs.getByName("workflowDebug")
                } else if (persistentDebugKeystoreFile.exists()) {
                    signingConfigs.getByName("persistentDebug")
                } else {
                    signingConfigs.getByName("debug")
                }
            ndk {
                debugSymbolLevel = "FULL"
            }
        }
    }

    sourceSets {
        // `src/offline` holds the ML Kit implementation shared by the two flavours that
        // ship it. `izzy` gets no such dependency and provides a stub instead, so the
        // F-Droid build never references proprietary code.
        getByName("foss").kotlin.srcDir("src/offline/kotlin")
        getByName("gms").kotlin.srcDir("src/offline/kotlin")
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        jvmToolchain(21)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        lintConfig = file("lint.xml")
        warningsAsErrors = false
        abortOnError = false
        checkDependencies = false
        // Lint never gated anything here (abortOnError = false), so the
        // lintVital pass that assembleRelease implicitly triggers was pure
        // build time. Run lint on demand with ./gradlew :app:lintGmsRelease.
        checkReleaseBuilds = false
    }

    androidResources {
        generateLocaleConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
            keepDebugSymbols +=
                listOf(
                    "**/libandroidx.graphics.path.so",
                    "**/libdatastore_shared_counter.so",
                )
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/NOTICE.md"
            excludes += "META-INF/CONTRIBUTORS.md"
            excludes += "META-INF/LICENSE.md"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
        }
    }
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}"
    }
    generateProtoTasks {
        all().configureEach {
            builtins {
                create("java") { option("lite") }
                create("kotlin") { option("lite") }
            }
        }
    }
}

val cleanLegacyProtoSources = tasks.register<Delete>("cleanLegacyProtoSources") {
    delete(layout.projectDirectory.dir("src/main/java/com/metrolist/music/listentogether/proto"))
}

tasks.named("preBuild") {
    dependsOn(cleanLegacyProtoSources)
}

/**
 * Fail fast when a release build would be unsigned.
 *
 * Gradle happily assembles an unsigned release APK, so a missing keystore or password used
 * to surface only as a build that produced an artifact nobody could install. `canSignRelease`
 * is false when any piece is absent; `METROLIST_REQUIRE_RELEASE_SIGNING=true` turns that into
 * a build failure instead of a silent downgrade (set in CI, not locally, so a developer
 * without the keystore can still compile).
 */
val requireReleaseSigning =
    System.getenv("METROLIST_REQUIRE_RELEASE_SIGNING")?.equals("true", ignoreCase = true) == true

tasks.matching { it.name.startsWith("assemble") && it.name.contains("Release") }.configureEach {
    // Captured into plain values outside the action instead of closed over from the top of
    // the script. A task action that references buildscript-level `val`s drags the script
    // object itself into the serialized state, which the configuration cache rejects
    // ("cannot serialize Gradle script object references"), so `assembleFossRelease` failed
    // while the debug variant — which has no such task action — was unaffected.
    val requiredSigning = requireReleaseSigning
    val signingIsConfigured = canSignRelease
    val keystorePath = releaseKeystoreFile.path
    val keystorePresent = releaseKeystoreFile.exists()
    val missingStorePassword = releaseStorePassword == null
    val missingKeyAlias = releaseKeyAlias == null
    val missingKeyPassword = releaseKeyPassword == null
    doFirst {
        if (requiredSigning && !signingIsConfigured) {
            val missing =
                buildList {
                    if (!keystorePresent) add("keystore file ($keystorePath)")
                    if (missingStorePassword) add("STORE_PASSWORD or KEYSTORE_PASSWORD")
                    if (missingKeyAlias) add("KEY_ALIAS")
                    if (missingKeyPassword) add("KEY_PASSWORD")
                }
            throw GradleException(
                "Refusing to build an unsigned release APK. Missing: ${missing.joinToString()}. " +
                    "Provide the release keystore secrets, or unset METROLIST_REQUIRE_RELEASE_SIGNING " +
                    "to allow an unsigned build.",
            )
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=kotlin.RequiresOptIn",
        )
        suppressWarnings.set(false)
    }
}

// Android provides org.json as a platform API (/apex/com.android.art/javalib/core-libart.jar).
// The standalone org.json:json artefact bundles an older Apache Harmony copy of JSONArray that
// contains an internal `myArrayList` field absent from the platform class.  Without obfuscation
// R8 inlines against this internal field; at runtime the platform class is resolved instead,
// producing a NoSuchFieldError.  Excluding the artefact globally ensures only the platform
// class is ever referenced.
configurations.configureEach {
    exclude(group = "org.json", module = "json")
}

dependencies {
    implementation(libs.guava)
    implementation(libs.coroutines.guava)

    implementation(libs.activity)
    implementation(libs.browser)
    implementation(libs.webkit)
    implementation(libs.hilt.navigation)
    implementation(libs.datastore)

    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.util)
    implementation(libs.compose.animation)
    implementation(libs.compose.reorderable)

    implementation(libs.viewmodel.compose)
    implementation(libs.lifecycle.process)

    implementation(libs.material3)
    implementation(libs.palette)
    implementation(libs.materialKolor)

    implementation(libs.appcompat)

    implementation(libs.coil)
    implementation(libs.coil.network.okhttp)
    implementation(libs.browser)

    implementation(libs.ucrop)

    implementation(libs.shimmer)

    implementation(libs.media3)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)

    // Google Cast - only included in GMS flavor (not available in F-Droid/FOSS builds)
    "gmsImplementation"(libs.media3.cast)
    "gmsImplementation"(libs.mediarouter)
    "gmsImplementation"(libs.cast.framework)

    // On-device lyrics translation (ML Kit). Shipped in foss + gms, deliberately never
    // in izzy so that the F-Droid build stays free of proprietary dependencies.
    "fossImplementation"(libs.mlkit.translate)
    "gmsImplementation"(libs.mlkit.translate)
    // Language identification: ML Kit translation cannot auto-detect the source language,
    // so the lyrics screen identifies it once instead of guessing.
    "fossImplementation"(libs.mlkit.languageid)
    "gmsImplementation"(libs.mlkit.languageid)

    implementation(libs.room.runtime)
    implementation(libs.kuromoji.ipadic)
    implementation(libs.tinypinyin)
    ksp(libs.room.compiler)

    implementation(libs.hilt)
    ksp(libs.hilt.compiler)

    implementation(project(":innertube"))

    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    // Musixmatch's provider builds its own client on the CIO engine.
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.client.encoding)
    implementation(libs.ktor.serialization.json)

    // Protobuf for message serialization (lite version for Android)
    implementation(libs.protobuf.javalite)
    implementation(libs.protobuf.kotlin.lite)

    coreLibraryDesugaring(libs.desugaring)

    implementation(libs.timber)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.ktor.client.mock)
}
