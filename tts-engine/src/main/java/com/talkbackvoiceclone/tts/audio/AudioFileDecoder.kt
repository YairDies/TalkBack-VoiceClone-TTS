// SPDX-License-Identifier: Apache-2.0
package com.talkbackvoiceclone.tts.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes a user-selected WAV, MP3 or OGG/Opus reference to mono float PCM at its native
 * sample rate. WAV is parsed directly (PCM 8/16/24/32-bit and IEEE float, any channel
 * count, including 24-bit stereo files); MP3/OGG go through MediaExtractor + MediaCodec.
 */
object AudioFileDecoder {
    data class Decoded(
        val samples: FloatArray,
        val sampleRate: Int,
        val sourceName: String,
        val container: String,
    ) {
        val durationSeconds: Double get() = samples.size.toDouble() / sampleRate
    }

    class InvalidAudioException(message: String) : IllegalArgumentException(message)

    private val allowedExtensions = setOf("wav", "mp3", "ogg", "oga", "opus")
    private const val MAX_DECODE_SECONDS = 32.0

    fun decode(context: Context, uri: Uri): Decoded {
        val name = displayName(context, uri) ?: uri.lastPathSegment ?: "audio"
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in allowedExtensions) {
            throw InvalidAudioException("Formato no admitido (." + ext + "). Usa un archivo WAV, MP3 u OGG.")
        }
        return when (ext) {
            "wav" -> decodeWav(uriToFile(context, uri)?.readBytes() ?: readBytes(context, uri), name)
            else -> decodeWithMediaCodec(context, uri, name, ext)
        }
    }

    /** File path variant used by instrumentation tests and local verification. */
    fun decodeFile(file: File, sourceName: String = file.name): Decoded {
        val ext = sourceName.substringAfterLast('.', "").lowercase()
        if (ext !in allowedExtensions) {
            throw InvalidAudioException("Formato no admitido (." + ext + "). Usa un archivo WAV, MP3 u OGG.")
        }
        return if (ext == "wav") {
            decodeWav(file.readBytes(), sourceName)
        } else {
            decodeMediaExtractorPath(file.absolutePath, sourceName, ext)
        }
    }

    private fun displayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun uriToFile(context: Context, uri: Uri): File? {
        return if (uri.scheme == "file") uri.path?.let(::File) else null
    }

    private fun readBytes(context: Context, uri: Uri): ByteArray {
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw InvalidAudioException("No se pudo abrir el archivo seleccionado.")
    }

    // ---------------- WAV parser ----------------

    private fun decodeWav(bytes: ByteArray, name: String): Decoded {
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw InvalidAudioException("El archivo no es un WAV válido.")
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = -1
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var blockAlign = 0
        var dataOffset = -1
        var dataSize = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt " && size >= 16 && body + 16 <= bytes.size) {
                audioFormat = bb.getShort(body).toInt() and 0xFFFF
                channels = bb.getShort(body + 2).toInt() and 0xFFFF
                sampleRate = bb.getInt(body + 4)
                blockAlign = bb.getShort(body + 12).toInt() and 0xFFFF
                bits = bb.getShort(body + 14).toInt() and 0xFFFF
            } else if (id == "data") {
                dataOffset = body
                dataSize = size.coerceAtMost(bytes.size - body)
                break
            }
            pos = body + size + (size and 1)
        }
        if (dataOffset < 0 || channels <= 0 || sampleRate <= 0 || bits <= 0) {
            throw InvalidAudioException("El WAV no tiene un bloque fmt/data válido.")
        }
        if (audioFormat != 1 && audioFormat != 3 && audioFormat != 0xFFFE) {
            throw InvalidAudioException("Solo se admiten WAV PCM o float (formato " + audioFormat + ").")
        }
        if (audioFormat == 3 && bits != 32) throw InvalidAudioException("WAV float no soportado (" + bits + " bits).")
        if (blockAlign <= 0) blockAlign = channels * (bits / 8)
        val bytesPerSample = bits / 8
        if (bytesPerSample <= 0 || blockAlign < channels * bytesPerSample) {
            throw InvalidAudioException("Formato WAV no soportado (" + bits + " bits, " + channels + " canales).")
        }
        val frames = dataSize / blockAlign
        val duration = frames.toDouble() / sampleRate
        if (duration > MAX_DECODE_SECONDS) {
            throw InvalidAudioException("El audio dura " + "%.1f".format(duration) + " s; el máximo es 30 s.")
        }
        val out = FloatArray(frames)
        var offset = dataOffset
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                val p = offset + c * bytesPerSample
                val v: Float = when {
                    audioFormat == 3 -> Float.fromBits(
                        (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                            ((bytes[p + 2].toInt() and 0xFF) shl 16) or ((bytes[p + 3].toInt() and 0xFF) shl 24),
                    )
                    bits == 8 -> ((bytes[p].toInt() and 0xFF) - 128) / 128f
                    bits == 16 -> bb.getShort(p) / 32768f
                    bits == 24 -> {
                        val raw = (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                            ((bytes[p + 2].toInt() and 0xFF) shl 16)
                        val signed = if (raw and 0x800000 != 0) raw or 0xFF000000.toInt() else raw
                        signed / 8388608f
                    }
                    bits == 32 -> bb.getInt(p) / 2147483648f
                    else -> throw InvalidAudioException("WAV de " + bits + " bits no soportado.")
                }
                sum += v
            }
            out[f] = sum / channels
            offset += blockAlign
        }
        return Decoded(out, sampleRate, name, "wav")
    }

    // ---------------- MP3 / OGG via MediaCodec ----------------

    private fun decodeWithMediaCodec(context: Context, uri: Uri, name: String, ext: String): Decoded {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            return decodeExtractor(extractor, name, ext)
        } catch (t: InvalidAudioException) {
            throw t
        } catch (t: Throwable) {
            throw InvalidAudioException("No se pudo decodificar el audio (" + ext + "): " + (t.message ?: t.javaClass.simpleName))
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeMediaExtractorPath(path: String, sourceName: String, ext: String): Decoded {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            return decodeExtractor(extractor, sourceName, ext)
        } catch (t: InvalidAudioException) {
            throw t
        } catch (t: Throwable) {
            throw InvalidAudioException("No se pudo decodificar el audio (" + ext + "): " + (t.message ?: t.javaClass.simpleName))
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeExtractor(extractor: MediaExtractor, name: String, ext: String): Decoded {
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                track = i
                format = f
                break
            }
        }
        if (track < 0 || format == null) throw InvalidAudioException("El archivo no contiene una pista de audio.")
        val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
        val allowed = setOf("audio/mpeg", "audio/ogg", "audio/opus", "audio/vorbis")
        if (mime !in allowed) {
            throw InvalidAudioException("Códec no admitido (" + mime + "). Usa MP3 u OGG/Opus.")
        }
        extractor.selectTrack(track)
        val inputSampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
        val inputChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
        if (inputSampleRate <= 0) throw InvalidAudioException("El audio no declara frecuencia de muestreo.")
        val codec = MediaCodec.createDecoderByType(mime)
        val out = ArrayList<Float>()
        var outputRate = inputSampleRate
        var outputChannels = inputChannels.coerceAtLeast(1)
        var pcmEncoding = 2
        val info = MediaCodec.BufferInfo()
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var inputDone = false
            var outputDone = false
            var maxSamples = (MAX_DECODE_SECONDS * outputRate).toInt()
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inputBuffer = codec.getInputBuffer(inIdx)
                        val size = if (inputBuffer != null) extractor.readSampleData(inputBuffer, 0) else -1
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = codec.outputFormat
                    outputRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    outputChannels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                    maxSamples = (MAX_DECODE_SECONDS * outputRate).toInt()
                } else if (outIdx >= 0) {
                    val buffer = codec.getOutputBuffer(outIdx)
                    if (buffer != null && info.size > 0) {
                        val position = buffer.position()
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val chunk = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
                        when (pcmEncoding) {
                            4 -> {
                                val floats = chunk.asFloatBuffer()
                                var i = 0
                                while (i + outputChannels <= floats.limit()) {
                                    var sum = 0f
                                    for (c in 0 until outputChannels) sum += floats.get(i + c)
                                    out.add(sum / outputChannels)
                                    i += outputChannels
                                }
                            }
                            3 -> {
                                while (chunk.remaining() >= outputChannels) {
                                    var sum = 0f
                                    for (c in 0 until outputChannels) sum += ((chunk.get().toInt() and 0xFF) - 128) / 128f
                                    out.add(sum / outputChannels)
                                }
                            }
                            else -> {
                                while (chunk.remaining() >= 2 * outputChannels) {
                                    var sum = 0f
                                    for (c in 0 until outputChannels) sum += chunk.short / 32768f
                                    out.add(sum / outputChannels)
                                }
                            }
                        }
                        buffer.position(position)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (out.size > maxSamples) {
                        throw InvalidAudioException("El audio dura más de 30 s; el máximo permitido es 30 s.")
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
        if (out.isEmpty()) throw InvalidAudioException("No se pudo extraer audio del archivo.")
        val samples = FloatArray(out.size) { out[it] }
        return Decoded(samples, outputRate, name, ext)
    }
}
