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
        val pin = groovy.json.JsonSlurper().parse(manifest) as Map<*, *>
        val counts = pin["providers"] as Map<*, *>
        args(asset, pin["entries"] as Int, pin["editions"] as Int, counts["gutenberg"] as Int, counts["standardEbooks"] as Int)
    }
}
