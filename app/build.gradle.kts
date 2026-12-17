import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 버전: CI에서는 git 태그(v1.2.3)에서, 로컬에서는 gradle.properties 의 appVersion 에서 가져옵니다.
val appVersion: String = (System.getenv("APP_VERSION") ?: property("appVersion") as String).removePrefix("v")
val appVersionCode: Int = appVersion.split(".").map { it.toIntOrNull() ?: 0 }
    .let { (it + listOf(0, 0, 0)).take(3) }
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

// 업데이트를 확인할 GitHub 저장소 (owner/repo). CI에서는 GITHUB_REPOSITORY 가 자동으로 들어옵니다.
val updateRepo: String = System.getenv("GITHUB_REPOSITORY") ?: property("updateRepo") as String

// 서명 키: CI는 환경변수, 로컬은 ~/android-dev/keys/keystore.properties (git 에 올리지 않음)
val keyProps = Properties().apply {
    val f = file(System.getenv("KEYSTORE_PROPERTIES") ?: "${System.getProperty("user.home")}/android-dev/keys/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? = System.getenv(env) ?: keyProps.getProperty(prop)

android {
    namespace = "com.mangatrans"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mangatrans"
        minSdk = 30 // AccessibilityService.takeScreenshot 은 Android 11(API 30)부터
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")

        // 실제 휴대폰(arm64)용 네이티브 라이브러리만 넣어 APK 크기를 줄입니다.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            val store = signingValue("SIGNING_STORE_FILE", "storeFile")
            if (store != null) {
                storeFile = file(store)
                storePassword = signingValue("SIGNING_STORE_PASSWORD", "storePassword")
                keyAlias = signingValue("SIGNING_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("SIGNING_KEY_PASSWORD", "keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/*.kotlin_module", "META-INF/versions/**", "META-INF/INDEX.LIST",
            )
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // 기기 내 OCR / 번역 (Google ML Kit)
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:translate:17.0.3")

    // Claude API
    implementation("com.anthropic:anthropic-java:3.19.0")
}
