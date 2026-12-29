package com.github.danieladams456.morsebook.app

import com.github.danieladams456.morsebook.app.catalog.CoverFetcher
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import java.io.File

open class TestApplication : MorseApplication() {
    override fun createCoverFetcher(): CoverFetcher? = null

    override fun onCreate() {
        super.onCreate()
        File("src/fixtures/assets/books").copyRecursively(filesDir.resolve("books"))
    }
}
