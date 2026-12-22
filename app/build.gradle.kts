import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}
val appVersionName: String = versionProps.getProperty("VERSION_NAME")?.trim()
    ?.takeIf { it.isNotEmpty() } ?: error("version.properties 缺少 VERSION_NAME")
val appVersionCode: Int = versionProps.getProperty("VERSION_CODE")?.trim()?.toIntOrNull()
    ?: error("version.properties 缺少合法的 VERSION_CODE")

// 正式签名：优先读取环境变量（CI 用 GitHub Secrets 注入），其次读取仓库根目录的 keystore.properties（本地发布用，不入库）
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
fun signingValue(envKey: String, propKey: String): String? =
    System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: keystoreProps.getProperty(propKey)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStoreFile: String? = signingValue("RELEASE_KEYSTORE_PATH", "storeFile")
val releaseStorePassword: String? = signingValue("RELEASE_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias: String? = signingValue("RELEASE_KEY_ALIAS", "keyAlias")
val releaseKeyPassword: String? = signingValue("RELEASE_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { !it.isNullOrEmpty() }
val releaseStoreFileObj: File = releaseStoreFile?.let { rootProject.file(it) }
    ?: rootProject.file("release.jks")

// 预置 AI 生图服务：测试者无需自行填写即可直接生图。
// 地址与模型名是公开信息，可随包发布；密钥只从环境变量（CI 用 GitHub Secrets 注入）
// 或仓库外的 ai.properties（本地打包用，不入库）读取，绝不写进源码。
val aiPropsFile = rootProject.file("ai.properties")
val aiProps = Properties().apply {
    if (aiPropsFile.exists()) aiPropsFile.inputStream().use { load(it) }
}
fun aiValue(envKey: String, propKey: String, default: String): String =
    System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: aiProps.getProperty(propKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: default

val aiPresetUrl = aiValue("BADGE_AI_PRESET_URL", "url", "https://api.vtry.de/v1/images/generations")
val aiPresetModel = aiValue("BADGE_AI_PRESET_MODEL", "model", "ImageModel")
val aiPresetKey = aiValue("BADGE_AI_PRESET_KEY", "key", "")

fun buildConfigString(value: String): String =
    "\"" + value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r") + "\""

if (aiPresetKey.isEmpty()) {
    logger.warn("[BadgeForAndroid] 未注入 BADGE_AI_PRESET_KEY：本次构建的安装包不会内置生图服务，测试者需自行配置。")
} else {
    logger.lifecycle("[BadgeForAndroid] 已注入预置生图服务：$aiPresetUrl（模型 $aiPresetModel）")
}

android {
    namespace = "com.pengtou.badgelite"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.pengtou.badgelite"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "AI_PRESET_URL", buildConfigString(aiPresetUrl))
        buildConfigField("String", "AI_PRESET_MODEL", buildConfigString(aiPresetModel))
        buildConfigField("String", "AI_PRESET_KEY", buildConfigString(aiPresetKey))
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFileObj
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
