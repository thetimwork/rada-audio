package africa.myrada.audio.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import africa.myrada.audio.engine.EngineService
import africa.myrada.audio.engine.NoiseAdapt
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** A place that sounds about this loud, with its icon (24-unit stroke paths). */
private data class Place(val upTo: Float, val word: String, val like: String, val icon: String)

private val PLACES = listOf(
    Place(45f, "Quiet", "like a quiet room", "M4 11l8-7 8 7M6 9.5V20h12V9.5M10 20v-5h4v5"),
    Place(60f, "Busy", "like an office", "M3 11h18M5 11v8M19 11v8M8 11V5h8v6M11 8h2"),
    Place(75f, "Busy", "like a busy street", "M3 20h18M5 20V9h5v11M10 20V4h9v16M13 8h3M13 12h3M13 16h3M7 13h1M7 16h1"),
    Place(83f, "Loud", "like a matatu", "M3 16V9a3 3 0 0 1 3-3h10l4 5v5H3zM3 11h17M8 6v5M13 6v5M7 19a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM17 19a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3z"),
    Place(999f, "Loud", "like a plane", "M21 15.5L13 11V5a1.5 1.5 0 0 0-3 0v6l-8 4.5V17l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-4.5l8 2.5z"),
)

private val SOUNDS = listOf(
    Triple("pink", "Pink", "Soft, even") to "M2 12c1.5-3 2.5-3 4 0s2.5 3 4 0 2.5-3 4 0 2.5 3 4 0 2.5-3 4 0",
    Triple("brown", "Brown", "Deep, warm") to "M2 13c3-5 5-5 8 0s5 5 8 0 3-2 4-1",
    Triple("tone", "Tone", "Low hum") to "M2 12c2.5-6 5-6 7.5 0s5 6 7.5 0 3-4 5-2",
)

private const val MIC_ICON = "M9 3h6v11a3 3 0 0 1-6 0zM5 11a7 7 0 0 0 14 0M12 18v3"

/** Level, place icon and the 24-segment meter: shared by both noise cards. */
@Composable
private fun LevelBlock(live: Boolean, db: Float) {
    val place = PLACES.first { db < it.upTo }
    Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.Bottom) {
        Text("about ", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Pal.muted2, modifier = Modifier.padding(bottom = 6.dp))
        Text(if (live) "${db.roundToInt()}" else "--", fontSize = 44.sp, fontWeight = FontWeight.ExtraBold, color = Pal.black, letterSpacing = (-1.8).sp, lineHeight = 44.sp)
        Text("  dB around you", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Pal.muted2, modifier = Modifier.padding(bottom = 6.dp))
    }
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (live) { StrokeIcon(place.icon, Pal.black, 18.dp); Spacer(Modifier.width(8.dp)) }
        Text(if (live) "${place.word} · ${place.like}" else "Not listening", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Pal.black)
    }
    val lit = if (live) ((db - 30f) / 60f * 24f).roundToInt() else 0
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).height(28.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(24) { i ->
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(3.dp))
                .background(if (i < lit) (if (i >= 19) Red else Pal.black) else Pal.powder2))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        listOf("Quiet", "Busy", "Loud").forEachIndexed { i, l ->
            Text(l, fontSize = 11.sp, color = Pal.muted, modifier = Modifier.weight(1f),
                textAlign = when (i) { 0 -> androidx.compose.ui.text.style.TextAlign.Start; 1 -> androidx.compose.ui.text.style.TextAlign.Center; else -> androidx.compose.ui.text.style.TextAlign.End })
        }
    }
}

/** A thin bar with an optional red limit mark. */
@Composable
private fun LevelBar(fraction: Float, mark: Float? = null) {
    Box(Modifier.fillMaxWidth().padding(top = 12.dp).height(8.dp).clip(RoundedCornerShape(50)).background(Pal.powder2)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(Pal.black))
        if (mark != null) Box(Modifier.fillMaxWidth(mark).fillMaxHeight()) { Box(Modifier.align(Alignment.CenterEnd).width(2.dp).fillMaxHeight().background(Red)) }
    }
}

/**
 * Noise around you (Studio): the meter on its own, with or without music; masking with pink noise,
 * brown noise or a low tone; and Hearing today.
 */
