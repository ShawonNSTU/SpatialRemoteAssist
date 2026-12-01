package com.spatialremoteassist.app.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.spatialremoteassist.core.virtual.VirtualRobotAudio
import com.spatialremoteassist.core.virtual.VirtualRobotVacuum
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Records a few seconds of the running robot for the sound check. */
interface RobotAudioSource {
    val needsMicPermission: Boolean
    suspend fun record(seconds: Float): Pair<ShortArray, Int>
}

class MicAudioSource(private val context: Context) : RobotAudioSource {
    override val needsMicPermission = true

    override suspend fun record(seconds: Float): Pair<ShortArray, Int> = withContext(Dispatchers.IO) {
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            "Microphone permission is needed for the sound check"
        }
        val rate = 16_000
        val total = (rate * seconds).toInt()
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        @Suppress("MissingPermission")
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.UNPROCESSED, rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, 4096),
        )
        val out = ShortArray(total)
        try {
            recorder.startRecording()
            var read = 0
            while (read < total) {
                val n = recorder.read(out, read, minOf(2048, total - read))
                if (n <= 0) break
                read += n
            }
        } finally {
            recorder.stop()
            recorder.release()
        }
        out to rate
    }
}

/** Gives the sound the virtual robot would make right now, in real time. */
class VirtualAudioSource(private val robot: VirtualRobotVacuum) : RobotAudioSource {
    override val needsMicPermission = false

    override suspend fun record(seconds: Float): Pair<ShortArray, Int> {
        delay((seconds * 1000).toLong())
        val s = robot.snapshot()
        return VirtualRobotAudio.render(s.activeFault, s.faultPresent, 16_000, seconds, seed = System.nanoTime()) to 16_000
    }
}
