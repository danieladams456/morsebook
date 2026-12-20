plugins {
    alias(libs.plugins.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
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
        proguardFiles("proguard-rules.pro")
        isShrinkResources = true
    }

    defaultConfig {
        applicationId = "com.github.danieladams456.morsebook"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "com.github.danieladams456.morsebook.app.FixtureRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/offlineCatalog").get().asFile)
    sourceSets["androidTest"].assets.srcDir("src/fixtures/assets")
    // Only the offline process-loss and Maestro runs need fixtures in the target APK.
    if (providers.gradleProperty("deviceFixtures").isPresent) {
        sourceSets["debug"].apply {
            manifest.srcFile("src/fixtures/AndroidManifest.xml")
            kotlin.srcDir("src/fixtures/kotlin")
            assets.srcDir("src/fixtures/assets")
        }
    } else {
        sourceSets["androidTest"].kotlin.srcDir("src/fixtures/kotlin")
    }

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

val catalogAsset = layout.buildDirectory.file("generated/offlineCatalog/catalog.index")
tasks.named("preBuild") {
    doFirst {
        check(catalogAsset.get().asFile.isFile) {
            "Missing catalog.index. Run tools/standardebooks/build.py before building Android (see README)."
        }
    }
}

dependencies {
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(project(":core"))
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
