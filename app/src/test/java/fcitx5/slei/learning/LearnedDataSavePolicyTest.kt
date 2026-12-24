/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.learning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LearnedDataSavePolicyTest {
    private val policy = LearnedDataSavePolicy(settleDelayMs = 2, minIntervalMs = 60)

    @Test
    fun nothingToSaveWithoutChanges() {
        assertNull(policy.delayFrom(0))
        policy.markChanged()
        policy.markSaved(10)
        assertNull(policy.delayFrom(1_000))
    }

    @Test
    fun firstSaveOnlyWaitsForTheKeyboardToSettle() {
        policy.markChanged()
        assertEquals(2L, policy.delayFrom(5))
    }

    @Test
    fun laterSavesRespectTheMinimumInterval() {
        policy.markSaved(100)
        policy.markChanged()
        assertEquals(50L, policy.delayFrom(110))
        assertEquals(2L, policy.delayFrom(159))
        assertEquals(2L, policy.delayFrom(500))
    }
}
