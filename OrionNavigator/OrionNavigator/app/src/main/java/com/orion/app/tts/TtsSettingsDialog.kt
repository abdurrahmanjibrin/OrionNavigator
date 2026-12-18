package com.orion.app.tts

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.orion.app.R
import com.orion.app.ui.SplashActivity
import kotlin.math.abs

/**
 * Reusable Accessibility-style TTS Speech Rate dialog.
 * Uses 5 clear, number-free speed presets:
 * Sangat Lambat, Lambat, Normal, Cepat, Sangat Cepat.
 */
object TtsSettingsDialog {

    private const val SAMPLE_PHRASE =
        "Ini adalah contoh kecepatan suara navigasi Orion. Lurus sepuluh langkah, lalu belok kanan."

    private data class SpeedLevel(val label: String, val rate: Float)

    private val LEVELS = listOf(
        SpeedLevel("Sangat Lambat", 0.55f),
        SpeedLevel("Lambat", 0.75f),
        SpeedLevel("Normal", 0.9f),
        SpeedLevel("Cepat", 1.25f),
        SpeedLevel("Sangat Cepat", 1.6f)
    )

    private fun rateToIndex(rate: Float): Int {
        var bestIdx = 2 // Normal
        var bestDiff = Float.MAX_VALUE
        LEVELS.forEachIndexed { idx, level ->
            val diff = abs(rate - level.rate)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = idx
            }
        }
        return bestIdx
    }

    fun show(
        context: Context,
        onPreviewSpeak: (text: String, rate: Float) -> Unit,
        onRestoreRate: (rate: Float) -> Unit,
        onSaved: (newRate: Float) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_tts_speed, null)

        val tvSpeedValue = view.findViewById<TextView>(R.id.tvTtsSpeedValue)
        val slider = view.findViewById<Slider>(R.id.sliderTtsSpeed)
        val btnSlowDown = view.findViewById<MaterialButton>(R.id.btnTtsSlowDown)
        val btnSpeedUp = view.findViewById<MaterialButton>(R.id.btnTtsSpeedUp)
        val btnPresetVerySlow = view.findViewById<MaterialButton>(R.id.btnPresetVerySlow)
        val btnPresetSlow = view.findViewById<MaterialButton>(R.id.btnPresetSlow)
        val btnPresetNormal = view.findViewById<MaterialButton>(R.id.btnPresetNormal)
        val btnPresetFast = view.findViewById<MaterialButton>(R.id.btnPresetFast)
        val btnPresetVeryFast = view.findViewById<MaterialButton>(R.id.btnPresetVeryFast)
        val btnTest = view.findViewById<MaterialButton>(R.id.btnTestTtsSpeed)
        val btnReset = view.findViewById<MaterialButton>(R.id.btnResetTtsSpeed)

        val initialRate = TTSManager.getSavedSpeechRate(context)
        var selectedIndex = rateToIndex(initialRate)
        var selectedRate = LEVELS[selectedIndex].rate
        var isSaved = false

        val primaryColor = ContextCompat.getColor(context, R.color.primary)
        val cardBgColor = ContextCompat.getColor(context, R.color.background_card)
        val textPrimaryColor = ContextCompat.getColor(context, R.color.text_primary)
        val whiteColor = ContextCompat.getColor(context, R.color.white)
        val borderColor = ContextCompat.getColor(context, R.color.glass_border)

        val presetButtons = listOf(
            btnPresetVerySlow,
            btnPresetSlow,
            btnPresetNormal,
            btnPresetFast,
            btnPresetVeryFast
        )

        fun updateUi(index: Int, fromSlider: Boolean = false) {
            val clampedIdx = index.coerceIn(0, LEVELS.lastIndex)
            selectedIndex = clampedIdx
            selectedRate = LEVELS[clampedIdx].rate
            tvSpeedValue.text = LEVELS[clampedIdx].label
            if (!fromSlider) {
                slider.value = clampedIdx.toFloat()
            }

            presetButtons.forEachIndexed { idx, btn ->
                val isSelected = idx == clampedIdx
                btn.backgroundTintList = ColorStateList.valueOf(if (isSelected) primaryColor else cardBgColor)
                btn.setTextColor(if (isSelected) whiteColor else textPrimaryColor)
                btn.strokeColor = ColorStateList.valueOf(if (isSelected) primaryColor else borderColor)
            }
        }

        updateUi(selectedIndex)

        slider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                updateUi(value.toInt(), fromSlider = true)
            }
        }

        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}

            override fun onStopTrackingTouch(slider: Slider) {
                val idx = slider.value.toInt().coerceIn(0, LEVELS.lastIndex)
                updateUi(idx, fromSlider = true)
                onPreviewSpeak("Kecepatan ${LEVELS[idx].label}", LEVELS[idx].rate)
            }
        })

        btnSlowDown.setOnClickListener {
            val nextIdx = (selectedIndex - 1).coerceAtLeast(0)
            updateUi(nextIdx)
            onPreviewSpeak("Kecepatan ${LEVELS[nextIdx].label}", LEVELS[nextIdx].rate)
        }

        btnSpeedUp.setOnClickListener {
            val nextIdx = (selectedIndex + 1).coerceAtMost(LEVELS.lastIndex)
            updateUi(nextIdx)
            onPreviewSpeak("Kecepatan ${LEVELS[nextIdx].label}", LEVELS[nextIdx].rate)
        }

        presetButtons.forEachIndexed { idx, btn ->
            btn.setOnClickListener {
                updateUi(idx)
                onPreviewSpeak(SAMPLE_PHRASE, LEVELS[idx].rate)
            }
        }

        btnTest.setOnClickListener {
            onPreviewSpeak(SAMPLE_PHRASE, selectedRate)
        }

        btnReset.setOnClickListener {
            val defIdx = rateToIndex(SplashActivity.DEFAULT_TTS_SPEECH_RATE)
            updateUi(defIdx)
            onPreviewSpeak("Kecepatan suara direset ke ${LEVELS[defIdx].label}", LEVELS[defIdx].rate)
        }

        val dialog = AlertDialog.Builder(context)
            .setView(view)
            .setPositiveButton("Simpan") { _, _ ->
                isSaved = true
                TTSManager.saveSpeechRate(context, selectedRate)
                onSaved(selectedRate)
                val msg = "Kecepatan suara disimpan ke ${LEVELS[selectedIndex].label}"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal") { d, _ ->
                d.dismiss()
            }
            .create()

        dialog.setOnDismissListener {
            if (!isSaved) {
                onRestoreRate(initialRate)
            }
        }

        dialog.show()
    }
}
