package com.orion.app

import android.app.Application
import com.orion.app.gemini.GeminiKeyProvider

class OrionApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        GeminiKeyProvider.init(this)
    }
}
