// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "app.miru.ntp"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
java { toolchain.languageVersion.set(JavaLanguageVersion.of(17)) }
dependencies {
    implementation(project(":core:design"))
    implementation(libs.androidx.datastore.preferences)
    testImplementation(libs.junit)
}
