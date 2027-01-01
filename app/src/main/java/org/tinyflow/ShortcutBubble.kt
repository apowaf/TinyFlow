// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager

/** One hands-free recording, attached to the caller's own window. */
internal class ShortcutBubble(
    context: Context,
    token: IBinder,
    private val onResult: (String, Boolean) -> Delivery,
    private val onCancel: () -> Unit,
    private val draft: ((String) -> Unit)? = null
) : AutoCloseable {
    private val library = DictationLibrary.get(context)
    private val engine = DictationEngine(context)
    private val sounds = InteractionSounds(context)
    private val main = Handler(Looper.getMainLooper())
    private val typing = draft?.let { DraftPreview(main, it) }
    private var ownsHost = false
    private var closed = false
    private var copyInstead = false
    private val timer = object : ShortcutTimer {
        override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
            val task = Runnable(action)
            main.postDelayed(task, delayMs)
            return { main.removeCallbacks(task) }
        }
    }
    private val bubble: FloatingBubble = FloatingBubble(context, start = ::record, finish = ::finish,
        hostToken = token, switchLanguage = { if (engine.switchLanguage()) Models.selected(context) else null },
        cancel = ::cancel)
    private val session = ShortcutSession(
        limit = RecordingLimit.selected(context),
        timer = timer,
        onProcessing = { typing?.stop(); bubble.processing() },
        onStopCapture = engine::finish,
        onOfferRecovery = { message, label ->
            draft?.invoke("")
            bubble.recovery(message, label)
        },
        onDeliver = ::deliver,
        onCancel = ::cancel,
        onAcceptSound = { sounds.play(Cue.ACCEPT) }
    )

    fun start() {
        if (closed || ownsHost) return
        // Publishing an active host hides the persistent bubble. Never do that to a live session.
        if (DictationHost.busy()) return cancel()
        ownsHost = DictationHost.active.compareAndSet(false, true)
        if (!ownsHost) return cancel()
        try {
            bubble.prepare()
            bubble.show()
        } catch (_: WindowManager.BadTokenException) {
            return cancel()
        }
        record()
    }

    private fun record() {
        if (closed) return
        library.clearRecent()
        bubble.listening(true)
        sounds.play(Cue.START)
        session.begin()
        val caption = bubble.captionListener()
        val preview = typing?.listener(caption) ?: caption
        engine.dictateRecoverable(bubble::level, session::onResult, { cancel() },
            preview, session::onOverload)
    }

    private fun deliver(text: String) {
        if (closed) return
        when (val outcome = onResult(text, copyInstead)) {
            Delivery.DONE -> close()
            Delivery.INVALID -> cancel()
            Delivery.OFFER_COPY, Delivery.RETRY_COPY -> {
                if (closed) return
                copyInstead = true
                session.offerCopy(text,
                    if (outcome == Delivery.OFFER_COPY) "Copy instead?" else "Retry copy?",
                    "Copy transcript to clipboard")
            }
        }
    }

    private fun finish() = session.finish()

    private fun cancel() {
        if (closed) return
        draft?.invoke("")
        sounds.play(Cue.CANCEL)
        close()
        onCancel()
    }

    override fun close() {
        if (closed) return
        closed = true
        session.close()
        main.removeCallbacksAndMessages(null)
        engine.close()
        bubble.detach()
        sounds.close()
        if (ownsHost) DictationHost.active.value = false
    }
}
