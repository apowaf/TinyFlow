// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.view.inputmethod.EditorInfo
import org.junit.Assert.*
import org.junit.Test

class HistoryTest {
    private val first = HistoryEntry("Hello", 1234)
    private val saved = History(enabled = true).add(first)

    @Test fun disabledByDefaultAndDisablingRemovesEntries() {
        assertTrue(History().add(first).entries.isEmpty())
        assertTrue(saved.copy(enabled = false).prune(first.time).entries.isEmpty())
    }

    @Test fun blankTextIsNotStored() {
        assertEquals(saved, saved.add(HistoryEntry("  ", 1235)))
    }

    @Test fun tenNewestAreKeptInReverseOrder() {
        val history = (1..25).fold(saved) { h, i -> h.add(HistoryEntry("result $i", first.time + i)) }
        assertEquals((25 downTo 16).map { "result $it" }, history.entries.map { it.text })
    }

    @Test fun identicalDictationsCanBeDeletedSeparately() {
        val newer = HistoryEntry(first.text, first.time)
        val entries = saved.add(newer).entries
        assertEquals(listOf(first), entries - newer)
    }

    @Test fun expirationAppliesAtTheBoundaryAndAfterRestart() {
        for (retention in Retention.entries) {
            val history = saved.copy(retention = retention)
            val deadline = first.time + retention.millis
            assertEquals(history, history.prune(deadline - 1))
            val restored = history.copy(entries = History.decode(history.encode()))
            assertEquals(history, restored)
            assertTrue(restored.prune(deadline).entries.isEmpty())
        }
    }

    @Test fun shorterRetentionPurgesOldEntries() {
        val now = first.time + Retention.HOUR.millis
        val recent = HistoryEntry("second", now)
        val history = saved.add(recent).copy(retention = Retention.HOUR).prune(now)
        assertEquals(listOf(recent), history.entries)
    }

    @Test fun privateEditorsCannotOptIntoRetention() {
        assertFalse(allowsHistory(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_SEND))
        assertTrue(allowsHistory(EditorInfo.IME_ACTION_SEND))
    }
}
