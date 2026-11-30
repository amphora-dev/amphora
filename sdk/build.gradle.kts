plugins {
    id("amphora.android.library")
    id("amphora.android.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.amphora.sdk"
}

tasks.withType<Test>().configureEach {
    System.getProperty("amphora.pbt.seed")?.let { systemProperty("amphora.pbt.seed", it) }
}

dependencies {
    implementation(project(":ui"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.serialization.json)
}