@Composable
fun NoiseAroundCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val n by NoiseAdapt.state.collectAsState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        NoiseAdapt.setMeter(ctx, ok)
        if (!ok) NoiseAdapt.setMessage("Rada needs microphone access to measure the noise.")
        EngineService.noiseChanged(ctx)
    }
    fun toggleMeter() {
        if (!n.meterOn && !NoiseAdapt.hasMic(ctx)) { ask.launch(Manifest.permission.RECORD_AUDIO); return }
        NoiseAdapt.setMeter(ctx, !n.meterOn)
        EngineService.noiseChanged(ctx)
    }
    Panel(modifier, title = "Noise around you", trailing = {
        Row(verticalAlignment = Alignment.CenterVertically) { Tag("New"); Spacer(Modifier.width(10.dp)); RadaSwitch(n.meterOn, label = "Measure noise") { toggleMeter() } }
    }) {
        Text("Works with or without music playing.", fontSize = 13.5.sp, color = Pal.muted2, lineHeight = 19.sp)
        val live = n.meterOn && n.listening
        Column(Modifier.alpha(if (n.meterOn) 1f else 0.4f)) {
            LevelBlock(live, n.db)

            // ---- Masking ----
            Box(Modifier.padding(top = 18.dp)) { Divider() }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Masking", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Pal.black, modifier = Modifier.weight(1f))
                RadaSwitch(n.maskOn, enabled = n.meterOn, label = "Masking") { NoiseAdapt.setMask(ctx, !n.maskOn) }
            }
            Text("A soft steady sound that covers the noise. It hides noise; it doesn't remove it.", fontSize = 13.5.sp, color = Pal.muted2, lineHeight = 19.sp,
                modifier = Modifier.padding(top = 4.dp))
            Column(Modifier.alpha(if (n.maskOn) 1f else 0.4f)) {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SOUNDS.forEach { (t, icon) ->
                        val on = n.maskSound == t.first
                        val shape = RoundedCornerShape(TileRadius)
                        Box(Modifier.weight(1f).clip(shape).background(if (on) Pal.card else Pal.bg)
                            .border(if (on) 1.5.dp else 1.dp, if (on) Pal.black else Pal.line, shape)
                            .clickable(enabled = n.maskOn) { NoiseAdapt.setSound(ctx, t.first) }.padding(vertical = 10.dp, horizontal = 6.dp)) {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                StrokeIcon(icon, Pal.black, 26.dp)
                                Text(t.second, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Pal.black, modifier = Modifier.padding(top = 4.dp))
                                Text(t.third, fontSize = 11.sp, color = Pal.muted2)
                            }
                            if (on) Box(Modifier.align(Alignment.TopEnd).size(8.dp).clip(CircleShape).background(Red))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Follows the noise", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Pal.black)
                        Text("Louder when it's noisy, softer when it's calm", fontSize = 12.5.sp, color = Pal.muted2)
                    }
                    RadaSwitch(n.follow, enabled = n.maskOn, label = "Follows the noise") { NoiseAdapt.setFollow(ctx, !n.follow) }
                }
                val span = 90f - 20f
                LevelBar(if (n.maskOn) (n.maskLevel - 20f) / span else 0f, (NoiseAdapt.MASK_CAP - 20f) / span)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(if (!n.maskOn) "Off" else if (n.maskLevel >= NoiseAdapt.MASK_CAP - 0.5f) "At the safe limit" else "Level",
                        fontSize = 12.sp, color = Pal.muted2, modifier = Modifier.weight(1f))
                    Text("Safe limit", fontSize = 12.sp, color = Pal.muted2)
                }
                val o = n.offset.roundToInt()
                SliderRow("Level", n.offset, -12f..6f,
                    if (o == 0) "Usual" else if (o < 0) "$o dB" else "+$o dB", 17) { v -> NoiseAdapt.setOffset(ctx, v.roundToInt().toFloat()) }
            }

            // ---- Hearing today ----
            Box(Modifier.padding(top = 18.dp)) { Divider() }
            Text("Hearing today", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Pal.black, modifier = Modifier.padding(top = 16.dp))
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Bottom) {
                Text("${n.dose.toInt()}%", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Pal.black, letterSpacing = (-0.9).sp)
                Text("  of a safe day's noise", fontSize = 13.sp, color = Pal.muted2, modifier = Modifier.padding(bottom = 5.dp))
            }
            LevelBar(n.dose / 100f)
            val warn = when {
                n.dose >= 100f -> "You've reached a full day's safe noise. Give your ears a quiet break, and keep your music low."
                n.dose >= 50f -> "Half a day's safe noise already. Masking won't protect your hearing; a quieter spot will."
                else -> null
            }
            if (warn != null) Row(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(TileRadius)).background(Pal.powder2).padding(12.dp)) {
                Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(Red)); Spacer(Modifier.width(10.dp))
                Text(warn, fontSize = 13.sp, color = Pal.black, lineHeight = 18.sp)
            }
            Note("100% is the most noise considered safe in a day (NIOSH): 8 hours at 85 dB, or 1 hour at 94 dB. Counts noise around you, not your music.")
        }
        n.message?.let { Note(it, Pal.black) }
        Row(Modifier.padding(top = 16.dp)) {
            StrokeIcon(MIC_ICON, Pal.muted2, 16.dp); Spacer(Modifier.width(10.dp))
            Text("Uses the phone's microphone to measure how loud it is. Nothing is recorded, saved or sent. The dB figure is an estimate.",
                fontSize = 12.5.sp, color = Pal.muted2, lineHeight = 18.sp)
        }
    }
}

