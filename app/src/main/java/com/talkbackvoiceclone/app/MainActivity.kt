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
import android.widget.Toast
import com.talkbackvoiceclone.app.databinding.ActivityMainBinding

/**
 * Welcome screen and setup entry point for the TTS engine.
 *
 * The screen deliberately contains no inference code. Its job is to explain the
 * project state, confirm that the engine service was merged into the APK, and
 * send the user to Android's text-to-speech settings.
 */
class MainActivity : Activity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.openTtsSettings.setOnClickListener { openTtsSettings() }
        binding.viewProject.setOnClickListener { openProjectPage() }
    }

    override fun onResume() {
        super.onResume()
        refreshEngineStatus()
    }

    private fun refreshEngineStatus() {
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            .setPackage(packageName)

        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(
                intent,
                PackageManager.ResolveInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentServices(intent, 0)
        }

        binding.engineStatus.setText(
            if (services.isEmpty()) {
                R.string.engine_status_missing
            } else {
                R.string.engine_status_registered
            },
        )
    }

    private fun openTtsSettings() {
        // This is the platform settings action used by AOSP. Some OEM builds do
        // not expose it, so fall back to the accessibility settings page.
        if (tryStartActivity(Intent(ACTION_TTS_SETTINGS))) return
        if (tryStartActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) return

        Toast.makeText(this, R.string.tts_settings_not_found, Toast.LENGTH_LONG).show()
    }

    private fun openProjectPage() {
        val projectUri = Uri.parse(getString(R.string.project_url))
        if (tryStartActivity(Intent(Intent.ACTION_VIEW, projectUri))) return

        Toast.makeText(this, R.string.browser_not_found, Toast.LENGTH_LONG).show()
    }

    private fun tryStartActivity(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    private companion object {
        const val ACTION_TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"
    }
}
