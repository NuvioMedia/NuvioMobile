import Foundation
import UIKit
import CoreVideo
import Metal
import QuartzCore

class MetalLayer: CAMetalLayer {
    weak var pictureInPictureSink: PlayerPictureInPictureController?
    private let pictureInPictureLock = NSLock()
    private var consumesVideo = false
    private var presentationGeneration: UInt = 0
    private var presentationObserver: (generation: UInt, callback: (TimeInterval) -> Void)?

    private func performLayerMutationOnMain(_ mutation: @escaping (MetalLayer) -> Void) {
        if Thread.isMainThread {
            mutation(self)
        } else {
            // mpv's vo pthread has no CFRunLoop; mutating CALayer/CAMetalLayer presentation
            // properties on it opens an implicit thread-local CA::Transaction that remains
            // uncommitted until _pthread_tsd_cleanup -> CA::Transaction::release_thread runs
            // during vo_destroy, committing the window's CAContext off the main thread while
            // thread 0 is blocked in pthread_join. Never use DispatchQueue.main.sync here
            // because the vo thread holds the mpv core lock and would deadlock against
            // main-thread mpv property reads/writes.
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                CATransaction.begin()
                CATransaction.setDisableActions(true)
                mutation(self)
                CATransaction.commit()
            }
        }
    }

    func observeNextPresentedDrawable(_ callback: @escaping (TimeInterval) -> Void) {
        pictureInPictureLock.lock()
        presentationGeneration &+= 1
        presentationObserver = (presentationGeneration, callback)
        pictureInPictureLock.unlock()
    }

    func cancelPresentationObserver() {
        pictureInPictureLock.lock()
        presentationGeneration &+= 1
        presentationObserver = nil
        pictureInPictureLock.unlock()
    }

    override func nextDrawable() -> CAMetalDrawable? {
        pictureInPictureLock.lock()
        let generation = presentationObserver?.generation
        pictureInPictureLock.unlock()
        // Return the same drawable that MoltenVK would normally acquire.
        let drawable = super.nextDrawable()
        guard let drawable, let generation else { return drawable }
        pictureInPictureLock.lock()
        let observer = presentationObserver?.generation == generation ? presentationObserver : nil
        if observer != nil { presentationObserver = nil }
        pictureInPictureLock.unlock()
        if let observer {
            let notify: (TimeInterval) -> Void = { [weak self] time in
                DispatchQueue.main.async { [weak self] in
                    guard let self else { return }
                    self.pictureInPictureLock.lock()
                    let current = self.presentationGeneration == generation
                    self.pictureInPictureLock.unlock()
                    if current { observer.callback(time) }
                }
            }
#if targetEnvironment(simulator)
            notify(CACurrentMediaTime())
#else
            drawable.addPresentedHandler { notify($0.presentedTime) }
#endif
        }
        return drawable
    }

    @objc var nuvioPiPConsumesVideo: Bool {
        get {
            pictureInPictureLock.lock()
            defer { pictureInPictureLock.unlock() }
            return consumesVideo
        }
        set {
            pictureInPictureLock.lock()
            consumesVideo = newValue
            pictureInPictureLock.unlock()
        }
    }

    @objc func nuvioEnqueuePiPFrame(_ pixelBuffer: CVPixelBuffer, presentationTime: Double, isPictureInPictureFrame: Bool) {
        pictureInPictureSink?.submit(pixelBuffer, pts: presentationTime, isPictureInPictureFrame: isPictureInPictureFrame)
    }

    override var device: (any MTLDevice)? {
        get { super.device }
        set {
            if Thread.isMainThread {
                if (super.device as AnyObject?) !== (newValue as AnyObject?) {
                    super.device = newValue
                }
            } else if (super.device as AnyObject?) !== (newValue as AnyObject?) {
                performLayerMutationOnMain { $0.device = newValue }
            }
        }
    }

    override var drawableSize: CGSize {
        get { super.drawableSize }
        set {
            guard Int(newValue.width) > 1 && Int(newValue.height) > 1 else { return }
            if Thread.isMainThread {
                if super.drawableSize != newValue {
                    super.drawableSize = newValue
                }
            } else if super.drawableSize != newValue {
                performLayerMutationOnMain { $0.drawableSize = newValue }
            }
        }
    }

    override var framebufferOnly: Bool {
        get { super.framebufferOnly }
        set {
            guard super.framebufferOnly != newValue else { return }
            super.framebufferOnly = newValue
        }
    }

    override var maximumDrawableCount: Int {
        get { super.maximumDrawableCount }
        set {
            guard super.maximumDrawableCount != newValue else { return }
            super.maximumDrawableCount = newValue
        }
    }

    override var pixelFormat: MTLPixelFormat {
        get { super.pixelFormat }
        set {
            guard super.pixelFormat != newValue else { return }
            super.pixelFormat = newValue
        }
    }

    override var minificationFilter: CALayerContentsFilter {
        get { super.minificationFilter }
        set {
            if Thread.isMainThread {
                if super.minificationFilter != newValue {
                    super.minificationFilter = newValue
                }
            } else {
                performLayerMutationOnMain { $0.minificationFilter = newValue }
            }
        }
    }

    override var magnificationFilter: CALayerContentsFilter {
        get { super.magnificationFilter }
        set {
            if Thread.isMainThread {
                if super.magnificationFilter != newValue {
                    super.magnificationFilter = newValue
                }
            } else {
                performLayerMutationOnMain { $0.magnificationFilter = newValue }
            }
        }
    }

    override var contentsGravity: CALayerContentsGravity {
        get { super.contentsGravity }
        set {
            if Thread.isMainThread {
                if super.contentsGravity != newValue {
                    super.contentsGravity = newValue
                }
            } else {
                performLayerMutationOnMain { $0.contentsGravity = newValue }
            }
        }
    }

    override var isOpaque: Bool {
        get { super.isOpaque }
        set {
            if Thread.isMainThread {
                if super.isOpaque != newValue {
                    super.isOpaque = newValue
                }
            } else {
                performLayerMutationOnMain { $0.isOpaque = newValue }
            }
        }
    }

    override var colorspace: CGColorSpace? {
        get { super.colorspace }
        set {
            if Thread.isMainThread {
                if super.colorspace != newValue {
                    super.colorspace = newValue
                }
            } else {
                performLayerMutationOnMain { $0.colorspace = newValue }
            }
        }
    }

    override var wantsExtendedDynamicRangeContent: Bool {
        get { super.wantsExtendedDynamicRangeContent }
        set {
            if Thread.isMainThread {
                if super.wantsExtendedDynamicRangeContent != newValue {
                    super.wantsExtendedDynamicRangeContent = newValue
                }
            } else {
                performLayerMutationOnMain { $0.wantsExtendedDynamicRangeContent = newValue }
            }
        }
    }

    override func setNeedsDisplay() {
        if Thread.isMainThread {
            super.setNeedsDisplay()
        } else {
            performLayerMutationOnMain { $0.setNeedsDisplay() }
        }
    }

    override func setNeedsDisplay(_ r: CGRect) {
        if Thread.isMainThread {
            super.setNeedsDisplay(r)
        } else {
            performLayerMutationOnMain { $0.setNeedsDisplay(r) }
        }
    }
}
