package com.loki.agent.comms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.SmsManager

object Sms {
    /** Reason for the last failed send, shown in the action log. */
    @Volatile var lastError: String = ""
    fun canSend(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** Sends a text (split into parts if long). Returns false if it couldn't be handed to the radio. */
    fun send(ctx: Context, to: String, text: String): Boolean {
        if (!canSend(ctx)) { lastError = "no SMS permission"; return false }
        if (to.isBlank()) { lastError = "no number"; return false }
        return try {
            val sm: SmsManager = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            // 70 chars always fits in one SMS, even with emoji/Telugu (UCS-2)
            if (text.length <= 70) sm.sendTextMessage(to, null, text, null, null)
            else {
                val parts = sm.divideMessage(text)
                if (parts.size == 1) sm.sendTextMessage(to, null, text, null, null)
                else sm.sendMultipartTextMessage(to, null, parts, null, null)
            }
            true
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message ?: ""}".trim()
            false
        }
    }
}

/**
 * Rings a number and hangs up after a few seconds. Without root an app can't
 * play audio into a SIM call, so the ring is just a nudge to read the SMS.
 */
object Caller {
    private val main = Handler(Looper.getMainLooper())

    @SuppressLint("MissingPermission")
    fun ring(ctx: Context, number: String, seconds: Int): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return false
        val tm = ctx.getSystemService(TelecomManager::class.java) ?: return false
        return try {
            tm.placeCall(Uri.fromParts("tel", number, null), Bundle())
            main.postDelayed({ hangUp(ctx) }, seconds.coerceIn(10, 90) * 1000L)
            true
        } catch (e: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun hangUp(ctx: Context) {
        if (ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return
        try {
            @Suppress("DEPRECATION")
            ctx.getSystemService(TelecomManager::class.java)?.endCall()
        } catch (e: Exception) {
            // nothing to do, the network will time the call out
        }
    }
}
