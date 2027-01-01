// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

/**
 * Accessibility input connections cannot compose or batch edits. Ask the editor to select
 * only the changed suffix and wait for the exact selection acknowledgement before replacing it.
 * Never read editor text or issue blind backspaces. Coalesce updates while an edit is pending.
 */
internal class BubbleDraft(val target: Target, private val anchor: Int) {
    sealed interface Action {
        data class Select(val start: Int, val end: Int) : Action
        data class Write(val value: String) : Action
        data object Wait : Action
        data object Idle : Action
        data object Lost : Action
    }

    private var written = ""
    private var wanted = ""
    private var keep = 0
    private var pending: Action? = null
    private var lost = false
    private val cursor get() = anchor + written.length

    fun request(text: String): Action {
        wanted = text
        return advance()
    }

    fun selection(start: Int, end: Int, composing: Boolean): Action {
        if (lost || composing) return invalidate()
        val edit = pending
        if (edit is Action.Select && start == edit.start && end == edit.end) {
            // Finish the acknowledged selection even if a newer revision arrived mid-edit.
            return write()
        }
        if (start != cursor || end != cursor) return invalidate()
        if (edit is Action.Select) return Action.Wait
        pending = null
        return advance()
    }

    private fun invalidate(): Action {
        lost = true
        return Action.Lost
    }

    private fun advance(): Action {
        if (lost) return Action.Lost
        if (pending != null) return Action.Wait
        if (written == wanted) return Action.Idle
        keep = written.commonPrefixWith(wanted).length
        // Select entire changed words, including attached combining marks.
        if (keep < written.length) {
            while (keep > 0 && !written[keep - 1].isWhitespace()) keep--
            return Action.Select(anchor + keep, cursor).also { pending = it }
        }
        return write()
    }

    private fun write(): Action {
        // If cancellation or a larger revision arrived while selecting, remove the
        // selected suffix first. The next acknowledgement will reconcile the prefix.
        val value = if (wanted.startsWith(written.take(keep))) wanted.drop(keep) else ""
        written = written.take(keep) + value
        return Action.Write(value).also { pending = it }
    }
}
