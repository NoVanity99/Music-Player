package com.novanity.musicserver

import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVDictionaryEntry
import org.bytedeco.ffmpeg.global.avformat
import org.bytedeco.ffmpeg.global.avutil
import java.io.File

/** Reads a file's tags, length and embedded cover with FFmpeg (already part of the app). */
object TagReader {
    init {
        // Only real errors: FFmpeg otherwise notes things like "estimating duration" for every MP3.
        avutil.av_log_set_level(avutil.AV_LOG_ERROR)
    }

    fun read(file: File): FileTags {
        val ctx = AVFormatContext(null)
        if (avformat.avformat_open_input(ctx, file.absolutePath, null, null) < 0) error("Can't open ${file.name}")
        try {
            avformat.avformat_find_stream_info(ctx, null as org.bytedeco.javacpp.PointerPointer<*>?)
            val tags = HashMap<String, String>()
            collect(ctx.metadata(), tags)
            var picture: ByteArray? = null
            for (i in 0 until ctx.nb_streams()) {
                val stream = ctx.streams(i)
                // Ogg/Opus keep their tags on the audio stream.
                if (stream.codecpar().codec_type() == avutil.AVMEDIA_TYPE_AUDIO) collect(stream.metadata(), tags)
                if (picture == null && (stream.disposition() and avformat.AV_DISPOSITION_ATTACHED_PIC) != 0) {
                    val packet = stream.attached_pic()
                    if (packet.size() > 0 && packet.data() != null) {
                        picture = ByteArray(packet.size()).also { packet.data().capacity(packet.size().toLong()).get(it) }
                    }
                }
            }
            val duration = ctx.duration().takeIf { it > 0 }?.let { it / 1000 } ?: 0L
            return FileTags(
                title = tags["title"].orEmpty(),
                artist = tags["artist"].orEmpty(),
                albumArtist = (tags["album_artist"] ?: tags["albumartist"] ?: tags["album artist"]).orEmpty(),
                album = tags["album"].orEmpty(),
                track = number(tags["track"] ?: tags["tracknumber"]),
                disc = number(tags["disc"] ?: tags["discnumber"]),
                year = Regex("\\d{4}").find((tags["date"] ?: tags["year"] ?: tags["originaldate"]).orEmpty())?.value?.toIntOrNull() ?: 0,
                durationMs = duration,
                picture = picture,
            )
        } finally {
            avformat.avformat_close_input(ctx)
        }
    }

    /** "3/12" or "03" is 3. */
    private fun number(value: String?): Int = value?.trim()?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0

    private fun collect(dict: AVDictionary?, into: MutableMap<String, String>) {
        if (dict == null) return
        var entry: AVDictionaryEntry? = null
        while (true) {
            entry = avutil.av_dict_get(dict, "", entry, avutil.AV_DICT_IGNORE_SUFFIX) ?: break
            val key = entry.key().string.lowercase()
            val value = entry.value().string.trim()
            if (value.isNotEmpty() && key !in into) into[key] = value
        }
    }
}
