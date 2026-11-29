package com.loki.agent.comms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telephony.TelephonyManager
import com.loki.agent.agent.Agent
import com.loki.agent.core.PhoneNumbers
import kotlinx.coroutines.launch

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        // long texts arrive in parts; join them per sender
        val bySender = msgs.groupBy { it.originatingAddress ?: "" }
            .mapValues { (_, parts) -> parts.joinToString("") { it.messageBody ?: "" } }
        val app = context.applicationContext
        // Not using goAsync here: a model reply can take longer than the broadcast time limit.
        // The foreground service keeps the process alive while this runs.
        Agent.scope.launch {
            bySender.forEach { (from, body) ->
                if (from.isNotBlank()) try { Agent.onSms(app, from, body) } catch (e: Exception) {
                    Agent.log(app).add("error", "SMS handling failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }
}

/**
 * Backup path for owner calls: some Android versions don't send calls from saved
 * contacts through CallScreeningService, but the phone-state broadcast still fires.
 */
class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_RINGING) return
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: return
        val app = context.applicationContext
        if (!PhoneNumbers.same(number, Agent.settings(app).ownerNumber)) return
        val pending = goAsync()
        Agent.scope.launch {
            try { Agent.onOwnerCall(app, "ring") } finally { pending.finish() }
        }
    }
}

class CallScreener : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val allow = CallResponse.Builder().build()
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) {
            respondToCall(details, allow); return
        }
        val number = details.handle?.schemeSpecificPart
        val app = applicationContext
        val s = Agent.settings(app)
        if (number.isNullOrBlank()) {
            respondToCall(details, allow); return
        }
        val isOwner = PhoneNumbers.same(number, s.ownerNumber)
        val reject = if (isOwner) s.rejectOwnerCalls else s.rejectOtherCalls
        val response = if (reject) {
            CallResponse.Builder().setDisallowCall(true).setRejectCall(true)
                .setSkipCallLog(false).setSkipNotification(false).build()
        } else allow
        respondToCall(details, response)
        Agent.scope.launch {
            if (isOwner) Agent.onOwnerCall(app, "screening") else Agent.onOtherCall(app, number, reject)
        }
    }
}
