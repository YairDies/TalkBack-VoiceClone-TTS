// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Toast
import com.talkbackvoiceclone.app.databinding.ActivityVoiceRecordingBinding
import com.talkbackvoiceclone.tts.ReferenceRules
import com.talkbackvoiceclone.tts.VoiceProfileRegistrar
import com.talkbackvoiceclone.tts.VoiceProfileStore
import com.talkbackvoiceclone.tts.audio.AudioFileDecoder
import com.talkbackvoiceclone.tts.audio8.Audio8Engine
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Records up to 30 s or imports a WAV/MP3/OGG file (10-30 s). The user must review and
 * confirm the exact transcript before saving. The reference WAV and ref_text are stored
 * privately; MOSS encodes its own codes later in the TTS service.
 */
class VoiceRecordingActivity : Activity() {

    private lateinit var binding: ActivityVoiceRecordingBinding
    private lateinit var guide: String

    @Volatile private var recording = false
    @Volatile private var keepRecording = true
    private var processing = false
    private var saved = false

    private var pendingAudio: FloatArray? = null
    private var pendingSampleRate = 0
    private var pendingSourceName: String = ""
    private var pendingIsRecording = false
    private var pendingDuration = 0.0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVoiceRecordingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        guide = getString(R.string.voice_guide)
        binding.guideText.text = guide
        binding.transcriptInput.setText(guide)

