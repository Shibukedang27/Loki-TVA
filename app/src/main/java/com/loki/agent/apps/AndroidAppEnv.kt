package com.loki.agent.apps

import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.net.Uri
import android.provider.Settings as SysSettings
import com.loki.agent.agent.Agent
import com.loki.agent.data.Settings
import com.loki.agent.ui.MainActivity
import java.util.Locale

/** The real AppEnv: intents, the accessibility helper and the geocoder. Blocking. */
class AndroidAppEnv(private val ctx: Context) : AppEnv {
    private val s = Settings(ctx)

    override fun enabled(app: AppId) = s.appOn(app)
    override fun installed(app: AppId) = isInstalled(ctx, app)
    override fun automationOn() = LokiAccess.instance != null
    override val amazonTag: String get() = s.amazonTag
    override val foodDefault: AppId get() = AppId.find(s.foodDefault)?.takeIf { it.kind == AppKind.FOOD } ?: AppId.SWIGGY

    override fun open(app: AppId, link: String): Boolean {
        val uri = Uri.parse(link)
        val direct = Intent(Intent.ACTION_VIEW, uri).setPackage(app.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (installed(app)) {
            try { ctx.startActivity(direct); Agent.log(ctx).add("apps", "Opened ${app.label}: ${link.take(120)}"); return true } catch (e: Exception) {}
        }
        // web links still work in the browser when the app is missing or doesn't take the link
        if (link.startsWith("https://")) return try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
        } catch (e: Exception) { false }
        return false
    }

    override fun launch(app: AppId): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return false
        return try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }
    }

    override fun screen(app: AppId): List<String>? = LokiAccess.instance?.screen(app.pkg)
    override fun typeSearch(app: AppId, text: String) = LokiAccess.instance?.typeSearch(app.pkg, text) ?: false
    override fun tap(app: AppId, purpose: TapPurpose, label: String?, rowText: String?): Boolean {
        val probe = label ?: rowText ?: return false
        if (!SafeTap.allowed(purpose, probe)) return false
        return LokiAccess.instance?.tap(app.pkg, purpose, label, rowText) ?: false
    }

    @Suppress("DEPRECATION")
    override fun geocode(place: String): Place? = try {
        if (!Geocoder.isPresent()) null
        else Geocoder(ctx, Locale("en", "IN")).getFromLocationName(place, 1)?.firstOrNull()?.let {
            Place(it.latitude, it.longitude, place, it.getAddressLine(0) ?: "")
        }
    } catch (e: Exception) { null }

    override fun backToLoki() {
        try {
            ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", "chat")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) {}
    }

    override fun sleep(ms: Long) = Thread.sleep(ms)
    override fun now() = System.currentTimeMillis()
    override fun cardShown(card: ConfirmCard) {
        LokiAccess.watch(card)
        Agent.log(ctx).add("apps", "Prepared in ${card.app.label}: ${card.title}. Waiting for you to tap ${card.action}.")
    }

    companion object {
        fun isInstalled(ctx: Context, app: AppId) = try { ctx.packageManager.getPackageInfo(app.pkg, 0); true } catch (e: Exception) { false }
        fun helperOn() = LokiAccess.instance != null
        fun openAccessibilitySettings(ctx: Context) {
            ctx.startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
