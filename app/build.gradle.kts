import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-kapt")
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
        versionCode = 81
        versionName = "5.9.1"
        ndk { abiFilters += listOf("arm64-v8a") }

        buildConfigField("String", "SUPPORT_URL", "\"${supportProp("SUPPORT_URL")}\"")
        buildConfigField("String", "SUPPORT_PROVIDER", "\"${supportProp("SUPPORT_PROVIDER")}\"")
        buildConfigField("String", "SUPPORT_CCP_NUMBER", "\"${supportProp("SUPPORT_CCP_NUMBER")}\"")
        buildConfigField("String", "SUPPORT_CCP_KEY", "\"${supportProp("SUPPORT_CCP_KEY")}\"")
        buildConfigField("String", "SUPPORT_RIP", "\"${supportProp("SUPPORT_RIP")}\"")
        buildConfigField("String", "SUPPORT_REDOTPAY_ID", "\"${supportProp("SUPPORT_REDOTPAY_ID")}\"")
        val ghRepo = (System.getenv("GITHUB_REPOSITORY") ?: supportProp("GITHUB_REPO")).replace("\"", "\\\"")
        buildConfigField("String", "GITHUB_REPO", "\"$ghRepo\"")
        buildConfigField("String", "LOG_WEBHOOK_URL", "\"${supportProp("LOG_WEBHOOK_URL")}\"")
    }

    signingConfigs {
        // Debug: use committed keystore so every CI build has the same signature
        getByName("debug") {
            storeFile = rootProject.file("app/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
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
        debug {
            // Same package name as release so updates install without uninstalling
            // Sign with release key when available so Android accepts the update
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            // PR 7: Enable R8 minification and resource shrinking
            isMinifyEnabled = true
            isShrinkResources = true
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
        dataBinding = true  // Required for Room kapt
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources.excludes += setOf("META-INF/*.kotlin_module", "kotlin/**")
    }

    lint {
        // PR 7: Stricter lint for release builds
        abortOnError = false  // Don't fail build, but report all issues
        checkReleaseBuilds = true
        warningsAsErrors = false
        checkDependencies = true
    }
}

dependencies {
    // Security overrides for vulnerable transitive libraries from the download engine/Media3.
    // Same major versions; no additional runtime component unless already required transitively.
    implementation(platform("com.fasterxml.jackson:jackson-bom:2.18.11"))
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("GHSA-xxph-c9ww-hj94: deserialization allocation bounds")
        }
        implementation("commons-io:commons-io:2.15.1") {
            because("Fix XML reader DoS and path normalization advisories")
        }
        implementation("org.apache.commons:commons-lang3:3.18.0") {
            because("GHSA-j288-q9x7-2f5v in the patched archive library's transitive dependency")
        }
        implementation("org.apache.commons:commons-compress:1.26.0") {
            because("Fix archive parser infinite-loop and allocation advisories")
        }
    }

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    
    // Room database (PR 3)
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    kapt("androidx.room:room-compiler:$roomVersion") {
        // Ensure kapt generates correct Kotlin code
        exclude(group = "com.google.auto.value", module = "auto-value-annotations")
    }
    
    kapt {
        correctErrorTypes = true
    }

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260719")

    // yt-dlp + bundled CPython + QuickJS + FFmpeg + aria2c
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:aria2c:0.18.1")
}

// Emit the actual resolved component graph for OSV; no plugin/runtime dependency required.
tasks.register("securityDependencyInventory") {
    doLast {
        val coordinates = sortedSetOf<String>()
        listOf("debugRuntimeClasspath", "debugUnitTestRuntimeClasspath", "releaseRuntimeClasspath").forEach { name ->
            configurations.getByName(name).incoming.resolutionResult.allComponents.forEach { component ->
                val id = component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
                if (id != null) coordinates += "${id.group}:${id.module}:${id.version}"
            }
        }
        val output = layout.buildDirectory.file("reports/security/maven-coordinates.txt").get().asFile
        output.parentFile.mkdirs()
        output.writeText(coordinates.joinToString("\n", postfix = "\n"))
    }
}
