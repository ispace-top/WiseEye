plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 可选的 release 签名配置：
// 通过环境变量提供 keystore（CI 使用 GitHub Secrets，本地开发可自行 export）。
// 未提供时 release 构建会回退到 debug 签名，保证产物始终可安装。
//   WISEEYE_KEYSTORE_FILE      keystore 路径
//   WISEEYE_KEYSTORE_PASSWORD  keystore 密码
//   WISEEYE_KEY_ALIAS          key 别名（默认 wiseeye）
//   WISEEYE_KEY_PASSWORD       key 密码（默认与 keystore 密码相同）
val releaseKeystorePassword = System.getenv("WISEEYE_KEYSTORE_PASSWORD")
val releaseKeystorePath = System.getenv("WISEEYE_KEYSTORE_FILE")
    ?: (project.findProperty("wiseEyeKeystoreFile") as String?)
val releaseKeystoreFile = releaseKeystorePath
    ?.takeIf { it.isNotBlank() && !releaseKeystorePassword.isNullOrEmpty() }
    ?.let { rootProject.file(it) }
    ?.takeIf { it.isFile }

android {
    namespace = "top.ispace.wiseeye"
    compileSdk = 34

    defaultConfig {
        applicationId = "top.ispace.wiseeye"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1.2.6"

        // CI 通过 Gradle 参数覆盖版本号：
        //   -PversionCodeOverride=123 -PversionNameOverride=1.2.3 -PversionNameSuffix=-dev.123
        (project.findProperty("versionCodeOverride") as String?)
            ?.toIntOrNull()
            ?.let { versionCode = it }
        (project.findProperty("versionNameOverride") as String?)
            ?.takeIf { it.isNotBlank() }
            ?.let { versionName = it }
        (project.findProperty("versionNameSuffix") as String?)
            ?.takeIf { it.isNotBlank() }
            ?.let { versionNameSuffix = it }
    }

    signingConfigs {
        if (releaseKeystoreFile != null) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePassword
                keyAlias = System.getenv("WISEEYE_KEY_ALIAS") ?: "wiseeye"
                keyPassword = System.getenv("WISEEYE_KEY_PASSWORD") ?: releaseKeystorePassword
            }
        }
    }

    val requireReleaseSigning = (project.findProperty("requireReleaseSigning") as String?) == "true"

    buildTypes {
        debug {
            // CI 也使用固定的签名密钥构建 dev 包，避免每次 debug keystore 都是新的导致无法覆盖安装。
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        release {
            if (requireReleaseSigning && signingConfigs.findByName("release") == null) {
                throw GradleException("release 构建必须提供 WISEEYE_KEYSTORE_FILE + WISEEYE_KEYSTORE_PASSWORD（或 -PwiseEyeKeystoreFile）")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 有正式签名就用正式签名，否则回退到 debug 签名（APK 仍然可安装）。
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        buildConfig = true
    }

    // 同一 applicationId、同一 release 签名、同一 versionCode；渠道只作为构建标识，
    // 不使用 applicationIdSuffix，避免各商店包无法互相覆盖升级。
    flavorDimensions += "channel"
    val channels = mapOf(
        "github" to false,
        "xiaomi" to true,
        "oppo" to true,
        "vivo" to true,
        "honor" to true,
        "huawei" to true
    )
    productFlavors {
        channels.forEach { (name, adsEnabled) ->
            create(name) {
                dimension = "channel"
                buildConfigField("String", "APP_CHANNEL", "\"$name\"")
                buildConfigField("boolean", "ADS_ENABLED", adsEnabled.toString())
                resValue("string", "app_channel", name)
                manifestPlaceholders["appChannel"] = name
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")
    implementation("com.google.android.material:material:1.12.0")

    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    testImplementation("junit:junit:4.13.2")
}
