import morsebook.CatalogManifest

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    alias(libs.plugins.protobuf)
}

dependencies {
    api(libs.protobuf.lite)
    testImplementation(libs.kotlin.test.junit)
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}" }
    generateProtoTasks {
        all().configureEach {
            builtins { named("java") { option("lite") } }
        }
    }
}

tasks.register<JavaExec>("validateCatalog") {
    val candidate = rootProject.file("tools/catalog/build")
    val manifest = candidate.resolve("manifest.json")
    val asset = candidate.resolve("catalog.pb.gz")
    inputs.files(manifest, asset)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.github.danieladams456.morsebook.catalog.ValidateCatalogKt")
    maxHeapSize = "1g"
    doFirst {
        val pin = CatalogManifest.read(manifest)
        asset.inputStream().use { pin.verify(it) }
        args(asset, pin.entries, pin.editions, pin.gutenberg, pin.standardEbooks)
    }
}
