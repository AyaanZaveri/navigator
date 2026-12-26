import Foundation

/// What a stream's picture is.
public struct PlayerVideoFacts: Codable, Equatable, Sendable {
    public var width: Int
    public var height: Int
    public var frameRate: Double?
    /// The rate comes from the pictures themselves, not from what the stream says about them.
    public var isCounted: Bool

    public init(width: Int, height: Int, frameRate: Double? = nil, isCounted: Bool = false) {
        self.width = width
        self.height = height
        self.frameRate = frameRate
        self.isCounted = isCounted
    }

    /// The size and the counted rate are both known, so another look has nothing to add.
    public var isMeasured: Bool { isCounted && frameRate != nil }

    /// Such as "1080p · 60 fps". 4K goes by width, since a wide film has fewer lines.
    public var label: String {
        let size = width >= 3840 || height >= 2160 ? "4K" : "\(height)p"
        guard let frameRate, frameRate >= 1 else { return size }
        return "\(size) · \(Int(frameRate.rounded())) fps"
    }

    /// These facts after another look at the same stream.
    // a player says what the stream claims, so it never replaces a count of the same picture.
    public func updated(with next: Self) -> Self {
        guard width == next.width, height == next.height, !next.isCounted else { return next }
        return isMeasured || next.frameRate == nil ? self : next
    }
}
