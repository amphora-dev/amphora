plugins {
    id("amphora.android.application")
    id("amphora.android.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.amphora"

    defaultConfig {
        applicationId = "app.amphora"
        versionCode = 4
        versionName = "0.1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    sourceSets {
        getByName("androidTest").assets.directories.add("build/generated/ftlTestAssets")
    }
}

val copyFtlTestAssets =
    tasks.register<Copy>("copyFtlTestAssets") {
        from(rootProject.file("tools/fextest")) {
            include("hello64.exe", "hello32.exe")
        }
        from(rootProject.file("tools/vktest/out")) {
            include("vktest-arm64.exe", "vktest64.exe", "vktest32.exe")
        }
        into(layout.buildDirectory.dir("generated/ftlTestAssets/ftl-tests"))
    }

tasks.matching { it.name == "mergeDebugAndroidTestAssets" }.configureEach {
    dependsOn(copyFtlTestAssets)
}

dependencies {
    implementation(project(":sdk"))
    implementation(project(":ui"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.serialization.json)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.kotlinx.coroutines.android)
}
