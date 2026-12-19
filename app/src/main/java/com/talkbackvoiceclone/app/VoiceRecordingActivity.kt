// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.View
import android.widget.Toast
import com.talkbackvoiceclone.app.databinding.ActivityVoiceRecordingBinding
import com.talkbackvoiceclone.tts.ModelStore
import com.talkbackvoiceclone.tts.VoiceProfileRegistrar
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Records the guide sentence for up to 10.03 s (the codec encoder's input window), then
 * trims/normalizes the take, encodes it to a voice profile and saves audio + transcript
 * in app-private storage. The guide sentence is the transcript, so it must be read as written.
 */
class VoiceRecordingActivity : Activity() {

    private lateinit var binding: ActivityVoiceRecordingBinding
    private lateinit var guide: String

    @Volatile private var recording = false
    @Volatile private var keepRecording = true
    private var encoding = false
    private var saved = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVoiceRecordingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        guide = getString(R.string.voice_guide)
        binding.guideText.text = guide
        binding.recordButton.setOnClickListener { onRecordButton() }
        binding.cancelButton.setOnClickListener { cancelRecording() }
        binding.deleteVoiceButton.setOnClickListener { confirmDelete() }
        idleUi()
    }

    override fun onResume() {
        super.onResume()
        if (!recording && !encoding) refreshSavedInfo()
    }

    override fun onDestroy() {
        recording = false
        super.onDestroy()
    }

    private fun refreshSavedInfo() {
        val has = VoiceProfileStore.hasUserVoice(this)
        binding.savedVoiceInfo.visibility = if (has) View.VISIBLE else View.GONE
        binding.deleteVoiceButton.visibility = if (has) View.VISIBLE else View.GONE
        if (has && !saved) binding.recordButton.text = getString(R.string.record_voice_again)
    }

    private fun idleUi() {
        binding.recordButton.isEnabled = true
        binding.cancelButton.visibility = View.GONE
        binding.recordProgress.isIndeterminate = false
        binding.recordProgress.progress = 0
        binding.savedVoiceInfo.visibility = View.GONE
        refreshSavedInfo()
        if (!saved) {
            binding.recordStatus.setText(R.string.record_idle_status)
            binding.recordButton.setText(
                if (VoiceProfileStore.hasUserVoice(this)) R.string.record_voice_again else R.string.record_voice,
            )
        }
    }

    private fun onRecordButton() {
        if (encoding) return
        if (saved) {
            finish()
            return
        }
        if (recording) {
            stopAndSave()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        startRecording()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            binding.recordStatus.setText(R.string.mic_denied)
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            binding.recordStatus.setText(R.string.mic_denied)
            return
        }
        val assetNames = assets.list(ModelStore.ASSET_DIR)?.toSet().orEmpty()
        if (Audio8Engine.ENCODER !in assetNames) {
            binding.recordStatus.setText(R.string.encoder_missing)
            return
        }
        keepRecording = true
        recording = true
        binding.recordButton.setText(R.string.record_stop)
        binding.cancelButton.visibility = View.VISIBLE
        binding.savedVoiceInfo.visibility = View.GONE
        binding.recordProgress.isIndeterminate = false
        binding.recordProgress.progress = 0
        binding.recordStatus.setText(R.string.recording_status)

        Thread({
            val pcm = ByteArrayOutputStream()
            var failure: Throwable? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    Audio8Engine.SR,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    Audio8Engine.SR,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, Audio8Engine.SR * 2),
                )
                try {
                    check(recorder.state == AudioRecord.STATE_INITIALIZED) { "the microphone did not open" }
                    val buf = ByteArray(Audio8Engine.SR / 10 * 2)
                    recorder.startRecording()
                    while (recording && pcm.size() < Audio8Engine.ENC_SAMPLES * 2) {
                        val n = recorder.read(buf, 0, minOf(buf.size, Audio8Engine.ENC_SAMPLES * 2 - pcm.size()))
                        if (n <= 0) break
                        pcm.write(buf, 0, n)
                        val pct = (pcm.size() * 100L / (Audio8Engine.ENC_SAMPLES * 2)).toInt()
                        runOnUiThread {
                            if (recording && !isFinishing) binding.recordProgress.progress = pct
                        }
                    }
                } finally {
                    runCatching { recorder.stop() }
                    recorder.release()
                }
            } catch (t: Throwable) {
                failure = t
            }
            recording = false
            val bytes = pcm.toByteArray()
            val shorts = ByteBuffer.wrap(bytes, 0, bytes.size - bytes.size % 2)
                .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val raw = FloatArray(shorts.limit()) { shorts.get(it) / 32768f }
            val keep = keepRecording
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                when {
                    failure != null -> {
                        idleUi()
                        binding.recordStatus.text = getString(R.string.record_failed, failure.message ?: failure.toString())
                    }
                    !keep -> {
                        idleUi()
                        binding.recordStatus.setText(R.string.record_cancelled)
                    }
                    else -> registerRecording(raw)
                }
            }
        }, "VoiceCloneRecorder").start()
    }

    private fun stopAndSave() {
        recording = false
        binding.recordButton.isEnabled = false
        binding.cancelButton.isEnabled = false
        binding.recordStatus.setText(R.string.record_processing)
    }

    private fun cancelRecording() {
        keepRecording = false
        recording = false
        binding.recordButton.isEnabled = false
        binding.cancelButton.isEnabled = false
        binding.recordStatus.setText(R.string.record_cancelling)
    }

    private fun registerRecording(raw: FloatArray) {
        encoding = true
        binding.recordButton.isEnabled = false
        binding.cancelButton.visibility = View.GONE
        binding.recordProgress.isIndeterminate = true
        binding.recordStatus.setText(R.string.record_registering)
        Thread({
            var result: VoiceProfileRegistrar.Result? = null
            var failure: Throwable? = null
            try {
                result = VoiceProfileRegistrar.register(
                    applicationContext,
                    raw,
                    guide,
                    Locale.getDefault(),
                    guide,
                )
            } catch (t: Throwable) {
                failure = t
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                encoding = false
                binding.recordProgress.isIndeterminate = false
                if (result != null) {
                    saved = true
                    binding.recordProgress.progress = 100
                    binding.recordButton.isEnabled = true
                    binding.recordButton.setText(R.string.done)
                    binding.savedVoiceInfo.visibility = View.VISIBLE
                    binding.savedVoiceInfo.setText(R.string.voice_saved_info)
                    binding.deleteVoiceButton.visibility = View.VISIBLE
                    binding.recordStatus.text = resources.getQuantityString(
                        R.plurals.voice_saved_frames,
                        result.frames,
                        result.keptSeconds,
                        result.frames,
                        result.createMs + result.encodeMs + result.closeMs,
                    )
                    Toast.makeText(this, R.string.voice_saved_toast, Toast.LENGTH_LONG).show()
                } else {
                    idleUi()
                    binding.recordStatus.text = getString(
                        R.string.record_failed,
                        failure?.message ?: failure.toString(),
                    )
                }
            }
        }, "VoiceCloneRegistrar").start()
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_voice_title)
            .setMessage(R.string.delete_voice_message)
            .setPositiveButton(R.string.delete_voice_yes) { _, _ ->
                VoiceProfileStore.deleteUserVoice(this)
                saved = false
                idleUi()
                binding.savedVoiceInfo.visibility = View.GONE
                binding.deleteVoiceButton.visibility = View.GONE
                binding.recordButton.setText(R.string.record_voice)
                binding.recordStatus.setText(R.string.voice_deleted)
            }
            .setNegativeButton(R.string.delete_voice_no, null)
            .show()
    }

    private companion object {
        const val REQ_MIC = 41
    }
}
