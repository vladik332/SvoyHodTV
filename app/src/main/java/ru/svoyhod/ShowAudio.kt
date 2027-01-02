package ru.svoyhod

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.ToneGenerator
import android.media.AudioManager
import kotlin.math.PI
import kotlin.math.sin

/** Original synthesized TV-game show music and cues. No third-party recordings. */
class ShowAudio {
    @Volatile private var running = false
    private var musicThread: Thread? = null
    private var track: AudioTrack? = null
    private val tones = ToneGenerator(AudioManager.STREAM_MUSIC, 72)
    @Volatile var musicEnabled = true
    @Volatile var effectsEnabled = true
    @Volatile var volume = 0.55f

    fun start() {
        if (running) return
        running = true
        musicThread = Thread {
            val rate = 22050
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val audio = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
            track = audio
            audio.play()
            val notes = intArrayOf(523, 659, 784, 1047, 784, 659, 587, 698, 880, 1175, 880, 698, 659, 784, 988, 1319, 988, 784, 698, 880, 1047, 1397, 1047, 880)
            val chunk = ShortArray(1024)
            var phase = 0.0
            var step = 0
            while (running) {
                for (i in chunk.indices) {
                    val beat = step / (rate * 24 / 100)
                    val note = notes[(beat / 2) % notes.size]
                    val t = step.toDouble() / rate
                    val beatPos = (t / 0.48) % 1.0
                    val env = if (beatPos < 0.08) beatPos / 0.08 else 1.0
                    val melody = sin(phase) * 0.16 + sin(phase * 2.0) * 0.035
                    val bass = sin(2.0 * PI * (note / 2.0) * t) * 0.12
                    val pad = sin(2.0 * PI * (note * 1.5) * t) * 0.045
                    val sample = if (musicEnabled) (melody + bass + pad) * env * volume else 0.0
                    chunk[i] = (sample.coerceIn(-0.9, 0.9) * Short.MAX_VALUE).toInt().toShort()
                    phase += 2.0 * PI * note / rate
                    if (phase > 2.0 * PI) phase -= 2.0 * PI
                    step++
                }
                audio.write(chunk, 0, chunk.size)
            }
            runCatching { audio.pause(); audio.flush(); audio.release() }
            track = null
        }.apply { name = "SvoyHod-show-music"; start() }
    }

    fun cue(kind: String) {
        if (!effectsEnabled) return
        when (kind) {
            "start" -> { tones.startTone(ToneGenerator.TONE_PROP_ACK, 260); tones.startTone(ToneGenerator.TONE_PROP_PROMPT, 360) }
            "correct" -> tones.startTone(ToneGenerator.TONE_PROP_BEEP2, 500)
            "wrong" -> tones.startTone(ToneGenerator.TONE_PROP_NACK, 420)
            "reveal" -> tones.startTone(ToneGenerator.TONE_PROP_ACK, 650)
            "next" -> tones.startTone(ToneGenerator.TONE_PROP_PROMPT, 180)
            "final" -> tones.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900)
        }
    }

    fun release() {
        running = false
        runCatching { musicThread?.join(500) }
        runCatching { tones.release() }
    }
}
