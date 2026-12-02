package com.spatialremoteassist.app.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expert's video: about 720p, high bitrate from the first second, audio untouched. */
class VideoQualityTest {
    private val offer = listOf(
        "v=0", "o=- 1 2 IN IP4 127.0.0.1", "s=-", "t=0 0",
        "m=audio 9 UDP/TLS/RTP/SAVPF 111", "c=IN IP4 0.0.0.0",
        "a=rtpmap:111 opus/48000/2", "a=fmtp:111 minptime=10;useinbandfec=1",
        "m=video 9 UDP/TLS/RTP/SAVPF 96 97 98 99 100", "c=IN IP4 0.0.0.0",
        "a=rtpmap:96 VP8/90000",
        "a=rtpmap:97 rtx/90000", "a=fmtp:97 apt=96",
        "a=rtpmap:98 H264/90000", "a=fmtp:98 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f",
        "a=rtpmap:99 VP9/90000", "a=fmtp:99 profile-id=0;x-google-max-bitrate=200",
        "a=rtpmap:100 red/90000",
    ).joinToString("\r\n") + "\r\n"

    @Test
    fun `video codecs get high start, min and max bitrates and audio is left alone`() {
        val out = VideoQuality.munge(offer)
        val lines = out.split("\r\n")
        assertTrue(out.endsWith("\r\n"))
        assertTrue(lines.contains("a=fmtp:96 x-google-start-bitrate=1500;x-google-min-bitrate=300;x-google-max-bitrate=4000"))
        assertTrue(lines.any { it.startsWith("a=fmtp:98 level-asymmetry-allowed=1") && it.endsWith(";x-google-start-bitrate=1500;x-google-min-bitrate=300;x-google-max-bitrate=4000") })
        // An existing low cap is replaced, not kept beside the new one.
        val vp9 = lines.single { it.startsWith("a=fmtp:99") }
        assertFalse(vp9.contains("max-bitrate=200"))
        assertTrue(vp9.contains("x-google-max-bitrate=4000"))
        // Retransmission and redundancy streams aren't codecs: untouched.
        assertTrue(lines.contains("a=fmtp:97 apt=96"))
        assertFalse(lines.any { it.startsWith("a=fmtp:100") })
        assertEquals("a=fmtp:111 minptime=10;useinbandfec=1", lines.single { it.startsWith("a=fmtp:111") })
        // A bandwidth line only in the video section.
        val video = lines.indexOfFirst { it.startsWith("m=video") }
        assertEquals("b=AS:4000", lines[video + 2])
        assertEquals(1, lines.count { it.startsWith("b=") })
        // Doing it twice changes nothing more.
        assertEquals(out, VideoQuality.munge(out))
    }

    @Test
    fun `the stream is about 720p and never bigger than the screen`() {
        val phone = VideoQuality.streamWidth(1080, 2340)
        assertTrue(phone in 620..680)
        val tablet = VideoQuality.streamWidth(2560, 1600)
        assertTrue(tablet in 1180..1240)
        assertEquals(480, VideoQuality.streamWidth(480, 800))
    }
}
