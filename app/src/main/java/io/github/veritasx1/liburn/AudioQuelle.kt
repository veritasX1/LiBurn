package io.github.veritasx1.liburn

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.veritasx1.liburn.kern.Resampler
import java.nio.ByteOrder

/** Card 8be6bcca: one track of the audio CD – from the file picker, its title and artist from the file's tags. */
class AudioTitel(val uri: Uri, val datei: String, titel: String, interpret: String, val dauerMs: Long,
                 /** a silent track (LiDio's cassette plan: the silence to the end of side A) */
                 val stille: Boolean = false) {
    var titel by mutableStateOf(titel)
    var interpret by mutableStateOf(interpret)
}

class AudioProjekt {
    val titel = mutableStateListOf<AudioTitel>()
    var album by mutableStateOf("")
    var interpret by mutableStateOf("")
    var pausen by mutableStateOf(true)
    var cdText by mutableStateOf(true)
    var angleichen by mutableStateOf(false)
    var liest by mutableStateOf(0)

    /** Length as the CD will have it (2 s pauses between the tracks), seconds – from the tags until measured. */
    val sekunden get() = titel.sumOf { it.dauerMs } / 1000 + (if (pausen) 2 * (titel.size - 1).coerceAtLeast(0) else 0)

    fun verschieben(t: AudioTitel, richtung: Int) {
        val i = titel.indexOf(t)
        val j = i + richtung
        if (i < 0 || j !in titel.indices) return
        titel.removeAt(i); titel.add(j, t)
    }
}

object AudioDateien {
    fun lesen(c: Context, uri: Uri): AudioTitel? = runCatching {
        val name = Quellen.datei(c, uri)?.name ?: uri.lastPathSegment ?: "?"
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(c, uri)
            val titel = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
                ?: name.substringBeforeLast('.').replace(Regex("^\\d+[ ._-]+"), "")
            val wer = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
                ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: ""
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            AudioTitel(uri, name, titel, wer, ms)
        } finally {
            r.release()
        }
    }.getOrNull()

    fun album(c: Context, uri: Uri): Pair<String, String>? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(c, uri)
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: "") to
                (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "")
        } finally {
            r.release()
        }
    }.getOrNull()
}

/**
 * Decodes an audio file with the phone's own decoders (MediaExtractor + MediaCodec: MP3, AAC, FLAC, Vorbis, Opus, WAV …)
 * and hands out 16-bit stereo at 44.1 kHz in pieces – resampled when the file has another rate. The same file decodes to
 * the same samples every time, so a first pass can count and measure and the second burns.
 */
object Dekoder {
    fun dekodieren(c: Context, uri: Uri, abbruch: () -> Boolean = { false }, stueck: (ShortArray) -> Unit) {
        val ex = MediaExtractor()
        c.contentResolver.openFileDescriptor(uri, "r")?.use { fd -> ex.setDataSource(fd.fileDescriptor) }
            ?: throw java.io.IOException(tr("Die Audiodatei lässt sich nicht öffnen."))
        try {
            val spur = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw java.io.IOException(tr("Keine Tonspur in der Datei."))
            ex.selectTrack(spur)
            val format = ex.getTrackFormat(spur)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            var resampler: Resampler? = null
            var eingabeEnde = false
            val info = MediaCodec.BufferInfo()
            try {
                while (true) {
                    if (abbruch()) throw io.github.veritasx1.liburn.kern.Abgebrochen()
                    if (!eingabeEnde) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eingabeEnde = true }
                            else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = codec.outputFormat
                        resampler = Resampler(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) != android.media.AudioFormat.ENCODING_PCM_16BIT)
                            throw java.io.IOException(tr("Dieses Tonformat kann LiBurn noch nicht umwandeln."))
                    } else if (o >= 0) {
                        if (resampler == null) {
                            val f = codec.outputFormat
                            resampler = Resampler(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        }
                        val ende = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.size > 0 || ende) {
                            val b = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                            b.position(info.offset); b.limit(info.offset + info.size)
                            val s = ShortArray(info.size / 2)
                            b.asShortBuffer().get(s)
                            val r = resampler.umsetzen(s, ende)
                            if (r.isNotEmpty()) stueck(r)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (ende) break
                    }
                }
            } finally {
                runCatching { codec.stop() }; codec.release()
            }
        } finally {
            ex.release()
        }
    }

    fun bytes(s: ShortArray): ByteArray {
        val b = ByteArray(s.size * 2)
        for (i in s.indices) { b[2 * i] = s[i].toByte(); b[2 * i + 1] = (s[i].toInt() shr 8).toByte() }
        return b
    }
}
