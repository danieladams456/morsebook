plugins {
    alias(libs.plugins.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
}

// Both the upstream snapshot and derived APK asset live in the ignored build directory.
val catalogAssets = layout.buildDirectory.dir("generated/catalogAssets")
val catalogBuilder = configurations.create("catalogBuilder") {
    isCanBeConsumed = false
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
}
val prepareGutenbergCatalog = tasks.register<JavaExec>("prepareGutenbergCatalog") {
    val snapshot = layout.buildDirectory.file("gutenberg/pg_catalog.csv.gz").get().asFile
    // Android transparently expands assets ending in .gz. Keep the gzip stream intact.
    val asset = catalogAssets.get().file("gutenberg.index").asFile
    inputs.files(snapshot)
    outputs.file(asset)
    classpath = catalogBuilder
    mainClass.set("PrepareCatalogKt")
    args(snapshot, asset)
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
    sourceSets["main"].assets.srcDir(catalogAssets.get().asFile)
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

tasks.named("preBuild") { dependsOn(prepareGutenbergCatalog) }

dependencies {
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(project(":core"))
    catalogBuilder(project(":catalog-builder"))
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
