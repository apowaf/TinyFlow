// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/** Hosts the shared floating bubble for a Quick Settings tile tap. */
class TileDictateActivity : ComponentActivity() {
    companion object {
        const val ACTION_DICTATE = "org.tinyflow.DICTATE"
    }

    private var bubble: ShortcutBubble? = null
    private var resumed = false
    private var started = false
    private var finished = false
    private var attachListener: View.OnAttachStateChangeListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The transparent host must not consume touches intended for other windows.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        if (intent?.action != ACTION_DICTATE || DictationHost.busy() ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            finish()
            return
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = cancelAndFinish()
        })
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !Models.pack(this).ready) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        resumed = true
        val decor = window.decorView
        if (decor.isAttachedToWindow) {
            decor.post { maybeStart() }
        } else {
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    view.removeOnAttachStateChangeListener(this)
                    attachListener = null
                    view.post { maybeStart() }
                }
                override fun onViewDetachedFromWindow(view: View) = Unit
            }
            attachListener = listener
            decor.addOnAttachStateChangeListener(listener)
        }
    }

    private fun maybeStart() {
        val decor = window.decorView
        val token = decor.windowToken
        if (!resumed || started || finished || isFinishing || !decor.isAttachedToWindow || token == null) return
        started = true
        val session = ShortcutBubble(this, token, ::onResult, ::cancelAndFinish)
        bubble = session
        session.start()
    }

    private fun onResult(text: String, copyInstead: Boolean): Delivery {
        if (finished || !resumed || text.isBlank() ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked) return Delivery.INVALID
        if (!copySensitiveText(text)) return Delivery.RETRY_COPY
        DictationLibrary.get(this).rememberText(text)
        finished = true
        closeBubble()
        finish()
        return Delivery.DONE
    }

    private fun cancelAndFinish() {
        if (finished) return
        finished = true
        closeBubble()
        finish()
    }

    private fun closeBubble() {
        val session = bubble
        bubble = null
        session?.close()
    }

    override fun onPause() {
        resumed = false
        attachListener?.let { window.decorView.removeOnAttachStateChangeListener(it) }
        attachListener = null
        if (!isFinishing) cancelAndFinish() else closeBubble()
        super.onPause()
    }

    override fun onDestroy() {
        closeBubble()
        super.onDestroy()
    }
}
