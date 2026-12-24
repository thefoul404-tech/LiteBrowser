import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

dependencies {
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

android {
    namespace = "com.foultech.litebrowser"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.foultech.litebrowser"
        minSdk = 24
        targetSdk = 35
        versionCode = 4
        versionName = "0.4.0"
    }

    flavorDimensions += "engine"
    productFlavors {
        create("webview") {
            dimension = "engine"
        }
        create("gecko") {
            dimension = "engine"
            applicationIdSuffix = ".gecko"
            versionNameSuffix = "-gecko-test"
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("LITEBROWSER_KEYSTORE_FILE") ?: "litebrowser-release.p12")
            storeType = "PKCS12"
            storePassword = System.getenv("LITEBROWSER_STORE_PASSWORD")
            keyAlias = System.getenv("LITEBROWSER_KEY_ALIAS")
            keyPassword = System.getenv("LITEBROWSER_KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // Work around an upstream Lifecycle lint detector crash with Kotlin 2.4.0.
        // All other lint checks remain enabled.
        disable += "NullSafeMutableLiveData"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

// Flavor-specific GeckoView engine dependency; declared after product flavors are created.
dependencies {
    add("geckoImplementation", "org.mozilla.geckoview:geckoview-arm64-v8a:143.0.20250908174027")
}
