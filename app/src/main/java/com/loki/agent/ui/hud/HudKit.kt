package com.loki.agent.ui.hud

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

// ---------- haptics ----------

/** Small, short buzzes. Tick for taps and toggles, confirm when something worked, reject on errors. */
class Haptics(private val view: View) {
    fun tick() { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    fun confirm() {
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
    }
    fun reject() {
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)
    }
}

@Composable
fun rememberHaptics(): Haptics { val v = LocalView.current; return remember(v) { Haptics(v) } }

// ---------- surface details ----------

/** Faint horizontal scanlines over everything, like an old monitor. Drawn once per size. */
fun Modifier.scanlines(): Modifier = drawWithCache {
    val step = 3.dp.toPx()
    val c = Color.White.copy(alpha = 0.035f)
    onDrawWithContent {
        drawContent()
        var y = 0f
        while (y < size.height) { drawLine(c, Offset(0f, y), Offset(size.width, y), 1f); y += step }
    }
}

/** Thin border plus two thick corner brackets (top-left, bottom-right). */
fun Modifier.brackets(color: Color = Hud.Fg, border: Color = Color(0xFF1F1F1F)): Modifier = drawWithCache {
    val len = 12.dp.toPx(); val w = 2.dp.toPx(); val h = w / 2
    onDrawWithContent {
        drawRect(border, style = Stroke(1f))
        drawLine(color, Offset(h, h), Offset(len, h), w); drawLine(color, Offset(h, h), Offset(h, len), w)
        val r = size.width - h; val b = size.height - h
        drawLine(color, Offset(r, b), Offset(size.width - len, b), w); drawLine(color, Offset(r, b), Offset(r, size.height - len), w)
        drawContent()
    }
}

// ---------- text ----------

@Composable
fun HudLabel(text: String, modifier: Modifier = Modifier, color: Color = Hud.Muted, size: TextUnit = 11.sp, align: TextAlign? = null) =
    Text(text.uppercase(), modifier, style = Hud.label.copy(color = color, fontSize = size), textAlign = align)

@Composable
fun DotText(text: String, size: TextUnit, modifier: Modifier = Modifier, color: Color = Hud.Fg) =
    Text(text, modifier, style = Hud.dot.copy(fontSize = size, color = color, lineHeight = size))

/** Screen title: small mono line, then the dotted title. */
@Composable
fun HudHeader(label: String, title: String? = null, right: String? = null, rightRed: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudLabel(label, Modifier.weight(1f))
            if (right != null) HudLabel(right, color = if (rightRed) Hud.RedText else Hud.Muted)
        }
        if (title != null) DotText(title.uppercase(), if (title.length > 9) 30.sp else 40.sp, Modifier.padding(top = 6.dp))
    }
}

/** Shows the text a few letters at a time the first time it appears. */
@Composable
fun TypeText(text: String, modifier: Modifier = Modifier, animate: Boolean = true, style: androidx.compose.ui.text.TextStyle = Hud.body, color: Color = Hud.White) {
    var shown by remember(text) { mutableIntStateOf(if (animate) 0 else text.length) }
    LaunchedEffect(text) {
        while (shown < text.length) { delay(12); shown = (shown + 3).coerceAtMost(text.length) }
    }
    Text(text.take(shown), modifier, style = style.copy(color = color))
}

