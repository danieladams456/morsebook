import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonSlurper
import java.io.OutputStream
import java.time.LocalDate
import java.security.DigestInputStream
import java.security.MessageDigest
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

val candidate = rootProject.layout.projectDirectory.dir("tools/catalog/build")
val catalogManifest = candidate.file("manifest.json").asFile
val catalogFile = candidate.file("catalog.pb.gz").asFile

fun verifyCatalog(stream: java.io.InputStream, size: Long) {
    val pin = JsonSlurper().parse(catalogManifest) as Map<*, *>
    val version = pin["version"] as String
    val counts = pin["providers"] as Map<*, *>
    require(pin["schemaVersion"] == 1 && version.matches(Regex("""\d{4}\.\d{2}\.\d{2}\.[1-9]\d*""")))
    LocalDate.parse(version.substringBeforeLast('.').replace('.', '-'))
    require(pin["url"] == "https://github.com/danieladams456/morsebook/releases/download/catalog-$version/catalog.pb.gz")
    require(counts.keys == setOf("gutenberg", "standardEbooks") && counts.values.all { it is Int && it > 0 })
    require(counts.values.sumOf { it as Int } == pin["editions"] && pin["entries"] as Int in 1..(pin["editions"] as Int))
    val hash = MessageDigest.getInstance("SHA-256")
    DigestInputStream(stream, hash).transferTo(OutputStream.nullOutputStream())
    check(size > 0 && size == (pin["compressedBytes"] as Int).toLong() && hash.digest().toHexString() == pin["sha256"]) {
        "Catalog length or digest mismatch for $version. Regenerate with tools/catalog/build.py."
    }
}

// Transitional source until the first release provides a committed pin (#61).
val stageCatalog = tasks.register<Sync>("stageCatalog") {
    from(providers.provider {
        check(catalogFile.isFile && catalogManifest.isFile) {
            "Run tools/catalog/build.py --skip-se-refresh before building Android (see README)."
        }
        catalogFile
    })
    into(layout.buildDirectory.dir("generated/offlineCatalog"))
    inputs.file(catalogManifest)
    outputs.upToDateWhen { false }
    doFirst { catalogFile.inputStream().use { verifyCatalog(it, catalogFile.length()) } }
}

// The Android asset merger expands .gz files and strips their extension.
// Add the verified stream after merging, before compression and packaging.
abstract class AddCatalog : DefaultTask() {
    @get:InputDirectory abstract val merged: DirectoryProperty
    @get:InputDirectory abstract val catalog: DirectoryProperty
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
        zip.getInputStream(entry).use { verifyCatalog(it, entry.size) }
    }
}

androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val add = tasks.register<AddCatalog>("add${name}Catalog") {
        catalog.fileProvider(stageCatalog.map { it.destinationDir })
    }
    variant.artifacts.use(add).wiredWithDirectories(AddCatalog::merged, AddCatalog::output)
        .toTransform(SingleArtifact.ASSETS)

    val apks = variant.artifacts.get(SingleArtifact.APK)
    val verify = tasks.register("verify${name}Catalog") {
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
        inputs.file(bundle)
        doLast { verifyArchive(bundle.get().asFile, bundle = true) }
    }
    tasks.matching { it.name == "bundle$name" }.configureEach { dependsOn(verifyBundle) }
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
