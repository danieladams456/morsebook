package com.github.danieladams456.morsebook.app

import android.content.res.AssetManager
import com.github.danieladams456.morsebook.app.catalog.CoverFetcher
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import java.io.File

// External journeys clear app data before launch and run with networking disabled.
class FixtureApplication : MorseApplication() {
    override fun createCoverFetcher(): CoverFetcher? = null

    override fun onCreate() {
        super.onCreate()
        copyFixtureBooks(assets, filesDir)
    }
}

fun copyFixtureBooks(assets: AssetManager, filesDir: File) {
    val books = filesDir.resolve("books")
    if (books.exists()) return
    for (id in checkNotNull(assets.list("books"))) {
        val folder = books.resolve(id)
        check(folder.mkdirs())
        for (name in checkNotNull(assets.list("books/$id"))) {
            assets.open("books/$id/$name").use { input ->
                folder.resolve(name).outputStream().use { input.copyTo(it) }
            }
        }
    }
}