private val STRENGTHS = listOf("Gentle" to 0.6f, "Normal" to 1f, "Strong" to 1.35f)

/** The Adapt to noise card on the Studio tab, as in the design mockup. */
@Composable
fun NoiseCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val n by NoiseAdapt.state.collectAsState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        NoiseAdapt.setEnabled(ctx, ok)
        if (!ok) NoiseAdapt.setMessage("Rada needs microphone access to measure the noise.")
        EngineService.noiseChanged(ctx)
    }
    fun toggle() {
        if (!n.enabled && !NoiseAdapt.hasMic(ctx)) { ask.launch(Manifest.permission.RECORD_AUDIO); return }
        NoiseAdapt.setEnabled(ctx, !n.enabled)
        EngineService.noiseChanged(ctx)
    }

    Panel(modifier, title = "Adapt to noise", trailing = {
        Row(verticalAlignment = Alignment.CenterVertically) { Tag("New"); Spacer(Modifier.width(10.dp)); RadaSwitch(n.enabled, label = "Adapt to noise") { toggle() } }
    }) {
        Text("Keeps your music clear when it gets loud around you.", fontSize = 13.5.sp, color = Pal.muted2, lineHeight = 19.sp)

        val live = n.enabled && n.listening
        Column(Modifier.alpha(if (live) 1f else 0.4f)) {
            // ---- level ----
            val place = PLACES.first { n.db < it.upTo }
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.Bottom) {
                Text("about ", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Pal.muted2, modifier = Modifier.padding(bottom = 6.dp))
                Text(if (live) "${n.db.roundToInt()}" else "--", fontSize = 44.sp, fontWeight = FontWeight.ExtraBold, color = Pal.black, letterSpacing = (-1.8).sp, lineHeight = 44.sp)
                Text("  dB around you", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Pal.muted2, modifier = Modifier.padding(bottom = 6.dp))
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                StrokeIcon(place.icon, Pal.black, 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(if (live) "${place.word} · ${place.like}" else "Not listening", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Pal.black)
            }
            // ---- meter: 24 segments, the loudest few in red ----
            val lit = if (live) ((n.db - 30f) / 60f * 24f).roundToInt() else 0
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).height(28.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(24) { i ->
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(3.dp))
                        .background(if (i < lit) (if (i >= 19) Red else Pal.black) else Pal.powder2))
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                listOf("Quiet", "Busy", "Loud").forEachIndexed { i, l ->
                    Text(l, fontSize = 11.sp, color = Pal.muted, modifier = Modifier.weight(1f),
                        textAlign = when (i) { 0 -> androidx.compose.ui.text.style.TextAlign.Start; 1 -> androidx.compose.ui.text.style.TextAlign.Center; else -> androidx.compose.ui.text.style.TextAlign.End })
                }
            }

            // ---- what Rada is adding ----
            Box(Modifier.padding(top = 18.dp)) { Divider() }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                Eyebrow("Rada is adding", Pal.muted, Modifier.weight(1f))
                Eyebrow(when { !n.enabled -> "Off"; n.bass < 0.2f -> "Nothing"; n.db < 65f -> "A little"; else -> "More" }, Pal.muted)
            }
            BoostCurve(n.bass, n.clarity, Modifier.fillMaxWidth().height(110.dp).padding(top = 10.dp))
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Bass" to n.bass, "Clarity" to n.clarity).forEach { (l, v) ->
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(TileRadius)).background(Pal.powder2).padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(l, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Pal.muted2)
                        Text("+%.1f dB".format(v), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Pal.black, letterSpacing = (-0.5).sp)
                    }
                }
            }
        }
        Box(Modifier.padding(top = 16.dp)) {
            Segmented(STRENGTHS.map { it.first }, STRENGTHS.minByOrNull { kotlin.math.abs(it.second - n.strength) }!!.first) { pick ->
                NoiseAdapt.setStrength(ctx, STRENGTHS.first { it.first == pick }.second)
            }
        }
        val note = when {
            n.message != null -> n.message!!
            n.enabled && n.onSpeaker -> "Off while playing on a speaker. It's for headphones and earbuds."
            else -> null
        }
        if (note != null) Note(note, Pal.black)
        Row(Modifier.padding(top = 16.dp)) {
            StrokeIcon("M9 3h6v11a3 3 0 0 1-6 0zM5 11a7 7 0 0 0 14 0M12 18v3", Pal.muted2, 16.dp)
            Spacer(Modifier.width(10.dp))
            Text("Uses the phone's microphone to measure how loud it is. Nothing is recorded, saved or sent. The dB figure is an estimate.",
                fontSize = 12.5.sp, color = Pal.muted2, lineHeight = 18.sp)
        }
    }
}