@Composable
fun BlinkCursor(color: Color = Hud.Muted) {
    val t = rememberInfiniteTransition(label = "cursor")
    val a by t.animateFloat(1f, 0f, infiniteRepeatable(tween(550, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    Text("_", Modifier.alpha(a), style = Hud.mono.copy(color = color))
}

// ---------- containers ----------

@Composable
fun HudFrame(
    modifier: Modifier = Modifier,
    red: Boolean = false,
    onClick: (() -> Unit)? = null,
    pad: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hx = rememberHaptics()
    var m = modifier.background(Color(0xFF050505)).brackets(if (red) Hud.Red else Hud.Fg)
    if (onClick != null) m = m.clickable(role = Role.Button) { hx.tick(); onClick() }
    Column(m.padding(pad), content = content)
}

/** Same call shape as Material's Card so old screens switch over easily. */
@Composable
fun HudCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) =
    HudFrame(modifier, onClick = onClick, pad = 0.dp, content = content)

/** Scrolling page with the usual padding. */
@Composable
fun HudPage(modifier: Modifier, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val st = rememberScrollState()
    var m = modifier.fillMaxSize()
    if (scroll) m = m.verticalScroll(st)
    Column(m.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

// ---------- controls ----------

enum class HudKind { Red, White, Outline, Ghost }

@Composable
fun HudButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: HudKind = HudKind.Red,
    content: @Composable RowScope.() -> Unit,
) {
    val hx = rememberHaptics()
    val (bg, fg, border) = when (kind) {
        HudKind.Red -> Triple(Hud.Red, Hud.White, Hud.Red)
        HudKind.White -> Triple(Hud.Fg, Hud.Black, Hud.Fg)
        HudKind.Outline -> Triple(Color.Transparent, Hud.Fg, Hud.Fg)
        HudKind.Ghost -> Triple(Color.Transparent, Hud.Fg, Color.Transparent)
    }
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .defaultMinSize(minHeight = 40.dp)
            .background(bg)
            .border(1.dp, border)
            .clickable(enabled = enabled, role = Role.Button) { hx.tick(); onClick() }
            .padding(horizontal = if (kind == HudKind.Ghost) 8.dp else 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides fg, LocalTextStyle provides Hud.mono.copy(color = fg, letterSpacing = 1.3.sp)) { content() }
    }
}

@Composable
fun HudOutlineButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    HudButton(onClick, modifier, enabled, HudKind.Outline, content)

@Composable
fun HudTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    HudButton(onClick, modifier, enabled, HudKind.Ghost, content)

/** Short-hand: a button with a caps label. */
@Composable
fun HudBtn(text: String, modifier: Modifier = Modifier, kind: HudKind = HudKind.Outline, enabled: Boolean = true, onClick: () -> Unit) =
    HudButton(onClick, modifier, enabled, kind) { Text(text.uppercase(), maxLines = 1) }

@Composable
fun HudChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier) {
    val hx = rememberHaptics()
    val fg = if (selected) Hud.Black else Hud.Fg
    Box(
        modifier.height(32.dp)
            .background(if (selected) Hud.Fg else Color.Transparent)
            .border(1.dp, if (selected) Hud.Fg else Hud.Line)
            .clickable(role = Role.Tab) { hx.tick(); onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { CompositionLocalProvider(LocalContentColor provides fg, LocalTextStyle provides Hud.mono.copy(color = fg, fontSize = 12.sp, letterSpacing = 1.2.sp)) { label() } }
}

/** "[ ON ]" / "[ OFF ]" toggle, same call shape as Material's Switch. */
@Composable
fun HudSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val hx = rememberHaptics()
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .height(30.dp)
            .background(if (checked) Hud.Fg else Color.Transparent)
            .border(1.dp, if (checked) Hud.Fg else Hud.Muted)
            .clickable(enabled = enabled && onCheckedChange != null, role = Role.Switch) { hx.tick(); onCheckedChange?.invoke(!checked) }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(if (checked) "[ ON ]" else "[ OFF ]", style = Hud.mono.copy(color = if (checked) Hud.Black else Hud.Fg, fontSize = 12.sp)) }
}

/** One setting: title, small description, toggle on the right. */
@Composable
fun HudToggleRow(title: String, about: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title.uppercase(), style = Hud.mono.copy(color = Hud.Fg))
            if (!about.isNullOrBlank()) Text(about, style = Hud.body.copy(fontSize = 12.5.sp, color = Hud.Soft))
        }
        HudSwitch(checked, onChange)
    }
}

// ---------- gauges ----------

/** Small open ring (270 degrees) with a dotted value in the middle. Sweeps in when shown. */
@Composable
fun HudGauge(value: String, frac: Float, label: String, modifier: Modifier = Modifier, red: Boolean = false, size: Dp = 76.dp, onClick: (() -> Unit)? = null) {
    val anim = remember { Animatable(0f) }
    LaunchedEffect(frac) { anim.animateTo(frac.coerceIn(0f, 1f), tween(700, easing = FastOutSlowInEasing)) }
    val hx = rememberHaptics()
    Column(
        modifier.then(if (onClick != null) Modifier.clickable { hx.tick(); onClick() } else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                val st = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
                drawArc(Hud.Track, 135f, 270f, false, style = st)
                if (anim.value > 0f) drawArc(if (red) Hud.Red else Hud.Fg, 135f, 270f * anim.value, false, style = st)
            }
            // the dot font turns to mush below ~19sp, so small gauges use the mono font
            if (size >= 70.dp) DotText(value, (size.value * 0.27f).sp)
            else Text(value, style = Hud.mono.copy(color = Hud.Fg, fontSize = (size.value * 0.3f).sp))
        }
        HudLabel(label, Modifier.padding(top = 0.dp))
    }
}

