import XCTest
@testable import Nuvio

final class CastSourceTests: XCTestCase {
    private let video = "https://example.org/episode.mp4?signature=abc%2F123"

    func testPreservesSignedURLsAndIdentifiesPlaylists() {
        let source = CastSource(video, audio: nil, headers: [:], options: "")
        XCTAssertEqual(source?.url.absoluteString, video)
        XCTAssertEqual(source?.contentType, "video/mp4")
        let playlist = CastSource("http://media.example.org/live.M3U8?x=1", audio: "", headers: [:], options: "")
        XCTAssertEqual(playlist?.contentType, "application/x-mpegURL")
    }

    func testRejectsDeviceOnlyAndCredentialedSources() {
        for url in ["file:///movie.mp4", "http://localhost/a", "http://127.0.0.2/a",
                    "http://[::1]/a", "https://user:pass@example.org/a", "magnet:?xt=test"] {
            XCTAssertNil(CastSource(url, audio: nil, headers: [:], options: ""), url)
        }
        XCTAssertNil(CastSource(video, audio: nil, headers: ["Authorization": "test"], options: ""))
        XCTAssertNil(CastSource(video, audio: video, headers: [:], options: ""))
        XCTAssertNil(CastSource(video, audio: nil, headers: [:], options: "key=value"))
    }
}
