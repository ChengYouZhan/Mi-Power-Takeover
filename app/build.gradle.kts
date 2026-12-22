plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// 版本號由 CI 從 tag 帶入：./gradlew -PappVersion=1.2.3
// versionCode = major*10000 + minor*100 + patch（例如 1.2.3 → 10203）
val appVersion = (findProperty("appVersion") as String?)?.removePrefix("v") ?: "0.1.0"
val appVersionCode = appVersion.substringBefore('-').split('.').map { it.toInt() }
    .let { (it + listOf(0, 0, 0)).take(3) }
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

val releaseKeystore = providers.environmentVariable("RELEASE_KEYSTORE").orNull?.takeIf { it.isNotBlank() }
val releaseKeystorePassword = providers.environmentVariable("RELEASE_KEYSTORE_PASSWORD").orNull

android {
    namespace = "com.rd.mipowertakeover"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.rd.mipowertakeover"
        minSdk = 30
        // 37 起搜尋本機的無線偵錯服務 (mDNS) 會多要一個「區域網路」權限，先維持 36
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // debug 用專案內固定的金鑰，讓本機與 CI 編出來的 debug 版可以互相覆蓋安裝。
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // 正式金鑰只由環境變數提供，不放進 repo
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = releaseKeystorePassword
                keyAlias = "mipowertakeover"
                keyPassword = releaseKeystorePassword
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            // 沒有正式金鑰時（本機試編）退回 debug 金鑰；release workflow 會擋下這種 APK
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("shared")
            // R8 會移除 WorkManager (Room) 用反射建立的類別，且只縮部分套件會造成
            // IllegalAccessError，v0.1.0 因此一啟動就閃退。APK 大小不是重點，直接關閉。
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.libadb.android)
    implementation(libs.conscrypt.android) // 配對需要的 TLS 1.3 金鑰匯出
    implementation(libs.work.runtime.ktx)
    testImplementation(libs.junit)
    // Android 的 org.json 在 JVM 單元測試中是空殼，改用真正的實作
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}