plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

dependencies {
    implementation("androidx.browser:browser:1.8.0")
}

android {
    namespace = "com.foultech.litebrowser"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.foultech.litebrowser"
        minSdk = 23
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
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

    kotlinOptions { jvmTarget = "17" }
}
