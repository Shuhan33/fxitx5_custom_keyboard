/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.learning

/**
 * Decides when learned words are written to storage after the keyboard hides.
 *
 * The engine only saves by itself about every 30 minutes, so a process killed in between loses what
 * it learned. Saving rewrites the whole history, hence the minimum interval. Times are in
 * milliseconds from one monotonic clock. Not thread-safe: use from the main thread.
 */
class LearnedDataSavePolicy(
    private val settleDelayMs: Long = 2_000L,
    private val minIntervalMs: Long = 60_000L,
) {
    private var dirty = false
    private var lastSavedAt: Long? = null

    /** Something was typed or forgotten that the engine may have to persist. */
    fun markChanged() {
        dirty = true
    }

    /** Delay before the next save, or null when there is nothing to save. */
    fun delayFrom(now: Long): Long? {
        if (!dirty) return null
        val earliest = lastSavedAt?.plus(minIntervalMs) ?: return settleDelayMs
        return maxOf(settleDelayMs, earliest - now)
    }

    fun markSaved(now: Long) {
        dirty = false
        lastSavedAt = now
    }
}
