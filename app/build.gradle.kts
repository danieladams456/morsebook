import com.android.build.api.artifact.SingleArtifact
import morsebook.CatalogManifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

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
    androidResources.noCompress += "pb.gz"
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
        sourceSets["test"].kotlin.srcDir("src/fixtures/kotlin")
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

val catalogManifest = rootProject.file("catalog/manifest.json")
val catalogFiles = configurations.create("catalog") {
    isCanBeConsumed = false
}
dependencies {
    add(catalogFiles.name, project(path = ":catalog", configuration = "resolvedCatalog"))
}

// The Android asset merger expands .gz files and strips their extension.
// Add the verified stream after merging, before compression and packaging.
abstract class AddCatalog : DefaultTask() {
    @get:InputDirectory abstract val merged: DirectoryProperty
    @get:InputFile abstract val catalog: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun add() {
        files.sync {
            from(merged, catalog)
            into(output)
            duplicatesStrategy = DuplicatesStrategy.FAIL
        }
    }
}

fun verifyArchive(file: File, bundle: Boolean = false) {
    ZipFile(file).use { zip ->
        val path = if (bundle) "base/assets/catalog.pb.gz" else "assets/catalog.pb.gz"
        val entry = checkNotNull(zip.getEntry(path)) { "Missing catalog in $file" }
        check(bundle || entry.method == ZipEntry.STORED) { "Catalog was recompressed in $file" }
        zip.getInputStream(entry).use { CatalogManifest.read(catalogManifest).verify(it) }
    }
}

androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val add = tasks.register<AddCatalog>("add${name}Catalog") {
        catalog.set(layout.file(catalogFiles.elements.map { it.single().asFile }))
    }
    variant.artifacts.use(add).wiredWithDirectories(AddCatalog::merged, AddCatalog::output)
        .toTransform(SingleArtifact.ASSETS)

    val apks = variant.artifacts.get(SingleArtifact.APK)
    val verify = tasks.register("verify${name}Catalog") {
        inputs.file(catalogManifest)
        inputs.dir(apks)
        doLast {
            val files = apks.get().asFile.walk().filter { it.extension == "apk" }.toList()
            check(files.isNotEmpty()) { "No $name APK" }
            files.forEach { verifyArchive(it) }
        }
    }
    tasks.matching { it.name == "assemble$name" }.configureEach { dependsOn(verify) }

    val bundle = variant.artifacts.get(SingleArtifact.BUNDLE)
    val verifyBundle = tasks.register("verify${name}BundleCatalog") {
        inputs.file(catalogManifest)
        inputs.file(bundle)
        doLast { verifyArchive(bundle.get().asFile, bundle = true) }
    }
    tasks.matching { it.name == "bundle$name" }.configureEach { dependsOn(verifyBundle) }
}

dependencies {
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(project(":core"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.palette)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
