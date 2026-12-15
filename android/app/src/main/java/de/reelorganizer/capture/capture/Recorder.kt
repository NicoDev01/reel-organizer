package de.reelorganizer.capture.capture

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import java.io.File

/** Sprachnotiz als AAC/m4a, max. 2 Minuten. */
class Recorder(private val ctx: Context) {
    private var rec: MediaRecorder? = null
    private var datei: File? = null
    private var start = 0L
    val laeuft get() = rec != null
    val startZeit get() = start

    /** Pegel 0..1 seit dem letzten Aufruf (für die Pegel-Balken). */
    fun pegel(): Float = runCatching { (rec?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f).coerceIn(0f, 1f)

    fun starten(ziel: File, beiMaximum: () -> Unit) {
        ziel.parentFile?.mkdirs()
        rec = MediaRecorder(ctx).apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(64_000)
            setMaxDuration(MAX_MS)
            setOutputFile(ziel.absolutePath)
            setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) beiMaximum()
            }
            prepare()
            start()
        }
        datei = ziel
        start = System.currentTimeMillis()
    }

    /** Liefert (Datei, Sekunden) oder null, wenn zu kurz/fehlgeschlagen. */
    fun stoppen(): Pair<File, Int>? {
        val r = rec ?: return null
        val f = datei
        rec = null
        val sek = ((System.currentTimeMillis() - start) / 1000).toInt()
        val ok = try { r.stop(); true } catch (e: RuntimeException) { false } finally { r.release() }
        if (!ok || f == null || sek < 1) { f?.delete(); return null }
        return f to sek
    }

    companion object {
        const val MAX_MS = 120_000
    }
}

/** Einfaches Abspielen einer lokalen Sprachnotiz. */
object Abspieler {
    private var player: MediaPlayer? = null

    fun abspielen(pfad: String) {
        stoppen()
        player = MediaPlayer().apply {
            setDataSource(pfad)
            setOnCompletionListener { stoppen() }
            prepare()
            start()
        }
    }

    fun stoppen() {
        player?.release()
        player = null
    }
}
