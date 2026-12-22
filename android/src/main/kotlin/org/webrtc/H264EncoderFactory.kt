package org.webrtc

import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface

/**
 * H.264 for the camera, the only format PiKVM takes, and only in its Baseline profile. The library's own factory
 * falls short twice: it leaves the profile to the device, and it knows only hardware encoders. Without an encoder
 * the whole connection fails, picture included, while Android always ships a software one.
 * Lives in this package because the library keeps its encoder class to itself.
 */
class H264EncoderFactory(egl: EglBase.Context) : VideoEncoderFactory {
    private val shared = egl as? EglBase14.Context

    private val codec: MediaCodecInfo? by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && !it.isAlias && MediaCodecUtils.codecSupportsType(it, H264) && baseline(it) != null && color(it, MediaCodecUtils.ENCODER_COLOR_FORMATS) != null }
            .maxByOrNull { if (it.isHardwareAccelerated) 1 else 0 }
    }

    val available get() = codec != null

    override fun getSupportedCodecs(): Array<VideoCodecInfo> =
        if (available) arrayOf(VideoCodecInfo("H264", MediaCodecUtils.getCodecProperties(H264, false), emptyList())) else emptyArray()

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        val c = codec?.takeIf { info.name.equals("H264", ignoreCase = true) } ?: return null
        val profile = baseline(c) ?: return null
        return HardwareVideoEncoder(
            { name -> BaselineCodec(MediaCodecWrapperFactoryImpl().createByCodecName(name), profile) }, c.name, H264,
            // Software encoders are unreliable with textures, so hand them plain memory
            if (c.isHardwareAccelerated) color(c, MediaCodecUtils.TEXTURE_COLOR_FORMATS) else null,
            color(c, MediaCodecUtils.ENCODER_COLOR_FORMATS), info.params,
            KEY_FRAME_SECONDS, 0, if (c.isHardwareAccelerated) BaseBitrateAdjuster() else FramerateBitrateAdjuster(), shared,
        )
    }

    private class BaselineCodec(private val codec: MediaCodecWrapper, private val profile: Int) : MediaCodecWrapper by codec {
        override fun configure(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
            format.setInteger(MediaFormat.KEY_PROFILE, profile)
            codec.configure(format, surface, crypto, flags)
        }
    }

    private companion object {
        val H264 = VideoCodecMimeType.H264
        const val KEY_FRAME_SECONDS = 3600 // The receiver asks for one when it needs it

        fun color(c: MediaCodecInfo, wanted: IntArray): Int? = MediaCodecUtils.selectColorFormat(wanted, c.getCapabilitiesForType(H264.mimeType()))

        fun baseline(c: MediaCodecInfo): Int? {
            val known = c.getCapabilitiesForType(H264.mimeType()).profileLevels.map { it.profile }
            return listOf(CodecProfileLevel.AVCProfileBaseline, CodecProfileLevel.AVCProfileConstrainedBaseline).firstOrNull { it in known }
        }
    }
}
