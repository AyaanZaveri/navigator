import Foundation
import NavigatorPlayerCore
import Testing

struct HLSOutlineTests {
    private let base = URL(string: "https://tv.test/live/1.m3u8?token=a")!

    @Test func theLargestVersionWins() throws {
        let outline = try #require(HLSOutline("""
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=640x360,FRAME-RATE=30.000
        low/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=6000000,CODECS="avc1.640028,mp4a.40.2",RESOLUTION=1920x1080,FRAME-RATE=59.940
        /high/index.m3u8
        """, at: base))
        let best = try #require(outline.best)
        #expect(best.url.absoluteString == "https://tv.test/high/index.m3u8")
        #expect(best.width == 1920 && best.height == 1080)
        #expect(best.frameRate == 59.94)
        #expect(outline.segment == nil)
    }

    @Test func aPlainPlaylistGivesItsNewestSegment() throws {
        let outline = try #require(HLSOutline("#EXTM3U\r\n#EXTINF:8.0,\r\n/hls/1.ts\r\n#EXTINF:8.0,\r\n/hls/2.ts?k=1\r\n", at: base))
        #expect(outline.best == nil)
        #expect(outline.segment?.absoluteString == "https://tv.test/hls/2.ts?k=1")
    }

    @Test func aSegmentThatNeedsMoreIsNoUse() {
        for tag in ["#EXT-X-MAP:URI=\"init.mp4\"", "#EXT-X-KEY:METHOD=AES-128,URI=\"key\""] {
            let outline = HLSOutline("#EXTM3U\n\(tag)\n#EXTINF:4,\n1.m4s", at: base)
            #expect(outline != nil && outline?.segment == nil)
        }
        #expect(HLSOutline("#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\n1.ts", at: base)?.segment != nil)
        #expect(HLSOutline("<html></html>", at: base) == nil)
    }
}
