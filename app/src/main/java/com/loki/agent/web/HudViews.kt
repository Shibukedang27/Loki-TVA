package com.loki.agent.web

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.loki.agent.R

/** The HUD look for the two plain-View screens (browser and the job runner). */
object HudViews {
    const val BLACK = 0xFF000000.toInt()
    const val FG = 0xFFEDEDED.toInt()
    const val MUTED = 0xFF9C9C9C.toInt()
    const val LINE = 0xFF2B2B2B.toInt()
    const val RED_TEXT = 0xFFFF4D55.toInt()

    private fun dp(ctx: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()
    private fun mono(ctx: Context) = try { ResourcesCompat.getFont(ctx, R.font.share_tech_mono) } catch (e: Exception) { null }

    private fun box(ctx: Context, stroke: Int) = GradientDrawable().apply {
        setColor(BLACK); setStroke(dp(ctx, 1), stroke); cornerRadius = dp(ctx, 2).toFloat()
    }

    fun button(b: Button): Button = b.apply {
        isAllCaps = true
        typeface = mono(context)
        setTextColor(FG)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        letterSpacing = 0.1f
        background = box(context, FG)
        stateListAnimator = null
        minHeight = dp(context, 38); minimumHeight = dp(context, 38)
        setPadding(dp(context, 12), 0, dp(context, 12), 0)
        layoutParams = android.widget.LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(context, 4), dp(context, 6), dp(context, 4), dp(context, 6)) }
    }

    fun input(e: EditText): EditText = e.apply {
        typeface = mono(context)
        setTextColor(Color.WHITE)
        setHintTextColor(MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        background = box(context, MUTED)
        setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
    }

    fun status(t: TextView): TextView = t.apply {
        typeface = mono(context)
        setTextColor(RED_TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        letterSpacing = 0.08f
        setBackgroundColor(BLACK)
    }
}
