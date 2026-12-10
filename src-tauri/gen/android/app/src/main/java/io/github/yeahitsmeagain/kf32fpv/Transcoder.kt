package io.github.yeahitsmeagain.kf32fpv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * AVI (MJPEG) -> MP4 (H.264) conversion for recorded clips.
 *
 * Recordings are stored as MJPEG AVI because frames arrive as JPEGs
 * from the relay. WhatsApp and many gallery players reject AVI, so
 * AVI files are transcoded on demand (share / in-app playback) to
 * MP4/H.264 — the same codec+container the stock app records to
 * (20 fps, ~2 Mbps, keyframe every 5 s). The AVI parser is a minimal
 * RIFF walker for files our own AviWriter produces (avih/strh/strf +
 * movi list with '00dc' JPEG chunks), with generic chunk skipping so
 * other AVI layouts degrade gracefully.
 */
object Transcoder {

  private data class AviHeader(val width: Int, val height: Int, val fps: Int)

  private fun readChunkHeader(raf: RandomAccessFile): Pair<String, Long>? {
    val fourcc = ByteArray(4)
    if (raf.read(fourcc) < 4) return null
    val sizeBytes = ByteArray(4)
    if (raf.read(sizeBytes) < 4) return null
    val size = (sizeBytes[0].toLong() and 0xFF) or
      ((sizeBytes[1].toLong() and 0xFF) shl 8) or
      ((sizeBytes[2].toLong() and 0xFF) shl 16) or
      ((sizeBytes[3].toLong() and 0xFF) shl 24)
    return String(fourcc, Charsets.US_ASCII) to size
  }

  private fun readLe32(raf: RandomAccessFile): Long {
    val b = ByteArray(4)
    raf.readFully(b)
    return (b[0].toLong() and 0xFF) or
      ((b[1].toLong() and 0xFF) shl 8) or
      ((b[2].toLong() and 0xFF) shl 16) or
      ((b[3].toLong() and 0xFF) shl 24)
  }

  private fun skipPadded(raf: RandomAccessFile, size: Long) {
    raf.seek(raf.filePointer + size + (size and 1))
  }

  /** First pass: header fields + file offset where movi data starts. */
  private fun parseHeader(raf: RandomAccessFile): Pair<AviHeader, Long> {
    var width = 640
    var height = 352
    var fps = 20
    raf.seek(0)
    val riff = readChunkHeader(raf) ?: error("not an AVI file")
    require(riff.first == "RIFF") { "not an AVI file" }
    val aviTag = ByteArray(4)
    raf.readFully(aviTag)
    require(String(aviTag, Charsets.US_ASCII) == "AVI ") { "not an AVI file" }

    while (true) {
      val (fourcc, size) = readChunkHeader(raf) ?: break
      when (fourcc) {
        "LIST" -> {
          val listTypeBytes = ByteArray(4)
          raf.readFully(listTypeBytes)
          val listType = String(listTypeBytes, Charsets.US_ASCII)
          val listEnd = raf.filePointer + (size - 4)
          if (listType == "movi") {
            return AviHeader(width, height, fps) to raf.filePointer
          }
          if (listType == "hdrl") {
            while (raf.filePointer < listEnd) {
              val (sub, subSize) = readChunkHeader(raf) ?: break
              when (sub) {
                "avih" -> {
                  val start = raf.filePointer
                  raf.seek(start + 32)
                  width = readLe32(raf).toInt()
                  height = readLe32(raf).toInt()
                  raf.seek(start + subSize + (subSize and 1))
                }
                "LIST" -> {
                  val strTypeBytes = ByteArray(4)
                  raf.readFully(strTypeBytes)
                  val strEnd = raf.filePointer + (subSize - 4)
                  if (String(strTypeBytes, Charsets.US_ASCII) == "strl") {
                    while (raf.filePointer < strEnd) {
                      val (sSub, sSize) = readChunkHeader(raf) ?: break
                      if (sSub == "strh") {
                        val start = raf.filePointer
                        raf.seek(start + 20)
                        val scale = readLe32(raf)
                        val rate = readLe32(raf)
                        if (scale > 0 && rate > 0) fps = (rate / scale).toInt().coerceIn(1, 120)
                        raf.seek(start + sSize + (sSize and 1))
                      } else {
                        skipPadded(raf, sSize)
                      }
                    }
                  }
                  raf.seek(strEnd + ((subSize - 4) and 1))
                }
                else -> skipPadded(raf, subSize)
              }
            }
          } else {
            raf.seek(listEnd + ((size - 4) and 1))
          }
        }
        else -> skipPadded(raf, size)
      }
    }
    error("no movi list found in AVI")
  }

