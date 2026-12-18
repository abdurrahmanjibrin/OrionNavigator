package com.orion.app

import android.app.Application
import com.orion.app.gemini.GeminiKeyProvider
import com.orion.app.ui.motion.OrionUiPrefs

class OrionApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        OrionUiPrefs.applySavedTheme(this)
        GeminiKeyProvider.init(this)
    }
}
