/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** 16 kHz mono 16-bit PCM helpers. */
object VoiceAudio {
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_SECOND = SAMPLE_RATE * 2

    /**
     * Longest recording. 60 s of WAV is about 2.6 MB in Base64, well under MiMo's 10 MB limit.
     */
    const val MAX_RECORDING_MS = 60_000L
    private const val MIN_RECORDING_MS = 400L

    /** Below this peak the microphone delivered nothing, e.g. because another app holds it. */
    private const val SILENT_PEAK = 24

    private const val HEADER_SIZE = 44

    fun wav(pcm: ByteArray): ByteArray {
        val dataSize = pcm.size and 1.inv()
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".encodeToByteArray())
            putInt(HEADER_SIZE - 8 + dataSize)
            put("WAVEfmt ".encodeToByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(1) // mono
            putInt(SAMPLE_RATE)
            putInt(BYTES_PER_SECOND)
            putShort(2) // block align
            putShort(16) // bits per sample
            put("data".encodeToByteArray())
            putInt(dataSize)
        }
        return header.array() + pcm.copyOf(dataSize)
    }

    fun silence(durationMs: Int): ByteArray =
        ByteArray((BYTES_PER_SECOND.toLong() * durationMs / 1000).toInt() and 1.inv())

    /** Why [pcm] is not worth sending, or null when it is. */
    fun problem(pcm: ByteArray): VoiceError? = when {
        pcm.size < BYTES_PER_SECOND * MIN_RECORDING_MS / 1000 -> VoiceError.TooShort
        peak(pcm) < SILENT_PEAK -> VoiceError.NoSound
        else -> null
    }

    private fun peak(pcm: ByteArray): Int {
        var peak = 0
        for (i in 0 until pcm.size - 1 step 2) {
            val sample = (pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xff)
            peak = maxOf(peak, abs(sample))
        }
        return peak
    }
}
