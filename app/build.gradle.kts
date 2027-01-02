plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.makoa.browser"
    // GeckoView 162 / tor-android AARs declare minCompileSdk 37,
    // and tor-android declares minCompileMinorSdk 2
    // (verified from aar-metadata.properties), so compile against
    // API 37.2 exactly.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.makoa.browser"
        // GeckoView floor.
        minSdk = 26
        // Target stays 36 deliberately (Phase 5 decision point): compileSdk 37 is forced by the
        // libraries, but opting into Android 17 target behavior
        // (e.g. ACCESS_LOCAL_NETWORK) is a separate, deliberate step.
        targetSdk = 36
        versionCode = 11
        versionName = "1.0.5"

        // S25 is arm64-v8a; single-ABI keeps the Gecko+Tor+IPtProxy
        // APK size sane. Other ABIs are a later, explicit decision.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // Stable release signing (approved 2027-01-01): keystore +
    // passwords come ONLY from environment variables (GitHub
    // Actions secrets in CI, owner's backup locally) — never from
    // this repo. When the env is absent the release build type is
    // left unsigned rather than failing configuration, so debug
    // CI stays green before secrets are entered.
    // Trimmed: secret values pasted into GitHub can pick up stray
    // whitespace/newlines; the real passwords contain none.
    val releaseKeystorePath = System.getenv("MAKOA_KEYSTORE_PATH")?.trim()
    val releaseKeystorePassword = System.getenv("MAKOA_KEYSTORE_PASSWORD")?.trim()
    val releaseKeyAlias = System.getenv("MAKOA_KEY_ALIAS")?.trim()
    val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() &&
        !releaseKeystorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                // PKCS12 keystores have a single password: the key
                // entry is encrypted with the store password and
                // keytool ignores any distinct key password at
                // generation time. AGP does not ignore it — a
                // distinct keyPassword fails with
                // UnrecoverableKeyException (CI runs 53220485112,
                // 53220892371). So key password = store password.
                // MAKOA_KEY_PASSWORD secret is not needed.
                keyPassword = releaseKeystorePassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // tor-android / IPtProxy ship native executables as .so
            // files that must be extracted to be runnable.
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            // Roborazzi/Robolectric screenshot tests need resources.
            isIncludeAndroidResources = true
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.localbroadcastmanager)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.kotlinx.coroutines.android)

    // Browser engine + Tor + pluggable transports.
    implementation(libs.geckoview.arm64)
    implementation(libs.tor.android)
    implementation(libs.iptproxy)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    // createComposeRule launches ComponentActivity; its manifest
    // entry comes from ui-test-manifest (debug builds only).
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
