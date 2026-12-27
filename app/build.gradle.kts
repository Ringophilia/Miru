// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
val isolatedDebug = providers.gradleProperty("miru.isolatedDebug").orNull == "true"

// Share the system language picker allowlist with AAPT. A bare "zh" filter
// selects only the default script, so keep each declared script explicitly.
val localeConfig = providers.fileContents(layout.projectDirectory.file("src/main/res/xml/locales_config.xml"))
val uiLanguages = localeConfig.asBytes.map { xml ->
    val locales = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(xml.inputStream()).getElementsByTagName("locale")
    (0 until locales.length).map { index ->
        val tag = locales.item(index).attributes.getNamedItem("android:name").nodeValue
        if ('-' in tag) "b+" + tag.replace('-', '+') else tag
    }.toSet()
}

android {
    namespace = "app.miru.browser"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "app.miru.browser"
        manifestPlaceholders["miruAppLabel"] = "@string/app_name"
        minSdk = 26
        targetSdk = 37
        versionCode = 34
        versionName = "2.0.0-beta.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    androidResources {
        localeFilters += uiLanguages.get()
        noCompress += listOf("pak", "dat", "bin")
    }
    sourceSets["main"].jniLibs.directories += rootProject.file("native/android-jniLibs").absolutePath
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // 发布签名读取未提交的 keystore.properties；缺省时用调试密钥，仅供本机安装。
    val releaseKeys = rootProject.file("keystore.properties").takeIf { it.exists() }
        ?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }
    signingConfigs {
        if (releaseKeys != null) create("release") {
            storeFile = rootProject.file(releaseKeys.getProperty("storeFile"))
            storePassword = releaseKeys.getProperty("storePassword")
            keyAlias = releaseKeys.getProperty("keyAlias")
            keyPassword = releaseKeys.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug {
            if (isolatedDebug) {
                applicationIdSuffix = ".validation"
                manifestPlaceholders["miruAppLabel"] = "Miru Test"
            }
            // x86_64 供模拟器与设备测试。
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            ndk { abiFilters += "arm64-v8a" }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    // Preserve license texts when multiple dependency JARs provide the same resource.
    packaging {
        resources.merges += listOf("META-INF/AL2.0", "META-INF/LGPL2.1")
        resources.excludes += listOf("play-services-*.properties")
    }
    bundle { abi { enableSplit = true } }
}
// 发布 APK 压缩 Chromium 与 Rust 原生库，安装时解压到 nativeLibraryDir。
androidComponents {
    onVariants(selector().withBuildType("release")) { it.packaging.jniLibs.useLegacyPackaging.set(true) }
}
dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:data"))
    implementation(project(":core:design"))
    implementation(project(":core:native-core"))
    implementation(project(":browser:adblock-rust"))
    implementation(project(":browser:engine-api"))
    implementation(project(":browser:engine-chromium"))
    implementation(project(":browser:toolbar"))
    implementation(project(":feature:ntp"))
    implementation(project(":feature:tabs"))
    implementation(project(":feature:menu"))
    implementation(project(":feature:history"))
    implementation(project(":feature:bookmarks"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:adblock"))
    implementation(project(":feature:downloads"))
    implementation(project(":feature:media-detect"))
    implementation(project(":feature:player"))
    implementation(project(":feature:offline"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.okhttp)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // Older Compose test dependencies resolve Espresso 3.5, which fails on API 37.
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.room.runtime)
    // Independent P11 sample-index capability probe; no production mapper/UI change.
    androidTestImplementation(libs.media3.extractor) {
        exclude(group = "com.google.errorprone", module = "error_prone_annotations")
    }
    // P6 capability probe only; this is not a production extraction engine decision.
    androidTestImplementation(libs.media3.inspector.frame) {
        // Compile-time annotations are already supplied by the tested application's
        // graph. Do not upgrade its consistent runtime graph just for this probe.
        exclude(group = "com.google.errorprone", module = "error_prone_annotations")
    }
    androidTestImplementation(libs.media3.okhttp) {
        exclude(group = "com.google.errorprone", module = "error_prone_annotations")
    }
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
