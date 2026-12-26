import UIKit

/// Scene delegate for non-interactive external displays (USB-C / HDMI / AirPlay).
/// Connected on demand during playback via `UISceneAccessory` on iOS 27+.
final class ExternalDisplaySceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?

    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        guard let windowScene = scene as? UIWindowScene else { return }
        let rootVC = ExternalDisplayViewController()
        let window = UIWindow(windowScene: windowScene)
        window.backgroundColor = .black
        window.rootViewController = rootVC
        window.makeKeyAndVisible()
        self.window = window
        ExternalDisplayController.shared.sceneDidConnect(windowScene: windowScene, window: window, rootViewController: rootVC)
    }

    func sceneDidDisconnect(_ scene: UIScene) {
        guard let windowScene = scene as? UIWindowScene else { return }
        ExternalDisplayController.shared.sceneDidDisconnect(windowScene: windowScene)
        window?.isHidden = true
        window = nil
    }
}

/// Phone-side placeholder displayed beneath Nuvio's player controls while video plays on an external screen.
final class ExternalDisplayPlaceholderView: UIView {
    private let blurredBackdropView: UIImageView = {
        let iv = UIImageView()
        iv.contentMode = .scaleAspectFill
        iv.clipsToBounds = true
        iv.alpha = 0
        return iv
    }()

    private let blurOverlayView: UIVisualEffectView = {
        let v = UIVisualEffectView(effect: UIBlurEffect(style: .systemChromeMaterialDark))
        v.alpha = 0
        return v
    }()

    private let dimOverlayView: UIView = {
        let v = UIView()
        v.backgroundColor = UIColor.black.withAlphaComponent(0.45)
        return v
    }()

    private let posterImageView: UIImageView = {
        let iv = UIImageView()
        iv.contentMode = .scaleAspectFill
        iv.clipsToBounds = true
        iv.layer.cornerRadius = 12
        iv.layer.borderWidth = 1
        iv.layer.borderColor = UIColor.white.withAlphaComponent(0.14).cgColor
        iv.isHidden = true
        return iv
    }()

    private let fallbackIconView: UIImageView = {
        let iv = UIImageView(image: UIImage(systemName: "tv"))
        iv.tintColor = UIColor.white.withAlphaComponent(0.75)
        iv.contentMode = .scaleAspectFit
        return iv
    }()

    private let titleLabel: UILabel = {
        let l = UILabel()
        l.textColor = .white
        l.font = .preferredFont(forTextStyle: .headline)
        l.textAlignment = .center
        l.numberOfLines = 2
        l.isHidden = true
        return l
    }()

    private let subtitleLabel: UILabel = {
        let l = UILabel()
        l.textColor = UIColor.white.withAlphaComponent(0.7)
        l.font = .preferredFont(forTextStyle: .subheadline)
        l.textAlignment = .center
        l.numberOfLines = 1
        l.isHidden = true
        return l
    }()

