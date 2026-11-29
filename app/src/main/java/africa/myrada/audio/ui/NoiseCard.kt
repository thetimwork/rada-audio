package africa.myrada.audio.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
