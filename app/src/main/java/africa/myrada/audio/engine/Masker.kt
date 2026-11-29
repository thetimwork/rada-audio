package africa.myrada.audio.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Plays the masking sound: pink noise, brown noise or a low tone, generated live (nothing is
 * bundled or streamed). The level glides to whatever [play] last asked for, so it never jumps,
 * and is hard-limited by the caller's cap.
 *
 * Pink noise uses Paul Kellet's refined filter; brown noise is leaky-integrated white noise;
 * the tone is a soft low chord (110, 165 and 220 Hz) that breathes slowly.
 */
class Masker {
    private companion object { const val RATE = 44100; const val FRAMES = 1024 }

    @Volatile private var sound = "pink"
    @Volatile private var target = 0f
    @Volatile private var running = false
    private var thread: Thread? = null

    @Synchronized
    fun play(kind: String, amp: Float) {
        sound = kind; target = amp
        if (running) return
        running = true
        thread = Thread({ run() }, "rada-masker").also { it.start() }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        target = 0f
        running = false
        thread?.join(800)
        thread = null
    }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(max(min, FRAMES * 8 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) { running = false; return }
        track.play()
        val buf = FloatArray(FRAMES * 2)
        val rnd = Random(System.nanoTime())
        // per-channel filter state, so left and right are independent (wider, calmer)
        val pk = Array(2) { FloatArray(7) }
        val br = FloatArray(2)
        var phase = DoubleArray(3); var lfo = 0.0
        var gain = 0f
        val glide = 1f - kotlin.math.exp(-1f / (RATE * 0.25f))   // 250 ms level glide
        var fadeOut = RATE / 4
        while (running || (gain > 1e-4f && fadeOut-- > 0)) {
            val kind = sound
            val tgt = if (running) target else 0f
            for (i in 0 until FRAMES) {
                gain += (tgt - gain) * glide
                for (ch in 0..1) {
                    val w = rnd.nextFloat() * 2f - 1f
                    val s = when (kind) {
                        "brown" -> { br[ch] = (br[ch] + 0.02f * w) / 1.02f; br[ch] * 3.5f }
                        "tone" -> 0f
                        else -> {
                            val b = pk[ch]
                            b[0] = 0.99886f * b[0] + w * 0.0555179f; b[1] = 0.99332f * b[1] + w * 0.0750759f
                            b[2] = 0.96900f * b[2] + w * 0.1538520f; b[3] = 0.86650f * b[3] + w * 0.3104856f
                            b[4] = 0.55000f * b[4] + w * 0.5329522f; b[5] = -0.7616f * b[5] - w * 0.0168980f
                            val o = (b[0] + b[1] + b[2] + b[3] + b[4] + b[5] + b[6] + w * 0.5362f) * 0.11f
                            b[6] = w * 0.115926f; o
                        }
                    }
                    buf[i * 2 + ch] = s * gain
                }
                if (kind == "tone") {
                    val breathe = 0.75f + 0.25f * sin(lfo).toFloat()
                    val t = (0.5f * sin(phase[0]) + 0.25f * sin(phase[1]) + 0.18f * sin(phase[2])).toFloat() * 0.5f * breathe * gain
                    buf[i * 2] = t; buf[i * 2 + 1] = t
                    phase[0] += 2 * PI * 110.0 / RATE; phase[1] += 2 * PI * 164.8 / RATE; phase[2] += 2 * PI * 220.5 / RATE
                    lfo += 2 * PI * 0.12 / RATE
                    for (p in 0..2) if (phase[p] > 2 * PI) phase[p] -= 2 * PI
                    if (lfo > 2 * PI) lfo -= 2 * PI
                }
            }
            track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
        }
        runCatching { track.stop() }
        track.release()
    }
}