    private let statusStack: UIStackView = {
        let icon = UIImageView(image: UIImage(systemName: "tv"))
        icon.tintColor = UIColor.white.withAlphaComponent(0.65)
        icon.contentMode = .scaleAspectFit
        icon.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            icon.widthAnchor.constraint(equalToConstant: 16),
            icon.heightAnchor.constraint(equalToConstant: 16),
        ])

        let label = UILabel()
        label.text = "Playing on External Display"
        label.textColor = UIColor.white.withAlphaComponent(0.65)
        label.font = .preferredFont(forTextStyle: .footnote)

        let row = UIStackView(arrangedSubviews: [icon, label])
        row.axis = .horizontal
        row.alignment = .center
        row.spacing = 6
        return row
    }()

    private var posterAspectConstraint: NSLayoutConstraint?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        isUserInteractionEnabled = false
        isHidden = true
        clipsToBounds = true

        [blurredBackdropView, blurOverlayView, dimOverlayView].forEach {
            $0.translatesAutoresizingMaskIntoConstraints = false
            addSubview($0)
            NSLayoutConstraint.activate([
                $0.topAnchor.constraint(equalTo: topAnchor),
                $0.bottomAnchor.constraint(equalTo: bottomAnchor),
                $0.leadingAnchor.constraint(equalTo: leadingAnchor),
                $0.trailingAnchor.constraint(equalTo: trailingAnchor),
            ])
        }

        let contentStack = UIStackView(arrangedSubviews: [
            posterImageView,
            fallbackIconView,
            titleLabel,
            subtitleLabel,
            statusStack,
        ])
        contentStack.axis = .vertical
        contentStack.alignment = .center
        contentStack.spacing = 8
        contentStack.setCustomSpacing(14, after: posterImageView)
        contentStack.setCustomSpacing(14, after: fallbackIconView)
        contentStack.setCustomSpacing(4, after: titleLabel)
        contentStack.setCustomSpacing(10, after: subtitleLabel)
        contentStack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(contentStack)

        posterImageView.translatesAutoresizingMaskIntoConstraints = false
        fallbackIconView.translatesAutoresizingMaskIntoConstraints = false

        let preferredPosterHeight = posterImageView.heightAnchor.constraint(equalTo: heightAnchor, multiplier: 0.44)
        preferredPosterHeight.priority = .defaultHigh
        let maxPosterHeight = posterImageView.heightAnchor.constraint(lessThanOrEqualToConstant: 220)
        let maxPosterWidth = posterImageView.widthAnchor.constraint(lessThanOrEqualTo: widthAnchor, multiplier: 0.55)
        let aspect = posterImageView.widthAnchor.constraint(equalTo: posterImageView.heightAnchor, multiplier: 2.0 / 3.0)
        aspect.priority = .required
        posterAspectConstraint = aspect

        NSLayoutConstraint.activate([
            fallbackIconView.widthAnchor.constraint(equalToConstant: 48),
            fallbackIconView.heightAnchor.constraint(equalToConstant: 48),
            preferredPosterHeight,
            maxPosterHeight,
            maxPosterWidth,
            aspect,
            contentStack.centerXAnchor.constraint(equalTo: safeAreaLayoutGuide.centerXAnchor),
            contentStack.centerYAnchor.constraint(equalTo: safeAreaLayoutGuide.centerYAnchor),
            contentStack.leadingAnchor.constraint(greaterThanOrEqualTo: safeAreaLayoutGuide.leadingAnchor, constant: 24),
            contentStack.trailingAnchor.constraint(lessThanOrEqualTo: safeAreaLayoutGuide.trailingAnchor, constant: -24),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func updateMetadata(title: String?, subtitle: String?, artwork: UIImage?) {
        let trimmedTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        titleLabel.text = trimmedTitle
        titleLabel.isHidden = trimmedTitle.isEmpty

        let trimmedSubtitle = subtitle?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        subtitleLabel.text = trimmedSubtitle
        subtitleLabel.isHidden = trimmedSubtitle.isEmpty

        if let artwork, artwork.size.height > 0 {
            let ratio = max(0.5, min(2.0, artwork.size.width / artwork.size.height))
            posterAspectConstraint?.isActive = false
            let nextAspect = posterImageView.widthAnchor.constraint(equalTo: posterImageView.heightAnchor, multiplier: ratio)
            nextAspect.priority = .required
            nextAspect.isActive = true
            posterAspectConstraint = nextAspect

            posterImageView.image = artwork
            posterImageView.isHidden = false
            fallbackIconView.isHidden = true
            blurredBackdropView.image = artwork
            UIView.animate(withDuration: 0.25) {
                self.blurredBackdropView.alpha = 0.7
                self.blurOverlayView.alpha = 0.85
            }
        } else {
            posterImageView.image = nil
            posterImageView.isHidden = true
            fallbackIconView.isHidden = false
            blurredBackdropView.image = nil
            blurredBackdropView.alpha = 0
            blurOverlayView.alpha = 0
        }
    }
}

/// Full-screen container displayed on the external screen while playback is active.
final class ExternalDisplayViewController: UIViewController {
    var onLayoutChanged: (() -> Void)?

    private let backdropImageView: UIImageView = {
        let iv = UIImageView()
        iv.contentMode = .scaleAspectFill
        iv.clipsToBounds = true
        iv.alpha = 0
        return iv
    }()

    private let scrimView: UIView = {
        let v = UIView()
        v.backgroundColor = UIColor.black.withAlphaComponent(0.55)
        v.alpha = 0
        return v
    }()

    private let spinner: UIActivityIndicatorView = {
        let s = UIActivityIndicatorView(style: .large)
        s.color = .white
        s.hidesWhenStopped = true
        return s
    }()

    private var showingLoading = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        view.layer.masksToBounds = true

        [backdropImageView, scrimView, spinner].forEach {
            $0.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview($0)
        }
        NSLayoutConstraint.activate([
            backdropImageView.topAnchor.constraint(equalTo: view.topAnchor),
            backdropImageView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            backdropImageView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            backdropImageView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scrimView.topAnchor.constraint(equalTo: view.topAnchor),
            scrimView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            scrimView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scrimView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        onLayoutChanged?()
    }

    func hostMetalLayer(_ metalLayer: MetalLayer) {
        loadViewIfNeeded()
        if metalLayer.superlayer !== view.layer {
            metalLayer.removeFromSuperlayer()
            view.layer.insertSublayer(metalLayer, at: 0)
        }
    }

    func setArtwork(_ image: UIImage?) {
        loadViewIfNeeded()
        backdropImageView.image = image
        let targetAlpha: CGFloat = (showingLoading && image != nil) ? 1.0 : 0.0
        UIView.animate(withDuration: 0.25) {
            self.backdropImageView.alpha = targetAlpha
            self.scrimView.alpha = targetAlpha
        }
    }

    func setLoading(_ loading: Bool) {
        loadViewIfNeeded()
        guard loading != showingLoading else { return }
        showingLoading = loading
        if loading {
            spinner.startAnimating()
        }
        UIView.animate(withDuration: 0.25) {
            let overlayAlpha: CGFloat = loading ? 1.0 : 0.0
            self.backdropImageView.alpha = self.backdropImageView.image != nil ? overlayAlpha : 0.0
            self.scrimView.alpha = self.backdropImageView.image != nil ? overlayAlpha : 0.0
            self.spinner.alpha = overlayAlpha
        } completion: { _ in
            if !self.showingLoading {
                self.spinner.stopAnimating()
            }
        }
    }
}

/// Coordinates moving `MPVPlayerViewController`'s `MetalLayer` onto an external display
/// during playback while leaving system screen mirroring unchanged outside the player.
@MainActor
final class ExternalDisplayController {
    static let shared = ExternalDisplayController()

    private weak var player: MPVPlayerViewController?
    private weak var metalLayer: MetalLayer?

    private weak var connectedScene: UIWindowScene?
    private var externalWindow: UIWindow?
    private var externalViewController: ExternalDisplayViewController?

    private var sceneAccessoryRegistration: AnyObject?
    private var legacyScreenObservers: [NSObjectProtocol] = []

    private var currentTitle: String?
    private var currentSubtitle: String?
    private var loadedArtworkUrl: String?
    private var loadedArtwork: UIImage?
    private var artworkTask: URLSessionDataTask?

    nonisolated private static let volumeOverrideKey = "nuvio_external_display_volume_override"
    nonisolated private static let volumePercentKey = "nuvio_external_display_volume_percent"

    nonisolated static var isVolumeOverrideEnabled: Bool {
        UserDefaults.standard.bool(forKey: volumeOverrideKey)
    }

    nonisolated static var volumePercent: Int {
        guard UserDefaults.standard.object(forKey: volumePercentKey) != nil else { return 100 }
        return max(0, min(100, UserDefaults.standard.integer(forKey: volumePercentKey)))
    }

    nonisolated static func setVolumeOverride(enabled: Bool, volumePercent: Int) {
        let clamped = max(0, min(100, volumePercent))
        UserDefaults.standard.set(enabled, forKey: volumeOverrideKey)
        UserDefaults.standard.set(clamped, forKey: volumePercentKey)
        Task { @MainActor in
            ExternalDisplayController.shared.applyAudioVolumeToPlayer()
        }
    }

    func applyAudioVolumeToPlayer() {
        guard let player else { return }
        if isHosting(player), Self.isVolumeOverrideEnabled {
            player.setSoftwareVolume(Double(Self.volumePercent))
        } else {
            player.setSoftwareVolume(100)
        }
    }

    private init() {}

    func isHosting(_ candidate: MPVPlayerViewController) -> Bool {
        player === candidate && externalViewController != nil && metalLayer?.superlayer === externalViewController?.view.layer
    }

    func attachPlayer(_ player: MPVPlayerViewController, metalLayer: MetalLayer) {
        if let existing = self.player, existing !== player {
            detachPlayer(existing)
        }
        self.player = player
        self.metalLayer = metalLayer

        if #available(iOS 27.0, *) {
            if sceneAccessoryRegistration == nil {
                let config = UISceneConfiguration(name: nil)
                config.delegateClass = ExternalDisplaySceneDelegate.self
                let accessory = UISceneAccessory.externalNonInteractive(sceneConfiguration: config)
                let registration = player.registerSceneAccessory(accessory)
                registration.isEnabled = true
                sceneAccessoryRegistration = registration
            }
        } else {
            startLegacyExternalScreenSupport()
        }

        if externalViewController != nil {
            routeVideoToExternalDisplay()
        }
    }

    func detachPlayer(_ player: MPVPlayerViewController) {
        guard self.player === player else { return }
        let hadExternalOutput = isHosting(player)

        if let metalLayer {
            restoreVideoToPlayer(player, metalLayer: metalLayer)
        }

        if #available(iOS 27.0, *) {
            if let registration = sceneAccessoryRegistration as? UISceneAccessoryRegistration {
                player.unregisterSceneAccessory(registration)
            }
            sceneAccessoryRegistration = nil
        } else {
            stopLegacyScreenMonitoring()
            disconnectLegacyScreen()
        }

        artworkTask?.cancel()
        artworkTask = nil
        self.player = nil
        self.metalLayer = nil

        if hadExternalOutput {
            player.externalDisplayStateDidChange(active: false)
        }
    }

    func sceneDidConnect(
        windowScene: UIWindowScene,
        window: UIWindow,
        rootViewController: ExternalDisplayViewController
    ) {
        connectedScene = windowScene
        externalWindow = window
        externalViewController = rootViewController
        rootViewController.onLayoutChanged = { [weak self] in
            self?.player?.externalDisplayLayoutDidChange()
        }
        if player != nil {
            routeVideoToExternalDisplay()
        }
    }

    func sceneDidDisconnect(windowScene: UIWindowScene) {
        guard connectedScene === windowScene else { return }
        connectedScene = nil
        externalWindow = nil
        externalViewController = nil
        if let player, let metalLayer {
            restoreVideoToPlayer(player, metalLayer: metalLayer)
            player.externalDisplayStateDidChange(active: false)
        }
    }

    func externalSurfaceMetrics(for candidate: MPVPlayerViewController) -> (bounds: CGRect, scale: CGFloat)? {
        guard isHosting(candidate), let hostVC = externalViewController else { return nil }
        let bounds = hostVC.view.bounds
        guard bounds.width > 1, bounds.height > 1 else { return nil }
        let scale = hostVC.view.window?.screen.nativeScale
            ?? connectedScene?.screen.nativeScale
            ?? hostVC.traitCollection.displayScale
        return (CGRect(origin: .zero, size: bounds.size), max(scale, 1.0))
    }

    func updateMetadata(title: String?, subtitle: String?, artworkUrl: String?, for candidate: MPVPlayerViewController) {
        guard player === candidate else { return }
        currentTitle = title
        currentSubtitle = subtitle

        if artworkUrl != loadedArtworkUrl {
            loadedArtworkUrl = artworkUrl
            loadedArtwork = nil
            artworkTask?.cancel()
            artworkTask = nil

            if let artworkUrl, let url = URL(string: artworkUrl) {
                let task = URLSession.shared.dataTask(with: url) { [weak self] data, _, _ in
                    guard let data, let image = UIImage(data: data) else { return }
                    Task { @MainActor [weak self] in
                        guard let self, self.loadedArtworkUrl == artworkUrl else { return }
                        self.loadedArtwork = image
                        self.syncMetadataToViews()
                    }
                }
                artworkTask = task
                task.resume()
            }
        }
        syncMetadataToViews()
    }

    func updateLoadingState(_ isLoading: Bool, for candidate: MPVPlayerViewController) {
        guard isHosting(candidate) else { return }
        externalViewController?.setLoading(isLoading)
    }

    private func syncMetadataToViews() {
        player?.updateExternalDisplayPlaceholder(title: currentTitle, subtitle: currentSubtitle, artwork: loadedArtwork)
        externalViewController?.setArtwork(loadedArtwork)
    }

    private func routeVideoToExternalDisplay() {
        guard let player, let metalLayer, let hostVC = externalViewController else { return }
        hostVC.hostMetalLayer(metalLayer)
        syncMetadataToViews()
        hostVC.setLoading(player.isPlayerLoading)
        player.externalDisplayStateDidChange(active: true)
    }

    private func restoreVideoToPlayer(_ player: MPVPlayerViewController, metalLayer: MetalLayer) {
        guard player.isViewLoaded else { return }
        if metalLayer.superlayer !== player.view.layer {
            metalLayer.removeFromSuperlayer()
            player.attachInlineMetalLayer(metalLayer)
        }
    }

    // MARK: - iOS 16–26 Fallback

    private func startLegacyExternalScreenSupport() {
        guard legacyScreenObservers.isEmpty else { return }
        let center = NotificationCenter.default
        let connectName = Notification.Name("UIScreenDidConnectNotification")
        let disconnectName = Notification.Name("UIScreenDidDisconnectNotification")

        legacyScreenObservers.append(
            center.addObserver(forName: connectName, object: nil, queue: .main) { [weak self] note in
                guard let screen = note.object as? UIScreen else { return }
                Task { @MainActor in self?.connectLegacyScreen(screen) }
            }
        )
        legacyScreenObservers.append(
            center.addObserver(forName: disconnectName, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.disconnectLegacyScreen() }
            }
        )

        if externalViewController == nil, let screen = legacyExternalScreen() {
            connectLegacyScreen(screen)
        }
    }

    private func stopLegacyScreenMonitoring() {
        legacyScreenObservers.forEach { NotificationCenter.default.removeObserver($0) }
        legacyScreenObservers.removeAll()
    }

    private func legacyExternalScreen() -> UIScreen? {
        guard let screens = UIScreen.perform(NSSelectorFromString("screens"))?.takeUnretainedValue() as? [UIScreen] else {
            return nil
        }
        return screens.first { $0 != UIScreen.main }
    }

    private func connectLegacyScreen(_ screen: UIScreen) {
        guard screen != UIScreen.main else { return }
        let rootVC = ExternalDisplayViewController()
        let window = UIWindow(frame: screen.bounds)
        window.setValue(screen, forKey: "screen")
        window.backgroundColor = .black
        window.rootViewController = rootVC
        window.isHidden = false
        externalWindow = window
        externalViewController = rootVC
        rootVC.onLayoutChanged = { [weak self] in
            self?.player?.externalDisplayLayoutDidChange()
        }
        routeVideoToExternalDisplay()
    }

    private func disconnectLegacyScreen() {
        guard connectedScene == nil, externalWindow != nil else { return }
        externalWindow?.isHidden = true
        externalWindow = nil
        externalViewController = nil
        if let player, let metalLayer {
            restoreVideoToPlayer(player, metalLayer: metalLayer)
            player.externalDisplayStateDidChange(active: false)
        }
    }
}
