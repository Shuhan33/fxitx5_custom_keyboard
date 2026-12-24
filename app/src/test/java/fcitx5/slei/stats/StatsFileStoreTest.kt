/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StatsFileStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var store: StatsFileStore
    private val decode: (String) -> Int = { it.toInt() }

    @Before
    fun setUp() {
        file = File(folder.root, "slei/stats.json")
        store = StatsFileStore(file)
    }

    @Test
    fun missingFileLoadsNothing() {
        assertNull(store.load(decode))
    }

    @Test
    fun writeKeepsThePreviousVersion() {
        store.write("1")
        store.write("2")
        assertEquals(2, store.load(decode))
        assertEquals("1", store.backup.readText())
    }

    @Test
    fun damagedFileFallsBackAndIsPreserved() {
        store.write("1")
        store.write("2")
        file.writeText("2{")
        assertEquals(1, store.load(decode))
        assertEquals("2{", store.corrupt.readText())
        // The next write must not push the damaged content over the good backup.
        store.write("3")
        assertEquals("1", store.backup.readText())
        assertEquals(3, store.load(decode))
    }

    @Test
    fun interruptedWriteFallsBackToBackup() {
        store.write("1")
        store.write("2")
        assertTrue(file.delete())
        assertEquals(1, store.load(decode))
    }

    @Test
    fun bothCopiesDamagedLoadsNothingButKeepsTheFile() {
        store.write("1")
        store.write("2")
        file.writeText("x")
        store.backup.writeText("y")
        assertNull(store.load(decode))
        assertEquals("x", store.corrupt.readText())
    }

    @Test
    fun deletingOldCopiesKeepsTheCurrentFile() {
        store.write("1")
        store.write("2")
        store.corrupt.writeText("z")
        store.deleteOldCopies()
        assertFalse(store.backup.exists())
        assertFalse(store.corrupt.exists())
        assertEquals(2, store.load(decode))
    }
}
