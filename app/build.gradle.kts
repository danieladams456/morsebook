plugins {
    alias(libs.plugins.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.github.danieladams456.morsebook.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    val uploadStorePath = providers.gradleProperty("morsebookUploadStoreFile").orNull
    if (uploadStorePath != null) {
        val uploadSigning = signingConfigs.create("release") {
            storeFile = file(uploadStorePath)
            storePassword = providers.gradleProperty("morsebookUploadStorePassword").get()
            keyAlias = providers.gradleProperty("morsebookUploadKeyAlias").get()
            keyPassword = providers.gradleProperty("morsebookUploadKeyPassword").get()
        }
        buildTypes.getByName("release").signingConfig = uploadSigning
    }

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
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets["main"].assets.srcDir("bundled-content")
    sourceSets["test"].resources.srcDir("bundled-content")
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(project(":core"))
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
