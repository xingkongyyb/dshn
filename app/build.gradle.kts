import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val skipBundledEnv = providers.gradleProperty("dshnSkipBundledEnv").map { it.equals("true", ignoreCase = true) }.getOrElse(false)

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

fun signingProp(name: String): String? =
    providers.gradleProperty(name).orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }
        ?: localProps.getProperty(name)?.takeIf { it.isNotBlank() }

val alphaStoreFilePath = signingProp("DSHN_ALPHA_STORE_FILE")
val alphaStorePassword = signingProp("DSHN_ALPHA_STORE_PASSWORD")
val alphaKeyAlias = signingProp("DSHN_ALPHA_KEY_ALIAS")
val alphaKeyPassword = signingProp("DSHN_ALPHA_KEY_PASSWORD")
val hasAlphaSigningConfig = !alphaStoreFilePath.isNullOrBlank() &&
    !alphaStorePassword.isNullOrBlank() &&
    !alphaKeyAlias.isNullOrBlank() &&
    !alphaKeyPassword.isNullOrBlank() &&
    file(alphaStoreFilePath).isFile

android {
    namespace = "dev.dshn.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "dev.dshn.app.alpha"
        minSdk = 30
        targetSdk = 36
        // Structured versionCode: MMmmppbb -> 0.5.0-alpha.2 = 50002 (0.5.x Alpha track, disjoint from 0.4.x RC 400xx)
        versionCode = 50002
        versionName = "0.5.0-alpha.2"
        manifestPlaceholders["dshnDeepLinkScheme"] = "dshn-alpha"
        resValue("string", "dshn_deep_link_scheme", "dshn-alpha")
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (hasAlphaSigningConfig) {
            create("alphaRelease") {
                storeFile = file(alphaStoreFilePath!!)
                storePassword = alphaStorePassword
                keyAlias = alphaKeyAlias
                keyPassword = alphaKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasAlphaSigningConfig) {
                signingConfig = signingConfigs.getByName("alphaRelease")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // R8-minified developer/testing build: uses the dedicated Alpha signing key when configured locally
        // so Alpha and RC APKs never share a certificate; falls back to debug keystore in keyless CI.
        create("devRelease") {
            initWith(getByName("release"))
            signingConfig = if (hasAlphaSigningConfig) {
                signingConfigs.getByName("alphaRelease")
            } else {
                signingConfigs.getByName("debug")
            }
            versionNameSuffix = "-dev"
            matchingFallbacks += listOf("release")
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    androidResources {
        noCompress += listOf("gz", "tgz", "zst", "bin")
        if (skipBundledEnv) {
            ignoreAssetsPattern = "!*.bin:!bundle-manifest.json:!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlinOptions { jvmTarget = "21" }
}

dependencies {
    implementation(project(":core:security"))
    implementation(project(":core:data"))
    implementation(project(":core:bridge"))
    implementation(project(":core:runtime"))
    implementation(project(":core:ui"))

    implementation(project(":feature:setup"))
    implementation(project(":feature:chat"))
    implementation(project(":feature:terminal"))
    implementation(project(":feature:bridge"))
    implementation(project(":feature:settings"))

    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
