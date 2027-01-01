import GoogleCast
import UIKit

struct CastSource {
    let url: URL
    let contentType: String

    init?(_ address: String, audio: String?, headers: [String: String], options: String) {
        // The default receiver fetches the URL itself. Signed URLs are passed through, but headers stay local.
        guard headers.isEmpty, options.isEmpty, audio?.isEmpty != false,
              let url = URL(string: address), let host = url.host?.lowercased(),
              ["http", "https"].contains(url.scheme?.lowercased()),
              !host.isEmpty, !host.hasPrefix("127."), !["localhost", "localhost.", "[::1]", "::1", "0.0.0.0"].contains(host),
              url.user == nil, url.password == nil else { return nil }
        self.url = url
        switch url.pathExtension.lowercased() {
        case "m3u8": contentType = "application/x-mpegURL"
        case "mpd": contentType = "application/dash+xml"
        case "webm": contentType = "video/webm"
        case "mkv": contentType = "video/x-matroska"
        case "mp4", "m4v", "": contentType = "video/mp4"
        default: return nil
        }
    }
}

final class CastPlayback: NSObject, GCKSessionManagerListener, GCKRequestDelegate, GCKRemoteMediaClientListener {
    private weak var player: MPVPlayerViewController?
    private var manager: GCKSessionManager { GCKCastContext.sharedInstance().sessionManager }
    private var pending: GCKRequest?
    private var selected: CastSource?
    private var lastPosition: Int64 = 0
    private var wasPlaying = false
    private(set) var remote: GCKRemoteMediaClient?

    init(player: MPVPlayerViewController) {
        self.player = player
    }

    static func configure() {
        let criteria = GCKDiscoveryCriteria(applicationID: kGCKDefaultMediaReceiverApplicationID)
        let options = GCKCastOptions(discoveryCriteria: criteria)
        options.startDiscoveryAfterFirstTapOnCastButton = true
        GCKCastContext.setSharedInstanceWith(options)
        GCKCastContext.sharedInstance().useDefaultExpandedMediaControls = true
    }

    func present(source: CastSource?) {
        let context = GCKCastContext.sharedInstance()
        if remote != nil {
            context.presentDefaultExpandedMediaControls()
            return
        }
        guard pending == nil else { return }
        guard let source else {
            showError("This stream requires local playback. Choose a direct HTTP or HTTPS video.")
            return
        }
        selected = source
        manager.add(self)
        if let session = manager.currentCastSession, session.connectionState == .connected {
            load(session)
        } else {
            // Compose renders our button, so there is no GCKUICastButton tap to start discovery.
            context.discoveryManager.startDiscovery()
            context.presentCastDialog()
        }
    }

    func sessionManager(_ sessionManager: GCKSessionManager, didStart session: GCKSession) {
        load(session)
    }

    private func load(_ session: GCKSession) {
        guard let source = selected, let player, pending == nil, remote == nil,
              let client = session.remoteMediaClient else { return }
        let metadata = GCKMediaMetadata(metadataType: .movie)
        metadata.setString(player.castTitle, forKey: kGCKMetadataKeyTitle)
        let media = GCKMediaInformationBuilder(contentURL: source.url)
        media.streamType = .buffered
        media.contentType = source.contentType
        media.metadata = metadata
        let request = GCKMediaLoadRequestDataBuilder()
        request.mediaInformation = media.build()
        lastPosition = max(0, player.positionMs)
        request.startTime = Double(lastPosition) / 1000
        request.autoplay = true
        pending = client.loadMedia(with: request.build())
        pending?.delegate = self
    }

    func requestDidComplete(_ request: GCKRequest) {
        guard request === pending, let player,
              let client = manager.currentCastSession?.remoteMediaClient else { return }
        pending = nil
        wasPlaying = player.isPlayerPlaying
        player.pausePlayback()
        remote = client
        client.add(self)
        GCKCastContext.sharedInstance().presentDefaultExpandedMediaControls()
    }

    func request(_ request: GCKRequest, didFailWithError error: GCKError) {
        if request === pending { failed() }
    }

    func request(_ request: GCKRequest, didAbortWith abortReason: GCKRequestAbortReason) {
        if request === pending { failed() }
    }

    func sessionManager(_ sessionManager: GCKSessionManager, didFailToStart session: GCKSession, withError error: Error) {
        failed()
    }

    func sessionManager(_ sessionManager: GCKSessionManager, didEnd session: GCKSession, withError error: Error?) {
        finish()
    }

    func remoteMediaClient(_ client: GCKRemoteMediaClient, didUpdate mediaStatus: GCKMediaStatus?) {
        guard client === remote, let status = mediaStatus else { return }
        if status.playerState == .playing { wasPlaying = true }
        if status.playerState == .paused { wasPlaying = false }
        if status.playerState == .idle {
            if status.idleReason == .error {
                failed()
            } else {
                if status.idleReason == .finished { lastPosition = player?.durationMs ?? lastPosition }
                wasPlaying = false
                finish()
            }
        } else if let url = status.mediaInformation?.contentURL, url != selected?.url {
            wasPlaying = false
            finish()
        }
    }

    var positionMs: Int64? {
        guard let remote else { return nil }
        let seconds = remote.approximateStreamPosition()
        if seconds.isFinite && seconds >= 0 && seconds < Double(Int64.max) / 1000 {
            lastPosition = Int64(seconds * 1000)
        }
        return lastPosition
    }

    func seek(to milliseconds: Int64) {
        let options = GCKMediaSeekOptions()
        options.interval = Double(max(0, milliseconds)) / 1000
        remote?.seek(with: options)
    }

    private func finish() {
        let resume = remote != nil
        reset(stopPlayback: false)
        guard resume else { return }
        player?.seekToMs(lastPosition)
        if wasPlaying { player?.playPlayback() }
    }

    func reset(stopPlayback: Bool = true) {
        guard selected != nil else { return }
        manager.remove(self)
        pending?.delegate = nil
        pending?.cancel()
        pending = nil
        remote?.remove(self)
        if stopPlayback, let remote, let url = remote.mediaStatus?.mediaInformation?.contentURL,
           url == selected?.url {
            remote.stop()
        }
        remote = nil
        selected = nil
    }

    private func failed() {
        finish()
        showError("The receiver could not play this stream. Try another source.")
    }

    private func showError(_ message: String) {
        guard var host = player?.viewIfLoaded?.window?.rootViewController else { return }
        while let next = host.presentedViewController { host = next }
        let alert = UIAlertController(title: "Google Cast", message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default))
        host.present(alert, animated: true)
    }
}
