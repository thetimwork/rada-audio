package africa.myrada.audio.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Everything Rada does with the noise around you, from one loudness measurement:
 *
 * - Meter: how loud it is around you, with or without music.
 * - Masking: a soft steady sound (pink noise, brown noise or a low tone) that sits just under the
 *   noise and moves slowly with it, capped at a fixed safe limit. It hides noise; it doesn't remove it.
 * - Hearing today: the day's noise dose, NIOSH guideline (85 dB for 8 hours = 100%, every 3 dB
 *   louder halves the time). Counts the noise around you, not your music.
 * - Adapt to noise: lifts bass and clarity while music plays through headphones. Nothing below
 *   45 dB, full lift by 80 dB, capped at +6 dB bass, +4.5 dB clarity, about two seconds to settle.
 *
 * Only a loudness number is computed. No audio is kept, saved or sent. The phone's own mic is used,
 * never the earbuds' (that would drop Bluetooth into call quality). The dB figure is an estimate:
 * phone mics are not calibrated; it uses Android's guideline that a 90 dB SPL tone reads about
 * 2500 RMS on the voice-recognition source.
 */
object NoiseAdapt {
    data class State(
        val enabled: Boolean = false,      // Adapt to noise
        val strength: Float = 1f,          // 0.6 Gentle, 1 Normal, 1.35 Strong
        val meterOn: Boolean = false,      // Noise around you
        val maskOn: Boolean = false,
        val maskSound: String = "pink",    // pink, brown, tone
        val follow: Boolean = true,
        val offset: Float = 0f,            // -12..6 dB
        val maskLevel: Float = 0f,         // masking level, same dB scale as the meter
        val dose: Float = 0f,              // percent of a safe day
        val listening: Boolean = false,    // the mic is open right now
        val db: Float = 0f,                // estimated level around you
        val bass: Float = 0f,              // dB being added
        val clarity: Float = 0f,           // dB being added
        val onSpeaker: Boolean = false,
        val message: String? = null,       // why it can't listen, if it can't
    )

    private const val TAG = "RadaNoise"
    private const val RATE = 16000
    private const val QUIET_DB = 45f
    private const val FULL_DB = 80f
    const val MAX_BASS = 6f
    const val MAX_CLARITY = 4.5f
    const val MASK_CAP = 72f                 // masking never goes above this, however noisy it is
    const val MASK_FLOOR = 30f
    private const val SPL_OFFSET = 112.35f   // 20*log10(32768/2500) + 90

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private var prefs: SharedPreferences? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var appliedBass = 0f
    @Volatile private var appliedClarity = 0f
    private val masker = Masker()

    fun init(ctx: Context) {
        val p = ctx.applicationContext.getSharedPreferences("rada_noise", Context.MODE_PRIVATE).also { prefs = it }
        val today = LocalDate.now().toString()
        val dose = if (p.getString("doseDay", null) == today) p.getFloat("dose", 0f) else 0f
        _state.value = _state.value.copy(
            enabled = p.getBoolean("on", false), strength = p.getFloat("strength", 1f),
            meterOn = p.getBoolean("meter", false), maskOn = p.getBoolean("mask", false),
            maskSound = p.getString("sound", "pink") ?: "pink", follow = p.getBoolean("follow", true),
            offset = p.getFloat("offset", 0f), dose = dose,
        )
    }

    private fun save(ctx: Context, f: SharedPreferences.Editor.() -> Unit) {
        (prefs ?: ctx.applicationContext.getSharedPreferences("rada_noise", Context.MODE_PRIVATE)).edit().apply(f).apply()
    }

    fun setEnabled(ctx: Context, on: Boolean) { save(ctx) { putBoolean("on", on) }; _state.value = _state.value.copy(enabled = on, message = null) }
    fun setStrength(ctx: Context, s: Float) { save(ctx) { putFloat("strength", s) }; _state.value = _state.value.copy(strength = s) }
    fun setMeter(ctx: Context, on: Boolean) {
        save(ctx) { putBoolean("meter", on); if (!on) putBoolean("mask", false) }
        _state.value = _state.value.copy(meterOn = on, maskOn = if (on) _state.value.maskOn else false, message = null)
    }
    fun setMask(ctx: Context, on: Boolean) { save(ctx) { putBoolean("mask", on) }; _state.value = _state.value.copy(maskOn = on && _state.value.meterOn) }
    fun setSound(ctx: Context, s: String) { save(ctx) { putString("sound", s) }; _state.value = _state.value.copy(maskSound = s) }
    fun setFollow(ctx: Context, on: Boolean) { save(ctx) { putBoolean("follow", on) }; _state.value = _state.value.copy(follow = on) }
    fun setOffset(ctx: Context, v: Float) { save(ctx) { putFloat("offset", v) }; _state.value = _state.value.copy(offset = v) }

    fun hasMic(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** True when anything needs the microphone: the meter, or Adapt to noise. */
    fun wantsMic() = _state.value.meterOn || _state.value.enabled

    fun setMessage(m: String?) { _state.value = _state.value.copy(message = m) }

    /**
     * Gain to add to Rada's 10 EQ bands: a low shelf around 120 Hz for bass and a presence lift
     * around 2.5 kHz for clarity. Added on top of your EQ; your EQ itself is never changed.
     */
    fun bandBoost(i: Int): Float {
        val bassW = floatArrayOf(1f, 1f, 0.8f, 0.35f, 0.05f, 0f, 0f, 0f, 0f, 0f)
        val clarW = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0.25f, 1f, 0.7f, 0.15f, 0f)
        return bassW[i] * appliedBass + clarW[i] * appliedClarity
    }

