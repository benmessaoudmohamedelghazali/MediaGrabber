import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
//  SIGNING CONFIGURATION (Open-Source Safe)
//  Release signing reads from gitignored `keystore.properties` or environment
//  variables (GRABBER_STORE_PASSWORD, GRABBER_KEY_PASSWORD). If absent, local
//  contributors can still build debug APKs cleanly.
// ---------------------------------------------------------------------------
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val storePath = keystoreProps.getProperty("storeFile") ?: System.getenv("GRABBER_STORE_FILE") ?: "grabber-release.jks"
val storePwd = keystoreProps.getProperty("storePassword") ?: System.getenv("GRABBER_STORE_PASSWORD") ?: ""
val keyAliasName = keystoreProps.getProperty("keyAlias") ?: System.getenv("GRABBER_KEY_ALIAS") ?: "grabber"
val keyPwd = keystoreProps.getProperty("keyPassword") ?: System.getenv("GRABBER_KEY_PASSWORD") ?: ""
val hasReleaseSigning = rootProject.file(storePath).exists() && storePwd.isNotEmpty() && keyPwd.isNotEmpty()

// Optional maintainer support/donation config (gitignored `support.properties`)
val supportPropsFile = rootProject.file("support.properties")
val supportProps = Properties().apply {
    if (supportPropsFile.exists()) supportPropsFile.inputStream().use { load(it) }
}
fun supportProp(key: String): String =
    (supportProps.getProperty(key) ?: "").replace("\"", "\\\"")

android {
    namespace = "com.mediahub.grabber"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mediahub.grabber"
        minSdk = 29            // Android 10+ (MediaStore RELATIVE_PATH/IS_PENDING floor)
        targetSdk = 34
        versionCode = 30
        versionName = "3.0.0"
        ndk { abiFilters += listOf("arm64-v8a") }

        buildConfigField("String", "SUPPORT_URL", "\"${supportProp("SUPPORT_URL")}\"")
        buildConfigField("String", "SUPPORT_PROVIDER", "\"${supportProp("SUPPORT_PROVIDER")}\"")
        buildConfigField("String", "SUPPORT_CCP_NUMBER", "\"${supportProp("SUPPORT_CCP_NUMBER")}\"")
        buildConfigField("String", "SUPPORT_CCP_KEY", "\"${supportProp("SUPPORT_CCP_KEY")}\"")
        buildConfigField("String", "SUPPORT_RIP", "\"${supportProp("SUPPORT_RIP")}\"")
        buildConfigField("String", "SUPPORT_REDOTPAY_ID", "\"${supportProp("SUPPORT_REDOTPAY_ID")}\"")
        val ghRepo = (System.getenv("GITHUB_REPOSITORY") ?: supportProp("GITHUB_REPO")).replace("\"", "\\\"")
        buildConfigField("String", "GITHUB_REPO", "\"$ghRepo\"")
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(storePath)
                storePassword = storePwd
                keyAlias = keyAliasName
                keyPassword = keyPwd
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources.excludes += setOf("META-INF/*.kotlin_module", "kotlin/**")
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    // yt-dlp + bundled CPython + QuickJS + FFmpeg + aria2c
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:aria2c:0.18.1")
}