        binding.recordButton.setOnClickListener { onRecordButton() }
        binding.uploadButton.setOnClickListener { pickAudioFile() }
        binding.cancelButton.setOnClickListener { onCancelButton() }
        binding.saveButton.setOnClickListener { onSaveButton() }
        binding.deleteVoiceButton.setOnClickListener { confirmDelete() }
        binding.transcriptInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateTranscriptWarning()
        })
        resetIdle()
    }

    override fun onResume() {
        super.onResume()
        refreshSavedInfo()
    }

    override fun onDestroy() {
        recording = false
        super.onDestroy()
    }

    private fun refreshSavedInfo() {
        val has = VoiceProfileStore.hasUserVoice(this)
        if (pendingAudio == null) {
            binding.savedVoiceInfo.visibility = if (has) View.VISIBLE else View.GONE
            binding.deleteVoiceButton.visibility = if (has) View.VISIBLE else View.GONE
        }
    }

    /** Idle screen: ready to record or upload. Pending audio is discarded. */
    private fun resetIdle() {
        pendingAudio = null
        pendingSampleRate = 0
        pendingSourceName = ""
        pendingIsRecording = false
        pendingDuration = 0.0
        processing = false
        binding.recordButton.isEnabled = true
        binding.recordButton.setText(
            if (VoiceProfileStore.hasUserVoice(this)) R.string.record_voice_again else R.string.record_voice,
        )
        binding.uploadButton.isEnabled = true
        binding.uploadButton.setText(R.string.upload_audio)
        binding.cancelButton.visibility = View.GONE
        binding.cancelButton.isEnabled = true
        binding.cancelButton.setText(R.string.record_cancel)
        binding.saveButton.isEnabled = false
        binding.transcriptInput.isEnabled = true
        binding.confirmTranscript.isChecked = false
        binding.confirmTranscript.isEnabled = true
        binding.recordProgress.isIndeterminate = false
        binding.recordProgress.progress = 0
        binding.recordTimer.setText(R.string.record_timer_idle)
        binding.sourceInfo.visibility = View.GONE
        binding.guideCard.visibility = View.VISIBLE
        binding.savedVoiceInfo.visibility = if (VoiceProfileStore.hasUserVoice(this)) View.VISIBLE else View.GONE
        binding.deleteVoiceButton.visibility = if (VoiceProfileStore.hasUserVoice(this)) View.VISIBLE else View.GONE
        binding.recordStatus.setText(R.string.record_idle_status)
        updateTranscriptWarning()
    }

    private fun updateUiForPending() {
        binding.recordButton.isEnabled = true
        binding.recordButton.setText(R.string.record_again)
        binding.uploadButton.isEnabled = true
        binding.uploadButton.setText(R.string.upload_another)
        binding.cancelButton.visibility = View.VISIBLE
        binding.cancelButton.setText(R.string.discard_audio)
        binding.cancelButton.isEnabled = true
        binding.saveButton.isEnabled = true
        binding.transcriptInput.isEnabled = true
        binding.confirmTranscript.isEnabled = true
        binding.recordProgress.isIndeterminate = false
        binding.recordProgress.progress = 0
        binding.guideCard.visibility = if (pendingIsRecording) View.VISIBLE else View.GONE
        binding.savedVoiceInfo.visibility = View.GONE
        binding.deleteVoiceButton.visibility = View.GONE
        binding.sourceInfo.visibility = View.VISIBLE
        binding.recordTimer.text = String.format(Locale.US, "%.1f s / 30 s", pendingDuration)
        if (pendingIsRecording) {
            binding.sourceInfo.text = getString(R.string.source_recording_ready, pendingDuration)
        } else {
            binding.sourceInfo.text = getString(R.string.source_upload_ready, pendingSourceName, pendingDuration)
            binding.recordStatus.setText(R.string.upload_status)
        }
        updateTranscriptWarning()
    }

    private fun updateTranscriptWarning() {
        val text = binding.transcriptInput.text?.toString()?.trim().orEmpty()
        val warning: String? = when {
            text.isEmpty() && (pendingAudio != null || binding.transcriptInput.isEnabled) ->
                getString(R.string.transcript_required_warning)
            pendingAudio != null && pendingIsRecording && text != guide.trim() ->
                getString(R.string.transcript_mismatch_warning)
            else -> null
        }
        if (warning == null) {
            binding.transcriptWarning.visibility = View.GONE
        } else {
            binding.transcriptWarning.text = warning
            binding.transcriptWarning.visibility = View.VISIBLE
        }
    }

    private fun onRecordButton() {
        if (processing) return
        if (saved) { finish(); return }
        if (recording) { stopRecording(); return }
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
        keepRecording = true
        recording = true
        saved = false
        pendingAudio = null
        pendingIsRecording = false
        binding.transcriptInput.setText(guide)
        binding.transcriptInput.setSelection(guide.length)
        binding.transcriptInput.isEnabled = false
        binding.confirmTranscript.isChecked = false
        binding.confirmTranscript.isEnabled = false
        binding.recordButton.setText(R.string.record_stop)
        binding.recordButton.isEnabled = true
        binding.uploadButton.isEnabled = false
        binding.saveButton.isEnabled = false
        binding.cancelButton.visibility = View.VISIBLE
        binding.cancelButton.setText(R.string.record_cancel)
        binding.cancelButton.isEnabled = true
        binding.savedVoiceInfo.visibility = View.GONE
        binding.deleteVoiceButton.visibility = View.GONE
        binding.sourceInfo.visibility = View.GONE
        binding.guideCard.visibility = View.VISIBLE
        binding.recordProgress.isIndeterminate = false
        binding.recordProgress.progress = 0
        binding.recordTimer.setText(R.string.record_timer_idle)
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
                    while (recording && pcm.size() < MAX_RECORD_BYTES) {
                        val n = recorder.read(buf, 0, minOf(buf.size, MAX_RECORD_BYTES - pcm.size()))
                        if (n <= 0) break
                        pcm.write(buf, 0, n)
                        val frames = pcm.size() / 2
                        val seconds = frames / Audio8Engine.SR.toDouble()
                        val pct = (seconds * 100.0 / ReferenceRules.MAX_SECONDS).toInt().coerceIn(0, 100)
                        runOnUiThread {
                            if (recording && !isFinishing) {
                                binding.recordProgress.progress = pct
                                binding.recordTimer.text = String.format(
                                    Locale.US, "%02d:%02d / 00:30", (seconds.toInt()) / 60, (seconds.toInt()) % 60,
                                )
                            }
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
                finishRecording(raw, failure, keep)
            }
        }, "VoiceCloneRecorder").start()
    }

    private fun stopRecording() {
        recording = false
        binding.recordButton.isEnabled = false
        binding.cancelButton.isEnabled = false
        binding.recordStatus.setText(R.string.record_processing)
    }

    private fun finishRecording(raw: FloatArray, failure: Throwable?, keep: Boolean) {
        recording = false
        binding.transcriptInput.isEnabled = true
        binding.confirmTranscript.isEnabled = true
        binding.uploadButton.isEnabled = true
        when {
            failure != null -> {
                resetIdle()
                binding.recordStatus.text = getString(R.string.record_failed, failure.message ?: failure.toString())
            }
            !keep -> {
                resetIdle()
                binding.recordStatus.setText(R.string.record_cancelled)
            }
            else -> {
                val duration = raw.size.toDouble() / Audio8Engine.SR
                val validation = ReferenceRules.validateDuration(duration)
                if (!validation.ok) {
                    resetIdle()
                    binding.recordStatus.text = validation.message
                    return
                }
                pendingAudio = raw
                pendingSampleRate = Audio8Engine.SR
                pendingSourceName = getString(R.string.source_recording)
                pendingIsRecording = true
                pendingDuration = duration
                binding.recordProgress.progress = ((duration / ReferenceRules.MAX_SECONDS) * 100).toInt().coerceIn(0, 100)
                updateUiForPending()
            }
        }
    }

    private fun onCancelButton() {
        if (recording) {
            keepRecording = false
            recording = false
            binding.recordButton.isEnabled = false
            binding.cancelButton.isEnabled = false
            binding.recordStatus.setText(R.string.record_cancelling)
            return
        }
        if (processing) return
        resetIdle()
        binding.recordStatus.setText(R.string.audio_discarded)
    }

    private fun pickAudioFile() {
        if (processing || recording) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("audio/wav", "audio/x-wav", "audio/vnd.wave", "audio/mpeg", "audio/ogg", "audio/opus"),
            )
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_UPLOAD)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_UPLOAD) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        loadUploadedAudio(uri)
    }

    private fun loadUploadedAudio(uri: Uri) {
        processing = true
        binding.recordButton.isEnabled = false
        binding.uploadButton.isEnabled = false
        binding.cancelButton.visibility = View.GONE
        binding.saveButton.isEnabled = false
        binding.recordProgress.isIndeterminate = true
        binding.recordStatus.setText(R.string.upload_processing)
        Thread({
            var decoded: AudioFileDecoder.Decoded? = null
            var failure: Throwable? = null
            try {
                val d = AudioFileDecoder.decode(applicationContext, uri)
                val validation = ReferenceRules.validate(d.samples.size, d.sampleRate)
                if (!validation.ok) throw IllegalArgumentException(validation.message)
                decoded = d
            } catch (t: Throwable) {
                failure = t
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                processing = false
                binding.recordProgress.isIndeterminate = false
                val d = decoded
                if (d == null) {
                    resetIdle()
                    binding.recordStatus.text = getString(R.string.record_failed, failure?.message ?: failure.toString())
                    return@runOnUiThread
                }
                pendingAudio = d.samples
                pendingSampleRate = d.sampleRate
                pendingSourceName = d.sourceName
                pendingIsRecording = false
                pendingDuration = d.durationSeconds
                saved = false
                binding.transcriptInput.setText("")
                binding.confirmTranscript.isChecked = false
                binding.recordProgress.progress = ((d.durationSeconds / ReferenceRules.MAX_SECONDS) * 100).toInt().coerceIn(0, 100)
                updateUiForPending()
            }
        }, "VoiceCloneUpload").start()
    }

    private fun onSaveButton() {
        if (processing) return
        val audio = pendingAudio ?: return
        val transcript = binding.transcriptInput.text?.toString()?.trim().orEmpty()
        if (transcript.isBlank()) {
            binding.transcriptWarning.setText(R.string.transcript_required_warning)
            binding.transcriptWarning.visibility = View.VISIBLE
            binding.transcriptInput.requestFocus()
            return
        }
        if (!binding.confirmTranscript.isChecked) {
            binding.transcriptWarning.setText(R.string.transcript_confirm_warning)
            binding.transcriptWarning.visibility = View.VISIBLE
            return
        }
        if (pendingIsRecording && transcript != guide.trim()) {
            binding.transcriptWarning.setText(R.string.transcript_mismatch_warning)
            binding.transcriptWarning.visibility = View.VISIBLE
        }
        processing = true
        binding.recordButton.isEnabled = false
        binding.uploadButton.isEnabled = false
        binding.cancelButton.isEnabled = false
        binding.saveButton.isEnabled = false
        binding.transcriptInput.isEnabled = false
        binding.confirmTranscript.isEnabled = false
        binding.recordProgress.isIndeterminate = true
        binding.recordStatus.setText(R.string.record_registering)
        val sampleRate = pendingSampleRate
        Thread({
            var result: VoiceProfileRegistrar.Result? = null
            var failure: Throwable? = null
            try {
                result = VoiceProfileRegistrar.register(
                    applicationContext,
                    audio,
                    transcript,
                    Locale.getDefault(),
                    guide,
                    sampleRate,
                )
            } catch (t: Throwable) {
                failure = t
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                processing = false
                binding.recordProgress.isIndeterminate = false
                val r = result
                if (r != null) {
                    saved = true
                    pendingAudio = null
                    binding.confirmTranscript.isChecked = false
                    binding.transcriptInput.isEnabled = false
                    binding.recordProgress.progress = 100
                    binding.recordButton.isEnabled = true
                    binding.recordButton.setText(R.string.done)
                    binding.uploadButton.isEnabled = false
                    binding.cancelButton.visibility = View.GONE
                    binding.saveButton.isEnabled = false
                    binding.savedVoiceInfo.visibility = View.VISIBLE
                    binding.savedVoiceInfo.setText(R.string.voice_saved_info)
                    binding.deleteVoiceButton.visibility = View.VISIBLE
                    binding.sourceInfo.visibility = View.GONE
                    binding.recordTimer.setText(R.string.record_timer_idle)
                    binding.recordStatus.text = getString(R.string.voice_saved_seconds, r.keptSeconds)
                    Toast.makeText(this, R.string.voice_saved_toast, Toast.LENGTH_LONG).show()
                } else {
                    resetIdle()
                    binding.recordStatus.text = getString(R.string.record_failed, failure?.message ?: failure.toString())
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
                resetIdle()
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
        const val REQ_UPLOAD = 42
        const val MAX_RECORD_BYTES = 30 * Audio8Engine.SR * 2
    }
}
