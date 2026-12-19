// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import com.talkbackvoiceclone.app.databinding.ActivityMainBinding
import com.talkbackvoiceclone.tts.BackendPolicy
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.model.ModelCatalog
import java.util.Locale

/**
 * Welcome screen and setup entry point. Shows the selected TTS backend, whether its
 * model is downloaded, and the active voice, and links to recording and model manager.
 */
class MainActivity : Activity() {

    private lateinit var binding: ActivityMainBinding
    private var probeTts: TextToSpeech? = null
    private var probeReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.manageModels.setOnClickListener {
            startActivity(Intent(this, ModelManagerActivity::class.java))
        }
        binding.voiceStyle.setOnClickListener {
            startActivity(Intent(this, VoiceStyleActivity::class.java))
        }
        binding.recordVoice.setOnClickListener {
            startActivity(Intent(this, VoiceRecordingActivity::class.java))
        }
        binding.testVoice.setOnClickListener { testVoice() }
        binding.openTtsSettings.setOnClickListener { openTtsSettings() }
        binding.viewProject.setOnClickListener { openProjectPage() }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        probeTts?.let { runCatching { it.shutdown() } }
        probeTts = null
        super.onDestroy()
    }

    private fun refreshStatus() {
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(packageName)
        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentServices(intent, 0)
        }
        binding.engineStatus.setText(
            if (services.isEmpty()) R.string.engine_status_missing else R.string.engine_status_registered,
        )

        val policy = BackendPolicy.resolve(this)
        val modelReady = ModelCatalog.isDownloaded(this, policy.selectedBackend.modelId)
        binding.backendStatus.text = getString(
            R.string.backend_status,
            policy.selectedBackend.displayName,
            if (modelReady) getString(R.string.model_ready) else getString(R.string.model_not_downloaded),
        )

        val profiles = VoiceProfileStore.available(this, policy.selectedBackend)
        val userVoice = profiles.firstOrNull { !it.bundled }
        val fallback = profiles.firstOrNull { it.mossBuiltin } ?: profiles.firstOrNull()
        binding.voiceStatus.setText(
            when {
                userVoice != null -> R.string.voice_status_user
                policy.selectedBackend == com.talkbackvoiceclone.tts.TtsBackend.MOSS_TTS_NANO ->
                    R.string.voice_status_builtin_moss
                fallback != null -> R.string.voice_status_bundled
                else -> R.string.voice_status_none
            },
        )
        binding.recordVoice.text = getString(
            if (userVoice != null) R.string.record_voice_again else R.string.record_voice,
        )
    }

    private fun testVoice() {
        val policy = BackendPolicy.resolve(this)
        if (!ModelCatalog.isDownloaded(this, policy.selectedBackend.modelId)) {
            Toast.makeText(this, R.string.test_voice_need_model, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, ModelManagerActivity::class.java))
            return
        }
        val existing = probeTts
        if (existing != null) {
            if (!probeReady) {
                Toast.makeText(this, R.string.test_voice_busy, Toast.LENGTH_SHORT).show()
                return
            }
            speakProbe(existing)
            return
        }
        Toast.makeText(this, R.string.test_voice_starting, Toast.LENGTH_SHORT).show()
        val tts = TextToSpeech(
            this,
            { status ->
                val current = probeTts
                if (status != TextToSpeech.SUCCESS || current == null) {
                    Toast.makeText(this, R.string.test_voice_init_failed, Toast.LENGTH_LONG).show()
                    finishProbe()
                    return@TextToSpeech
                }
                probeReady = true
                current.setLanguage(VoiceProfileStore.defaultProfile(this, policy.selectedBackend)?.locale ?: Locale.US)
                current.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        runOnUiThread {
                            Toast.makeText(this@MainActivity, R.string.test_voice_done, Toast.LENGTH_SHORT).show()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        onError(utteranceId, TextToSpeech.ERROR)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        runOnUiThread {
                            Toast.makeText(this@MainActivity, R.string.test_voice_failed, Toast.LENGTH_LONG).show()
                            probeReady = false
                        }
                    }
                })
                speakProbe(current)
            },
            packageName,
        )
        probeTts = tts
    }

    private fun speakProbe(tts: TextToSpeech) {
        val result = tts.speak(
            getString(R.string.test_phrase),
            TextToSpeech.QUEUE_FLUSH,
            null,
            "voiceclone-probe-" + System.currentTimeMillis(),
        )
        if (result == TextToSpeech.ERROR) {
            Toast.makeText(this, R.string.test_voice_failed, Toast.LENGTH_LONG).show()
            probeReady = false
        }
    }

    private fun finishProbe() {
        probeTts?.let { runCatching { it.shutdown() } }
        probeTts = null
        probeReady = false
    }

    private fun openTtsSettings() {
        // AOSP's TTS settings action; some OEM builds only expose the accessibility page.
        if (tryStartActivity(Intent(ACTION_TTS_SETTINGS))) return
        if (tryStartActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) return
        Toast.makeText(this, R.string.tts_settings_not_found, Toast.LENGTH_LONG).show()
    }

    private fun openProjectPage() {
        val projectUri = Uri.parse(getString(R.string.project_url))
        if (tryStartActivity(Intent(Intent.ACTION_VIEW, projectUri))) return
        Toast.makeText(this, R.string.browser_not_found, Toast.LENGTH_LONG).show()
    }

    private fun tryStartActivity(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    private companion object {
        const val ACTION_TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"
    }
}
