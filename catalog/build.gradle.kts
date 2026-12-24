import morsebook.CatalogCache
import morsebook.CatalogManifest

plugins { base }

val catalogManifest = file("manifest.json")
val catalogHome = gradle.gradleUserHomeDir.toPath()
val offline = gradle.startParameter.isOffline
val staged = layout.buildDirectory.file("generated/offlineCatalog/catalog.pb.gz")

val seedCatalogCache = tasks.register("seedCatalogCache") {
    val source = rootProject.layout.projectDirectory.file(providers.gradleProperty("catalogFile"))
    inputs.file(catalogManifest)
    inputs.file(source).withPropertyName("catalogFile")
    doLast {
        CatalogCache(catalogHome, CatalogManifest.read(catalogManifest)).seed(source.get().asFile.toPath())
    }
}

val resolveCatalog = tasks.register("resolveCatalog") {
    inputs.file(catalogManifest)
    outputs.file(staged)
    doNotTrackState("Verify the shared cache and stage the pinned bytes on every build")
    mustRunAfter(seedCatalogCache)
    doLast {
        val target = staged.get().asFile.toPath()
        CatalogCache(catalogHome, CatalogManifest.read(catalogManifest))
            .stage(target, offline)
    }
}

val resolvedCatalog = configurations.create("resolvedCatalog") {
    isCanBeConsumed = true
    isCanBeResolved = false
}
artifacts.add(resolvedCatalog.name, staged) {
    builtBy(resolveCatalog)
}