/** The lift being added, on a log frequency axis: low shelf at 120 Hz plus a presence bump at 2.5 kHz. */
@Composable
private fun BoostCurve(bass: Float, clarity: Float, modifier: Modifier) {
    val ink = Pal.black; val line = Pal.line; val muted = Pal.muted
    Canvas(modifier) {
        val w = size.width; val base = size.height - 18.dp.toPx(); val top = 6.dp.toPx()
        fun px(f: Float) = (log10(f / 20f) / 3f) * w
        fun py(g: Float) = base - g / 7f * (base - top)
        fun gain(f: Float) = bass / (1f + (f / 120f).pow(2)) + clarity * exp(-(log2(f / 2500f)).pow(2) / (2f * 0.55f * 0.55f))
        listOf(100f, 1000f, 10000f).forEach { f -> drawLine(line, Offset(px(f), top), Offset(px(f), base), 1.dp.toPx()) }
        drawLine(line, Offset(0f, base), Offset(w, base), 1.dp.toPx())
        val p = Path(); val fill = Path()
        for (i in 0..80) {
            val f = 20f * 1000f.pow(i / 80f); val x = px(f); val y = py(gain(f))
            if (i == 0) { p.moveTo(x, y); fill.moveTo(x, base); fill.lineTo(x, y) } else { p.lineTo(x, y); fill.lineTo(x, y) }
        }
        fill.lineTo(w, base); fill.close()
        drawPath(fill, ink.copy(alpha = 0.08f))
        drawPath(p, ink, style = Stroke(2.2.dp.toPx(), join = StrokeJoin.Round))
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.argb((muted.alpha * 255).toInt(), (muted.red * 255).toInt(), (muted.green * 255).toInt(), (muted.blue * 255).toInt()); textSize = 10.sp.toPx(); textAlign = android.graphics.Paint.Align.CENTER; isAntiAlias = true }
        listOf(100f to "100", 1000f to "1k", 10000f to "10k").forEach { (f, l) -> drawContext.canvas.nativeCanvas.drawText(l, px(f), size.height - 4.dp.toPx(), paint) }
    }
}
