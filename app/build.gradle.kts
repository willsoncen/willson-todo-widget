plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 固定签名：CI 从 GitHub Actions Secrets 注入 keystore（env），保证每次构建
// 同一证书，App 才能覆盖安装自更新。本地无 env 时回落 debug 签名（仅本地调试，
// 这种包不能覆盖正式版）。keystore 本体与密码绝不进仓库。
val releaseKeystorePath: String? = System.getenv("WILLSON_KEYSTORE_PATH")
val releaseKeystorePassword: String? = System.getenv("WILLSON_KEYSTORE_PASSWORD")

android {
    namespace = "cn.cen.willsontodo"
    compileSdk = 34
    defaultConfig {
        applicationId = "cn.cen.willsontodo"
        minSdk = 26
        targetSdk = 34
        // 每次发版递增 versionCode，Release tag 同步为 v<versionCode>（如 v5），
        // App 内更新靠它比较新旧。
        versionCode = 10
        versionName = "1.9"
    }
    signingConfigs {
        getByName("debug") {
            isV1SigningEnabled = true
            isV2SigningEnabled = true
        }
        create("release") {
            if (!releaseKeystorePath.isNullOrBlank() && !releaseKeystorePassword.isNullOrBlank()) {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = "willson"
                keyPassword = releaseKeystorePassword
            }
            isV1SigningEnabled = true
            isV2SigningEnabled = true
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (!releaseKeystorePath.isNullOrBlank())
                signingConfigs.getByName("release")
            else
                signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.8" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")
}
