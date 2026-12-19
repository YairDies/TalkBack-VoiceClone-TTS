// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.app.Activity
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import com.talkbackvoiceclone.app.databinding.ActivityVoiceStyleBinding
import com.talkbackvoiceclone.tts.ProsodyHint
import com.talkbackvoiceclone.tts.ProsodyPreferences
import com.talkbackvoiceclone.tts.ProsodyPresets
import com.talkbackvoiceclone.tts.VoiceEmotion
import java.util.Locale
import kotlin.math.roundToInt

/**
 * "Estilo de voz": emotion label plus rate/pitch sliders. MOSS-TTS-Nano ONNX controls
 * prosody, not acted emotion; the selection is mapped to post-codec pitch/rate/volume.
 */
class VoiceStyleActivity : Activity() {

    private lateinit var binding: ActivityVoiceStyleBinding
    private lateinit var prefs: ProsodyPreferences
    private val emotions = VoiceEmotion.values()
    private var updating = false
    private var current: ProsodyHint = ProsodyHint()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVoiceStyleBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = ProsodyPreferences(this)
        current = prefs.load()

        val labels = emotions.map { emotionLabel(it) }
        binding.emotionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.emotionSpinner.setSelection(emotions.indexOf(current.emotion).coerceAtLeast(0))
        updating = true
        binding.rateSeek.progress = toSeek(current.rate)
        binding.pitchSeek.progress = toSeek(current.pitch)
        updating = false
        updateLabels()

        binding.emotionSpinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (updating) return
                current = ProsodyPresets.hint(emotions[position])
                updating = true
                binding.rateSeek.progress = toSeek(current.rate)
                binding.pitchSeek.progress = toSeek(current.pitch)
                updating = false
                updateLabels()
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        })
        binding.rateSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!updating) {
                    current = ProsodyPresets.withSliders(current, fromSeek(progress), current.pitch)
                    updateLabels()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        binding.pitchSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!updating) {
                    current = ProsodyPresets.withSliders(current, current.rate, fromSeek(progress))
                    updateLabels()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        binding.resetStyle.setOnClickListener {
            current = ProsodyPresets.hint(VoiceEmotion.NEUTRAL)
            updating = true
            binding.emotionSpinner.setSelection(emotions.indexOf(VoiceEmotion.NEUTRAL))
            binding.rateSeek.progress = toSeek(current.rate)
            binding.pitchSeek.progress = toSeek(current.pitch)
            updating = false
            updateLabels()
        }
        binding.saveStyle.setOnClickListener {
            prefs.save(current)
            Toast.makeText(this, R.string.style_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onPause() {
        super.onPause()
        prefs.save(current)
    }

    private fun updateLabels() {
        binding.rateLabel.text = getString(R.string.style_rate, current.rate)
        binding.pitchLabel.text = getString(R.string.style_pitch, current.pitch)
        binding.styleSummary.text = getString(
            R.string.style_summary,
            current.emotion.id,
            current.valence,
            current.arousal,
            current.intensity,
            current.volume,
        )
    }

    private fun emotionLabel(emotion: VoiceEmotion): String = getString(
        when (emotion) {
            VoiceEmotion.NEUTRAL -> R.string.style_emotion_neutral
            VoiceEmotion.WARM -> R.string.style_emotion_warm
            VoiceEmotion.LIVELY -> R.string.style_emotion_lively
            VoiceEmotion.SERIOUS -> R.string.style_emotion_serious
            VoiceEmotion.SOFT -> R.string.style_emotion_soft
        },
    )

    private fun toSeek(value: Float): Int =
        (((value - 0.8f) / 0.4f) * 100f).roundToInt().coerceIn(0, 100)

    private fun fromSeek(progress: Int): Float =
        ProsodyPresets.clampRate(0.8f + 0.4f * progress / 100f)

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)
}
