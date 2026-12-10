package io.github.jaimepa17.sonoraremix.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Reads `SQPC` PCM frames from Soloist's `libsqpulse.so` FIFO and writes them to an Android [AudioTrack].
 */
object SoloistAudio {
    private const val TAG = "SoloistAudio"
    private const val MAX_PACKET_BYTES = 4 * 1024 * 1024

    @Volatile
    private var started = false

    fun start(fifoPath: String) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            thread(isDaemon = true, name = "SonoraSoloistAudio") {
                runLoop(fifoPath)
            }
        }
    }

    private fun runLoop(fifoPath: String) {
        var track: AudioTrack? = null
        var currentEncoding = AudioFormat.ENCODING_PCM_16BIT
        var floatScratch = FloatArray(0)
        val header = ByteArray(12)

        while (true) {
            try {
                DataInputStream(BufferedInputStream(FileInputStream(fifoPath), 64 * 1024)).use { input ->
                    while (true) {
                        input.readFully(header)
                        if (header[0] != 'S'.code.toByte() ||
                            header[1] != 'Q'.code.toByte() ||
                            header[2] != 'P'.code.toByte() ||
                            header[3] != 'C'.code.toByte()
                        ) {
                            Log.w(TAG, "invalid SQPC magic, reopening FIFO")
                            break
                        }
                        val type = header[4].toInt().toChar()
                        val len = ByteBuffer.wrap(header, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
                        if (len < 0 || len > MAX_PACKET_BYTES) {
                            Log.w(TAG, "invalid packet length $len, reopening FIFO")
                            break
                        }
                        val payload = if (len > 0) ByteArray(len).also { input.readFully(it) } else ByteArray(0)

                        when (type) {
                            'H' -> {
                                if (payload.size >= 12) {
                                    val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                                    val rate = bb.int.coerceIn(8000, 384000)
                                    val channels = bb.int.coerceIn(1, 2)
                                    val enc = bb.int
                                    currentEncoding = if (enc == 2) {
                                        AudioFormat.ENCODING_PCM_FLOAT
                                    } else {
                                        AudioFormat.ENCODING_PCM_16BIT
                                    }
                                    track?.runCatching { stop(); release() }
                                    track = buildTrack(rate, channels, currentEncoding)
                                    track?.play()
                                }
                            }
                            'A' -> {
                                val active = track ?: continue
                                if (payload.isEmpty()) continue
                                if (currentEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val count = payload.size / 4
                                    if (floatScratch.size < count) {
                                        floatScratch = FloatArray(count)
                                    }
                                    ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                                        .get(floatScratch, 0, count)
                                    active.write(floatScratch, 0, count, AudioTrack.WRITE_BLOCKING)
                                } else {
                                    active.write(payload, 0, payload.size, AudioTrack.WRITE_BLOCKING)
                                }
                            }
                            'P' -> track?.runCatching { pause() }
                            'R' -> track?.runCatching { play() }
                            'F' -> track?.runCatching {
                                pause()
                                flush()
                                play()
                            }
                            else -> Unit
                        }
                    }
                }
            } catch (_: EOFException) {
                // Soloist closed or restarted; reopen FIFO cleanly.
            } catch (t: Throwable) {
                Log.w(TAG, "FIFO read error: ${t.message}")
                Thread.sleep(250)
            }
        }
    }

    private fun buildTrack(rate: Int, channels: Int, encoding: Int): AudioTrack {
        val channelMask = if (channels == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
        val minBuf = AudioTrack.getMinBufferSize(rate, channelMask, encoding).coerceAtLeast(4096)
        val targetBuf = maxOf(minBuf * 2, rate * channels * bytesPerSample / 10)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(channelMask)
                    .setEncoding(encoding)
                    .build(),
            )
            .setBufferSizeInBytes(targetBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }
}
