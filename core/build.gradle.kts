import morsebook.CatalogManifest

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    alias(libs.plugins.protobuf)
}

val catalog = configurations.create("catalog") {
    isCanBeConsumed = false
}

dependencies {
    add(catalog.name, project(path = ":catalog", configuration = "resolvedCatalog"))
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
    val manifest = rootProject.file("catalog/manifest.json")
    inputs.file(manifest)
    inputs.files(catalog)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.github.danieladams456.morsebook.catalog.ValidateCatalogKt")
    maxHeapSize = "1g"
    doFirst {
        val asset = catalog.singleFile
        val pin = CatalogManifest.read(manifest)
        asset.inputStream().use { pin.verify(it) }
        args(asset, pin.entries, pin.editions, pin.gutenberg, pin.standardEbooks)
    }
}
