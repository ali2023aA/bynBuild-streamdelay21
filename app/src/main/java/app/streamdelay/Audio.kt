package app.streamdelay

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Passes audio through unchanged while copying a mono version into [envBuilder]. */
class TapProcessor : BaseAudioProcessor() {
    @Volatile var envBuilder: EnvBuilder? = null
    @Volatile var sampleRate: Int = 0
    @Volatile var level: Float = 0f

    private var channels = 1
    private var mono = FloatArray(8192)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val shorts = inputBuffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
        val frames = shorts.remaining() / channels
        if (mono.size < frames) mono = FloatArray(frames)
        var sq = 0.0
        for (f in 0 until frames) {
            var s = 0f
            for (c in 0 until channels) s += shorts.get() / 32768f
            val v = s / channels
            mono[f] = v
            sq += v * v
        }
        level = if (frames > 0) sqrt(sq / frames).toFloat() else 0f
        val b = envBuilder
        if (b != null) {
            b.markStart(System.nanoTime())
            b.feedMono(mono, frames)
        }
        val out = replaceOutputBuffer(size)
        out.put(inputBuffer)
        out.flip()
    }
}

class TapRenderersFactory(context: Context, private val tap: TapProcessor) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        return DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf<AudioProcessor>(tap))
            .build()
    }
}

const val MIC_RATE = 44100

/** Records the microphone into [env] on its own thread. */
class MicRecorder(private val env: EnvBuilder) {
    @Volatile var level: Float = 0f
    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, minBuf * 4
            )
        } catch (e: Exception) {
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }
        record = rec
        running = true
        rec.startRecording()
        val startedAt = System.nanoTime()
        env.markStart(startedAt)
        thread = Thread {
            val shorts = ShortArray(2048)
            val floats = FloatArray(2048)
            while (running) {
                val n = rec.read(shorts, 0, shorts.size)
                if (n <= 0) continue
                var sq = 0.0
                for (i in 0 until n) {
                    val v = shorts[i] / 32768f
                    floats[i] = v
                    sq += v * v
                }
                level = sqrt(sq / n).toFloat()
                env.feedMono(floats, n)
            }
        }.also { it.start() }
        return true
    }

    fun stop() {
        running = false
        try { thread?.join(1500) } catch (e: InterruptedException) { }
        try { record?.stop() } catch (e: Exception) { }
        record?.release()
        record = null
        level = 0f
    }
}
