package tv.vega.tv.data.warp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WarpProbeTest {
    @Test fun recognizesHlsUrls() {
        assertTrue(isHlsUrl("https://cdn.example.com/master.m3u8?token=abc"))
        assertTrue(isHlsUrl("https://cdn.example.com/MASTER.M3U8"))
        assertFalse(isHlsUrl("https://cdn.example.com/movie.mp4"))
        assertFalse(isHlsUrl("https://cdn.example.com/stream?id=1"))
    }

    @Test fun mediaPlaylistPicksFirstSegmentNotThePlaylist() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg-000.ts
            #EXTINF:6.0,
            seg-001.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertEquals(
            HlsProbeTarget("https://cdn.example.com/show/seg-000.ts", playlist = false),
            nextHlsProbeTarget("https://cdn.example.com/show/index.m3u8?t=1", playlist),
        )
    }

    @Test fun masterPlaylistPicksHighestBandwidthVariant() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            1080p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            720p/index.m3u8
        """.trimIndent()
        assertEquals(
            HlsProbeTarget("https://cdn.example.com/master/1080p/index.m3u8", playlist = true),
            nextHlsProbeTarget("https://cdn.example.com/master/master.m3u8", playlist),
        )
    }

    @Test fun resolvesRootRelativeAndAbsoluteUris() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=100
            /root/variant.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900
            https://other.example.com/variant.m3u8
        """.trimIndent()
        assertEquals(
            HlsProbeTarget("https://other.example.com/variant.m3u8", playlist = true),
            nextHlsProbeTarget("https://cdn.example.com/a/b/master.m3u8", playlist),
        )
        assertEquals(
            HlsProbeTarget("https://cdn.example.com/root/variant.m3u8", playlist = true),
            nextHlsProbeTarget(
                "https://cdn.example.com/a/b/master.m3u8",
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100\n/root/variant.m3u8\n",
            ),
        )
    }

    @Test fun fmp4InitSegmentIsUsedWhenThereIsNoExtinfYet() {
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-TARGETDURATION:4
        """.trimIndent()
        assertEquals(
            HlsProbeTarget("https://cdn.example.com/vod/init.mp4", playlist = false),
            nextHlsProbeTarget("https://cdn.example.com/vod/master.m3u8", playlist),
        )
    }

    @Test fun segmentWinsOverInitMapWhenBothExist() {
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            chunk-000.m4s
        """.trimIndent()
        assertEquals(
            HlsProbeTarget("https://cdn.example.com/vod/chunk-000.m4s", playlist = false),
            nextHlsProbeTarget("https://cdn.example.com/vod/master.m3u8", playlist),
        )
    }

    @Test fun bareSegmentListAndBadInputs() {
        assertEquals(
            HlsProbeTarget("https://cdn.example.com/live/seg.ts", playlist = false),
            nextHlsProbeTarget("https://cdn.example.com/live/index.m3u8", "seg.ts\n"),
        )
        assertNull(nextHlsProbeTarget("https://cdn.example.com/live/index.m3u8", "#EXTM3U\n"))
        assertNull(nextHlsProbeTarget("not a url", "seg.ts\n"))
    }
}