/** The big ring on Home: tick marks, three arcs and a dotted inner ring. Spins slowly while busy. */
@Composable
fun HudRing(outer: Float, red: Float, inner: Float, modifier: Modifier = Modifier, busy: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val a1 = remember { Animatable(0f) }; val a2 = remember { Animatable(0f) }; val a3 = remember { Animatable(0f) }
    LaunchedEffect(outer) { a1.animateTo(outer, tween(900, easing = FastOutSlowInEasing)) }
    LaunchedEffect(red) { a2.animateTo(red, tween(1100, easing = FastOutSlowInEasing)) }
    LaunchedEffect(inner) { a3.animateTo(inner, tween(1300, easing = FastOutSlowInEasing)) }
    val spin = rememberInfiniteTransition(label = "spin")
    val turn by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "turn")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2, size.height / 2); val R = size.minDimension / 2
            for (i in 0 until 72) {
                val a = Math.toRadians(i * 5.0); val r1 = R - 4.dp.toPx(); val r2 = R - (if (i % 6 == 0) 12 else 8).dp.toPx()
                drawLine(if (i % 6 == 0) Hud.Fg else Color(0xFF3A3A3A), c + polar(r1, a), c + polar(r2, a), 1.dp.toPx())
            }
            fun arc(r: Float, f: Float, w: Float, col: Color, track: Color, start: Float = -90f) {
                val tl = Offset(c.x - r, c.y - r); val sz = Size(r * 2, r * 2)
                drawArc(track, 0f, 360f, false, tl, sz, style = Stroke(w))
                if (f > 0f) drawArc(col, start, 360f * f, false, tl, sz, style = Stroke(w))
            }
            arc(R - 22.dp.toPx(), a1.value, 2.dp.toPx(), Hud.Fg, Hud.Track)
            arc(R - 32.dp.toPx(), a2.value, 6.dp.toPx(), Hud.Red, Color(0xFF140607), if (busy) turn - 90f else -90f)
            arc(R - 46.dp.toPx(), a3.value, 1.5.dp.toPx(), Hud.Muted, Hud.Track)
            val rd = R - 58.dp.toPx()
            for (i in 0 until 36) {
                val a = Math.toRadians(i * 10.0 - 90)
                drawCircle(Hud.Fg.copy(alpha = if (i < 14) 1f else 0.15f), 1.6.dp.toPx(), c + polar(rd, a))
            }
        }
        content()
    }
}

private fun polar(r: Float, a: Double) = Offset((r * cos(a)).toFloat(), (r * sin(a)).toFloat())

/** Small spinning dotted ring for "busy" spots. */
@Composable
fun HudSpinner(size: Dp = 18.dp, color: Color = Hud.Red) {
    val t = rememberInfiniteTransition(label = "spinner")
    val r by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "r")
    Canvas(Modifier.size(size).rotate(r)) {
        val c = Offset(this.size.width / 2, this.size.height / 2); val R = this.size.minDimension / 2 - 2.dp.toPx()
        for (i in 0 until 8) drawCircle(color.copy(alpha = 0.2f + 0.8f * i / 7f), 1.6.dp.toPx(), c + polar(R, Math.toRadians(i * 45.0)))
    }
}

/** Bar made of square cells, like a dot-matrix progress bar. */
@Composable
fun HudCells(frac: Float, modifier: Modifier = Modifier, cells: Int = 32, red: Boolean = false) {
    Row(modifier.fillMaxWidth().height(10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val on = (frac.coerceIn(0f, 1f) * cells).toInt()
        repeat(cells) { i -> Box(Modifier.weight(1f).fillMaxSize().background(if (i < on) (if (red) Hud.Red else Hud.Fg) else Hud.Track)) }
    }
}

/** A "> something" line, used for tool calls and the event log. */
@Composable
fun HudLogLine(text: String, modifier: Modifier = Modifier, color: Color = Hud.Soft) =
    Text(text, modifier, style = Hud.mono.copy(fontSize = 12.sp, color = color, lineHeight = 17.sp))

@Composable
fun HudDivider() = Spacer(Modifier.fillMaxWidth().height(1.dp).background(Hud.Line))

@Composable
fun Gap(h: Dp = 8.dp) = Spacer(Modifier.height(h))

@Composable
fun HGap(w: Dp = 8.dp) = Spacer(Modifier.width(w))

/** Thin bold title used inside frames. */
@Composable
fun FrameTitle(text: String, color: Color = Hud.Fg) = Text(text.uppercase(), style = Hud.mono.copy(fontSize = 15.sp, color = color, fontWeight = FontWeight.Normal, letterSpacing = 1.4.sp))

/** The "> _" input line from the mockups. */
@Composable
fun HudInput(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    maxLines: Int = 4,
    enabled: Boolean = true,
) {
    androidx.compose.foundation.text.BasicTextField(
        value, onChange, modifier.border(1.dp, Hud.Muted).background(Hud.Black),
        enabled = enabled, maxLines = maxLines,
        textStyle = Hud.mono.copy(color = Hud.White, fontSize = 14.sp),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(Hud.Red),
        decorationBox = { inner ->
            Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("> ", style = Hud.mono.copy(color = Hud.Muted, fontSize = 14.sp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(hint, style = Hud.mono.copy(color = Hud.Muted, fontSize = 14.sp), maxLines = 1)
                    inner()
                }
            }
        },
    )
}

/** Small spinning ring for headers (the big HudRing needs at least ~120dp). */
@Composable
fun MiniRing(size: Dp = 36.dp, busy: Boolean = false) {
    val spin = rememberInfiniteTransition(label = "mini")
    val turn by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(if (busy) 900 else 5000, easing = LinearEasing)), label = "t")
    Canvas(Modifier.size(size)) {
        val w = 2.dp.toPx()
        drawArc(Hud.Track, 0f, 360f, false, Offset(w, w), Size(this.size.width - 2 * w, this.size.height - 2 * w), style = Stroke(w))
        drawArc(Hud.Red, turn, 110f, false, Offset(w, w), Size(this.size.width - 2 * w, this.size.height - 2 * w), style = Stroke(w))
        drawCircle(Hud.Fg, 2.dp.toPx())
    }
}
