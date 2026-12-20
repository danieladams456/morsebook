package com.github.danieladams456.morsebook.app

import android.app.Application
import androidx.test.runner.AndroidJUnitRunner

class FixtureRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        copyFixtureBooks(context.assets, app.filesDir)
        super.callApplicationOnCreate(app)
    }
}
