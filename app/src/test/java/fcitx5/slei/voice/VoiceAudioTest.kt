/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceAudioTest {

    @Test
    fun writesAStandardWavHeader() {
        val wav = VoiceAudio.wav(byteArrayOf(1, 2, 3, 4))
        val buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48, wav.size)
        assertEquals("RIFF", wav.decodeToString(0, 4))
        assertEquals(40, buffer.getInt(4))
        assertEquals("WAVEfmt ", wav.decodeToString(8, 16))
        assertEquals(1, buffer.getShort(20).toInt())
        assertEquals(1, buffer.getShort(22).toInt())
        assertEquals(16_000, buffer.getInt(24))
        assertEquals(32_000, buffer.getInt(28))
        assertEquals(16, buffer.getShort(34).toInt())
        assertEquals("data", wav.decodeToString(36, 40))
        assertEquals(4, buffer.getInt(40))
        assertEquals(listOf<Byte>(1, 2, 3, 4), wav.drop(44))
    }

    @Test
    fun dropsAnIncompleteLastSample() {
        assertEquals(46, VoiceAudio.wav(byteArrayOf(1, 2, 3)).size)
    }

    @Test
    fun rejectsRecordingsNotWorthSending() {
        assertEquals(VoiceError.TooShort, VoiceAudio.problem(ByteArray(0)))
        assertEquals(VoiceError.TooShort, VoiceAudio.problem(loud(ms = 300)))
        assertEquals(VoiceError.NoSound, VoiceAudio.problem(VoiceAudio.silence(1000)))
        assertNull(VoiceAudio.problem(loud(ms = 500)))
    }

    /** Constant negative samples, so this also covers sign handling. */
    private fun loud(ms: Int): ByteArray {
        val pcm = VoiceAudio.silence(ms)
        for (i in pcm.indices step 2) {
            pcm[i] = 0x00
            pcm[i + 1] = 0xF0.toByte()
        }
        return pcm
    }
}
