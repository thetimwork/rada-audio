package africa.myrada.audio.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Adapt to noise. Rada can't cancel noise, but it can stop noise from swallowing the music:
 * it measures how loud it is around you through the PHONE's microphone and lifts the bass and
 * clarity the noise is covering, then eases off when it is quiet.
 *
 * - Only a loudness number is computed. No audio is kept, saved or sent.
 * - The phone's own mic, never the earbuds': an earbud mic would drop Bluetooth into call quality.
 * - Below 45 dB nothing changes. Full lift by 80 dB. Capped at +6 dB bass, +4.5 dB clarity.
 * - Reacts over about two seconds, so a passing hoot doesn't make the music pump.
 * - Off on speakers (it's for headphones and earbuds out in noise); the mic is released then too.
 * - The dB figure is an estimate: phone mics are not calibrated. It uses Android's guideline that
 *   a 90 dB SPL tone reads about 2500 RMS on the voice-recognition source.
 */
object NoiseAdapt {
    data class State(
        val enabled: Boolean = false,
        val strength: Float = 1f,          // 0.6 Gentle, 1 Normal, 1.35 Strong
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
    private const val SPL_OFFSET = 112.35f   // 20*log10(32768/2500) + 90

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var appliedBass = 0f
    @Volatile private var appliedClarity = 0f

    fun init(ctx: Context) {
        val p = ctx.getSharedPreferences("rada_noise", Context.MODE_PRIVATE)
        _state.value = _state.value.copy(enabled = p.getBoolean("on", false), strength = p.getFloat("strength", 1f))
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("rada_noise", Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        _state.value = _state.value.copy(enabled = on, message = null)
    }

    fun setStrength(ctx: Context, s: Float) {
        ctx.getSharedPreferences("rada_noise", Context.MODE_PRIVATE).edit().putFloat("strength", s).apply()
        _state.value = _state.value.copy(strength = s)
    }

    fun hasMic(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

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
        _state.value = _state.value.copy(listening = false, bass = 0f, clarity = 0f, db = 0f)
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
            setMessage("Android didn't let Rada use the microphone. Open Rada and turn Adapt to noise on again.")
            null
        }
    }

    private fun loop(ctx: Context) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var rec: AudioRecord? = null
        val block = ShortArray(RATE / 4)          // 250 ms
        var shown = 0f; var bass = 0f; var clar = 0f; var hp = 0f; var lastX = 0f
        val hpA = exp(-2.0 * Math.PI * 200.0 / RATE).toFloat()   // de-emphasise rumble, roughly like A-weighting
        while (running) {
            val st = _state.value
            val speaker = DeviceTypes.isSpeaker(RadaEngine.status.value.output.kind)
            val wanted = st.enabled && !speaker && RadaEngine.status.value.running
            if (!wanted) {
                rec?.let { runCatching { it.stop() }; it.release() }; rec = null
                bass = 0f; clar = 0f
                _state.value = _state.value.copy(listening = false, onSpeaker = speaker, bass = 0f, clarity = 0f)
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
            val x = ((shown - QUIET_DB) / (FULL_DB - QUIET_DB)).coerceIn(0f, 1f) * st.strength
            val k = 1f - exp(-0.25f / 0.7f)                                          // boost: about two seconds to settle
            bass += (min(MAX_BASS, MAX_BASS * x) - bass) * k
            clar += (min(MAX_CLARITY, MAX_CLARITY * x) - clar) * k
            _state.value = _state.value.copy(listening = true, onSpeaker = false, db = shown, bass = bass, clarity = clar)
            pushBoost(bass, clar)
        }
        rec?.let { runCatching { it.stop() }; it.release() }
    }

    /** Re-applies the EQ when the boost has moved enough to hear: no point churning the effect. */
    private fun pushBoost(b: Float, c: Float) {
        if (abs(b - appliedBass) < 0.25f && abs(c - appliedClarity) < 0.25f && !(b == 0f && c == 0f && (appliedBass != 0f || appliedClarity != 0f))) return
        appliedBass = b; appliedClarity = c
        main.post { RadaEngine.reapplyEq() }
    }
}