    fun start(ctx: Context) {
        if (running) return
        running = true
        val app = ctx.applicationContext
        thread = Thread({ loop(app) }, "rada-noise").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
        masker.stop()
        _state.value = _state.value.copy(listening = false, bass = 0f, clarity = 0f, db = 0f, maskLevel = 0f)
        pushBoost(0f, 0f)
    }

    @SuppressLint("MissingPermission")
    private fun open(ctx: Context): AudioRecord? {
        if (!hasMic(ctx)) { setMessage("Rada needs microphone access to measure the noise."); return null }
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return try {
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(min, RATE / 2))
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); null } else {
                // Always the phone's own mic, even with a Bluetooth headset connected.
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    ?.let { rec.preferredDevice = it }
                rec.startRecording()
                rec
            }
        } catch (e: Exception) {
            Log.w(TAG, "mic", e)
            setMessage("Android didn't let Rada use the microphone. Open Rada and switch it on again.")
            null
        }
    }

    private fun loop(ctx: Context) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var rec: AudioRecord? = null
        val block = ShortArray(RATE / 4)          // 250 ms
        var shown = 0f; var bass = 0f; var clar = 0f; var hp = 0f; var lastX = 0f; var mask = 0f
        var doseSaved = 0L
        val hpA = exp(-2.0 * Math.PI * 200.0 / RATE).toFloat()   // de-emphasise rumble, roughly like A-weighting
        while (running) {
            val st = _state.value
            val speaker = DeviceTypes.isSpeaker(RadaEngine.status.value.output.kind)
            val adapt = st.enabled && !speaker && RadaEngine.status.value.running
            if (!st.meterOn && !adapt) {
                rec?.let { runCatching { it.stop() }; it.release() }; rec = null
                bass = 0f; clar = 0f; mask = 0f; shown = 0f
                masker.stop()
                _state.value = _state.value.copy(listening = false, onSpeaker = speaker, bass = 0f, clarity = 0f, maskLevel = 0f)
                pushBoost(0f, 0f)
                Thread.sleep(500); continue
            }
            if (rec == null) {
                rec = open(ctx)
                if (rec == null) { Thread.sleep(2000); continue }
                setMessage(null)
            }
            val n = rec.read(block, 0, block.size)
            if (n <= 0) { Thread.sleep(50); continue }
            var sum = 0.0
            for (i in 0 until n) {
                val x = block[i].toFloat()
                hp = hpA * (hp + x - lastX); lastX = x
                sum += (hp * hp).toDouble()
            }
            val rms = sqrt(sum / n).toFloat()
            val db = (20f * log10(max(rms, 1f) / 32768f) + SPL_OFFSET).coerceIn(20f, 120f)
            shown = if (shown == 0f) db else shown + (db - shown) * 0.45f            // display: about half a second
            val blockS = n.toFloat() / RATE

            // ---- Adapt to noise ----
            val k = 1f - exp(-blockS / 0.7f)                                          // about two seconds to settle
            val x = if (adapt) ((shown - QUIET_DB) / (FULL_DB - QUIET_DB)).coerceIn(0f, 1f) * st.strength else 0f
            bass += (min(MAX_BASS, MAX_BASS * x) - bass) * k
            clar += (min(MAX_CLARITY, MAX_CLARITY * x) - clar) * k
            pushBoost(bass, clar)

            // ---- Masking: just under the noise (plus your offset), slow, never above the cap ----
            val maskWanted = if (st.meterOn && st.maskOn)
                (if (st.follow) (shown - 8f + st.offset).coerceIn(MASK_FLOOR, MASK_CAP) else min(MASK_CAP, 55f + st.offset)) else 0f
            mask += (maskWanted - mask) * (1f - exp(-blockS / 1.5f))
            if (st.meterOn && st.maskOn) masker.play(st.maskSound, maskAmp(mask)) else masker.stop()

            // ---- Hearing today (NIOSH): allowed minutes = 480 / 2^((L-85)/3) ----
            var dose = st.dose
            if (st.meterOn && shown >= 80f) dose += (blockS / 60f) / (480f / 2f.pow((shown - 85f) / 3f)) * 100f
            val now = System.currentTimeMillis()
            if (now - doseSaved > 30_000) { doseSaved = now; val d = dose; save(ctx) { putString("doseDay", LocalDate.now().toString()); putFloat("dose", d) } }

            _state.value = _state.value.copy(listening = true, onSpeaker = speaker, db = shown, bass = bass, clarity = clar,
                maskLevel = mask, dose = dose)
        }
        rec?.let { runCatching { it.stop() }; it.release() }
        masker.stop()
    }

    /** Masking level (meter dB scale) to a linear amplitude for the generated sound, hard-capped. */
    private fun maskAmp(level: Float): Float =
        if (level < MASK_FLOOR - 1f) 0f else (10f.pow((min(level, MASK_CAP) - 88f) / 20f) * 0.9f)

    /** Re-applies the EQ when the boost has moved enough to hear: no point churning the effect. */
    private fun pushBoost(b: Float, c: Float) {
        val toZero = b == 0f && c == 0f && (appliedBass != 0f || appliedClarity != 0f)
        if (abs(b - appliedBass) < 0.25f && abs(c - appliedClarity) < 0.25f && !toZero) return
        appliedBass = b; appliedClarity = c
        main.post { RadaEngine.reapplyEq() }
    }
}
