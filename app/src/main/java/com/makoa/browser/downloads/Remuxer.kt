package com.makoa.browser.downloads

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Remuxes downloaded stream files (MPEG-TS or fMP4 segments
 * concatenated, optionally with a separate audio rendition file)
 * into a single MP4 using platform MediaExtractor/MediaMuxer —
 * no transcoding, no FFmpegKit (retired upstream in 2025).
 *
 * Honest failure: if the extractor cannot read tracks (some TS
 * variants, codec changes at discontinuities, DRM), this throws
 * and the caller keeps the original stream file labeled as such.
 * It never produces a corrupt file presented as a finished MP4:
 * output goes to a temp file and is only renamed by the caller
 * after this returns and the size checks out.
 */
object Remuxer {

    data class Result(
        val trackCount: Int,
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val durationUs: Long,
    )

    fun remuxToMp4(inputs: List<File>, output: File): Result {
        require(inputs.isNotEmpty()) { "No input files" }
        val extractors = mutableListOf<MediaExtractor>()
        var muxer: MediaMuxer? = null
        try {
            data class TrackSource(
                val extractor: MediaExtractor,
                val sourceIndex: Int,
                val muxerIndex: Int,
                val mime: String,
            )

            val tracks = mutableListOf<TrackSource>()
            muxer = MediaMuxer(
                output.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            var hasVideo = false
            var hasAudio = false
            for (input in inputs) {
                val extractor = MediaExtractor()
                extractors += extractor
                extractor.setDataSource(input.absolutePath)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    val isVideo = mime.startsWith("video/")
                    val isAudio = mime.startsWith("audio/")
                    if (!isVideo && !isAudio) continue
                    // One video + one audio track in the output;
                    // extra renditions in the same file are skipped.
                    if (isVideo && hasVideo) continue
                    if (isAudio && hasAudio) continue
                    // MediaMuxer rejects some format keys; strip the
                    // ones known to break addTrack on TS sources.
                    val clean = cleanFormat(format, mime)
                    val muxerIndex = try {
                        muxer.addTrack(clean)
                    } catch (e: Exception) {
                        throw IOException(
                            "Stream track ($mime) cannot be muxed to MP4",
                        )
                    }
                    extractor.selectTrack(i)
                    tracks += TrackSource(extractor, i, muxerIndex, mime)
                    if (isVideo) hasVideo = true
                    if (isAudio) hasAudio = true
                }
            }
            if (tracks.isEmpty()) {
                throw IOException("No readable audio/video tracks in stream")
            }

            muxer.start()
            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var maxPresentationUs = 0L

            // Interleave by presentation time across extractors.
            data class Sample(
                val bytes: ByteArray,
                val presentationUs: Long,
                val flags: Int,
            )
            fun readNext(track: TrackSource): Sample? {
                buffer.clear()
                val size = track.extractor.readSampleData(buffer, 0)
                if (size < 0) return null
                val bytes = ByteArray(size)
                buffer.position(0)
                buffer.get(bytes)
                val sample = Sample(
                    bytes = bytes,
                    presentationUs = track.extractor.sampleTime.coerceAtLeast(0),
                    flags = track.extractor.sampleFlags,
                )
                track.extractor.advance()
                return sample
            }
            val heads = tracks.associateWith { readNext(it) }.toMutableMap()
            while (true) {
                val next = heads.entries
                    .filter { it.value != null }
                    .minByOrNull { it.value!!.presentationUs }
                    ?: break
                val track = next.key
                val sample = next.value!!
                info.set(
                    0,
                    sample.bytes.size,
                    sample.presentationUs,
                    sample.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME,
                )
                muxer.writeSampleData(
                    track.muxerIndex,
                    ByteBuffer.wrap(sample.bytes),
                    info,
                )
                if (sample.presentationUs > maxPresentationUs) {
                    maxPresentationUs = sample.presentationUs
                }
                heads[track] = readNext(track)
            }
            muxer.stop()
            if (output.length() == 0L) {
                throw IOException("MP4 remux produced an empty file")
            }
            return Result(
                trackCount = tracks.size,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                durationUs = maxPresentationUs,
            )
        } catch (e: Exception) {
            runCatching { output.delete() }
            if (e is IOException) throw e
            throw IOException("MP4 remux failed: ${e.javaClass.simpleName}")
        } finally {
            runCatching { muxer?.release() }
            extractors.forEach { runCatching { it.release() } }
        }
    }

    /**
     * Copies the keys MediaMuxer needs and drops the rest; TS
     * extractor formats carry keys that addTrack rejects.
     */
    private fun cleanFormat(format: MediaFormat, mime: String): MediaFormat {
        val clean = MediaFormat()
        clean.setString(MediaFormat.KEY_MIME, mime)
        fun copyInt(key: String) {
            if (format.containsKey(key)) {
                runCatching { clean.setInteger(key, format.getInteger(key)) }
            }
        }
        fun copyLong(key: String) {
            if (format.containsKey(key)) {
                runCatching { clean.setLong(key, format.getLong(key)) }
            }
        }
        fun copyBuffer(key: String) {
            if (format.containsKey(key)) {
                runCatching {
                    format.getByteBuffer(key)?.let { clean.setByteBuffer(key, it) }
                }
            }
        }
        copyInt(MediaFormat.KEY_WIDTH)
        copyInt(MediaFormat.KEY_HEIGHT)
        copyInt(MediaFormat.KEY_SAMPLE_RATE)
        copyInt(MediaFormat.KEY_CHANNEL_COUNT)
        copyInt(MediaFormat.KEY_BIT_RATE)
        copyInt(MediaFormat.KEY_MAX_INPUT_SIZE)
        copyInt(MediaFormat.KEY_FRAME_RATE)
        copyBuffer(MediaFormat.KEY_CSD_0)
        copyBuffer(MediaFormat.KEY_CSD_1)
        copyBuffer(MediaFormat.KEY_CSD_2)
        copyLong(MediaFormat.KEY_DURATION)
        if (format.containsKey(MediaFormat.KEY_LANGUAGE)) {
            runCatching {
                clean.setString(
                    MediaFormat.KEY_LANGUAGE,
                    format.getString(MediaFormat.KEY_LANGUAGE),
                )
            }
        }
        return clean
    }
}
