/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTextTest {

    @Test
    fun removesOneTrailingFullStop() {
        mapOf(
            "今天天气不错。" to "今天天气不错",
            "今天天气不错。 \n" to "今天天气不错",
            "See you tomorrow." to "See you tomorrow",
            "好的．" to "好的",
            "先吃饭。再开会。" to "先吃饭。再开会",
            "。" to "",
        ).forEach { (text, expected) -> assertEquals(expected, VoiceText.dropTrailingFullStop(text)) }
    }

    @Test
    fun keepsEverythingElse() {
        listOf(
            "", "好的", "真的吗？", "太好了！", "等等……", "wait...", "嗯。。。",
            "3.14", "他说：“好。”", "第一，",
        ).forEach { assertEquals(it, VoiceText.dropTrailingFullStop(it)) }
    }
}
