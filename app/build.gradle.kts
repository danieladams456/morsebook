plugins {
    alias(libs.plugins.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Both the upstream snapshot and derived APK asset live in the ignored build directory.
val catalogAssets = layout.buildDirectory.dir("generated/catalogAssets")
val prepareGutenbergCatalog = tasks.register<Exec>("prepareGutenbergCatalog") {
    val script = file("tools/prepare_catalog.py")
    val snapshot = layout.buildDirectory.file("gutenberg/pg_catalog.csv.gz").get().asFile
    val asset = catalogAssets.get().file("gutenberg.index").asFile
    inputs.file(script)
    // A missing snapshot is downloaded by the script on a clean build.
    inputs.files(snapshot)
    outputs.file(asset)
    commandLine("python3", script, snapshot, asset)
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
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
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
    sourceSets["main"].assets.srcDir(catalogAssets.get().asFile)
    sourceSets["main"].assets.srcDir("bundled-content")
    sourceSets["test"].resources.srcDir("bundled-content")
    testOptions {
        unitTests.isIncludeAndroidResources = true
        screenshotTests.create("screenshotTest") {
            engineVersion = "0.0.1-alpha16"
            targetVariants.add("debug")
            dependencies {
                implementation("androidx.compose.ui:ui-tooling")
                implementation("com.android.tools.screenshot:screenshot-validation-api:0.0.1-alpha18")
            }
        }
    }
}

tasks.named("preBuild") { dependsOn(prepareGutenbergCatalog) }

dependencies {
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(project(":core"))
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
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
