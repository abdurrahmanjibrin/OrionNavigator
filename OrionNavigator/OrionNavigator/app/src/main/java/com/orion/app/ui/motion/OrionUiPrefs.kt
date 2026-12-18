package com.orion.app.ui.motion

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AppCompatDelegate

/**
 * OrionUiPrefs — Persists UI preferences for Theme (Light default),
 * Voice Guidance (On/Off), and detects active TalkBack screen reader
 * so ORION does not duplicate screen-reader narration.
 */
object OrionUiPrefs {
    private const val PREFS_NAME = "OrionPrefs"
    private const val KEY_DARK_MODE = "ui_dark_mode"
    private const val KEY_VOICE_GUIDANCE_ENABLED = "ui_voice_guidance_enabled"

    fun isDarkMode(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DARK_MODE, false) // Default: Light theme
    }

    fun setDarkMode(context: Context, dark: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_DARK_MODE, dark).apply()
        AppCompatDelegate.setDefaultNightMode(
            if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    fun applySavedTheme(context: Context) {
        val dark = isDarkMode(context)
        AppCompatDelegate.setDefaultNightMode(
            if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    fun isVoiceGuidanceEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_VOICE_GUIDANCE_ENABLED, true) // Default: On
    }

    fun setVoiceGuidanceEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_VOICE_GUIDANCE_ENABLED, enabled).apply()
    }

    /**
     * Returns true when Android TalkBack (or another touch-exploration screen reader)
     * is currently active. Per talkbackGuide.md §1 & §6.4, ORION must not read UI
     * screens/controls aloud when TalkBack already narrates them.
     */
    fun isTalkBackActive(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        return am != null && am.isEnabled && am.isTouchExplorationEnabled
    }

    /**
     * True only when ORION should speak general UI screen/control announcements
     * (i.e. Suara Panduan is ON and TalkBack is NOT already reading the UI).
     */
    fun shouldSpeakUi(context: Context): Boolean {
        return isVoiceGuidanceEnabled(context) && !isTalkBackActive(context)
    }
}
