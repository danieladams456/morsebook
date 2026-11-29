plugins {
    alias(libs.plugins.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.serialization)
}

val testRunDir = providers.gradleProperty("morsebookTestRunDir").map { file(it) }.orNull

android {
    namespace = "com.github.danieladams456.morsebook.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.github.danieladams456.morsebook"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    sourceSets["main"].assets.srcDir("bundled-content")
    sourceSets["test"].resources.srcDir("bundled-content")
    testOptions.unitTests.isIncludeAndroidResources = true
    if (testRunDir != null) {
        testOptions.resultsDir = testRunDir.resolve("device/xml").absolutePath
        testOptions.reportDir = testRunDir.resolve("device/html").absolutePath
    }
}

if (testRunDir != null) {
    tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
        reports.junitXml.outputLocation.set(testRunDir.resolve("unit/xml"))
        reports.html.outputLocation.set(testRunDir.resolve("unit/html"))
    }
}

dependencies {
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(project(":core"))
    implementation(libs.kotlinx.serialization.json)
    implementation(platform("androidx.compose:compose-bom:2025.09.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation(libs.kotlin.test.junit)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.16")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.09.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
