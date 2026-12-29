package com.github.danieladams456.morsebook.app

import android.app.Application
import androidx.test.runner.AndroidJUnitRunner
import com.github.danieladams456.morsebook.app.playback.MorseApplication

class FixtureRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        (app as? MorseApplication)?.disableCoverFetcher()
        copyFixtureBooks(context.assets, app.filesDir)
        super.callApplicationOnCreate(app)
    }
}