  /** RGB -> YUV420 planar (I420), BT.601 limited range (JPEG convention). */
  private fun Bitmap.toYuv420Planar(w: Int, h: Int): ByteArray {
    val pixels = IntArray(w * h)
    getPixels(pixels, 0, w, 0, 0, w, h)
    val yPlane = ByteArray(w * h)
    val uvPlane = ByteArray((w / 2) * (h / 2))
    val uPlane = ByteArray((w / 2) * (h / 2))
    var uvIndex = 0
    for (y in 0 until h) {
      val row = y * w
      for (x in 0 until w) {
        val rgb = pixels[row + x]
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
        yPlane[row + x] = yy.coerceIn(0, 255).toByte()
        if ((x and 1) == 0 && (y and 1) == 0) {
          val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
          val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
          uPlane[uvIndex] = u.toByte()
          uvPlane[uvIndex] = v.toByte()
          uvIndex++
        }
      }
    }
    val out = ByteArray(yPlane.size + uPlane.size + uvPlane.size)
    System.arraycopy(yPlane, 0, out, 0, yPlane.size)
    System.arraycopy(uPlane, 0, out, yPlane.size, uPlane.size)
    System.arraycopy(uvPlane, 0, out, yPlane.size + uPlane.size, uvPlane.size)
    return out
  }

  /**
   * Transcode [avi] to H.264 MP4 at [mp4]. Returns MP4 size in bytes.
   * Blocks the caller — run on a background thread.
   */
  fun convertAviToMp4(avi: File, mp4: File): Long {
    val raf = RandomAccessFile(avi, "r")
    val (header, moviStart) = parseHeader(raf)
    // H.264 needs even dimensions.
    val width = header.width and 1.inv()
    val height = header.height and 1.inv()
    val fps = header.fps.coerceIn(1, 120)

    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
      setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)
      setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
      setInteger(MediaFormat.KEY_FRAME_RATE, fps)
      setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5)
    }
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    codec.start()

    val muxer = MediaMuxer(mp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var trackIndex = -1
    var muxerStarted = false
    val info = MediaCodec.BufferInfo()

    fun drainOutput(endOfStream: Boolean): Boolean {
      while (true) {
        val outIndex = codec.dequeueOutputBuffer(info, 10_000)
        if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
          if (endOfStream) continue else return false
        } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          if (!muxerStarted) {
            trackIndex = muxer.addTrack(codec.outputFormat)
            muxer.start()
            muxerStarted = true
          }
        } else if (outIndex >= 0) {
          val outBuf = codec.getOutputBuffer(outIndex)!!
          if (info.size > 0 && muxerStarted) {
            outBuf.position(info.offset)
            outBuf.limit(info.offset + info.size)
            muxer.writeSampleData(trackIndex, outBuf, info)
          }
          val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
          codec.releaseOutputBuffer(outIndex, false)
          if (eos) return true
          if (endOfStream) return false
        }
      }
    }

    try {
      raf.seek(moviStart)
      var frameIndex = 0L
      var lastTimestamp = -1L
      while (true) {
        val (fourcc, size) = readChunkHeader(raf) ?: break
        if (fourcc != "00dc" && fourcc != "00db") {
          skipPadded(raf, size)
          continue
        }
        val jpeg = ByteArray(size.toInt())
        raf.readFully(jpeg)
        if ((size and 1L) == 1L) raf.read()
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: continue
        val scaled = if (bitmap.width != width || bitmap.height != height) {
          Bitmap.createScaledBitmap(bitmap, width, height, true)
        } else {
          bitmap
        }
        val yuv = scaled.toYuv420Planar(width, height)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        // Feed the encoder (wait for a free input buffer).
        var inIndex = codec.dequeueInputBuffer(10_000)
        while (inIndex < 0) {
          drainOutput(false)
          inIndex = codec.dequeueInputBuffer(10_000)
        }
        val inBuf = codec.getInputBuffer(inIndex)!!
        inBuf.clear()
        inBuf.put(yuv)
        var timestamp = frameIndex * 1_000_000L / fps
        if (timestamp <= lastTimestamp) timestamp = lastTimestamp + 1
        lastTimestamp = timestamp
        codec.queueInputBuffer(inIndex, 0, yuv.size, timestamp, 0)
        frameIndex++
        drainOutput(false)
      }
      // Flush with EOS.
      var inIndex = codec.dequeueInputBuffer(10_000)
      while (inIndex < 0) {
        drainOutput(false)
        inIndex = codec.dequeueInputBuffer(10_000)
      }
      codec.queueInputBuffer(inIndex, 0, 0, lastTimestamp + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
      while (!drainOutput(true)) {
        // keep draining until EOS is observed
      }
    } finally {
      try { codec.stop() } catch (_: Exception) {}
      codec.release()
      try { if (muxerStarted) muxer.stop() } catch (_: Exception) {}
      muxer.release()
      raf.close()
    }
    return mp4.length()
  }
}
