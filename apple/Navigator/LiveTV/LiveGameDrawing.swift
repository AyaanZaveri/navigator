import CoreGraphics
import Foundation
import NavigatorKit

// parity: search.live-games
/// Draws a game's art: two grounds that meet on a slant, each with its
/// team's crest and a giant, faint copy of the crest behind it.
// one picture that is drawn once: a row that scrolls has no blend modes, shadows or clips to work out on every frame.
enum LiveGameDrawing {
    /// How far the slant leans, as a share of the height. It is the same angle in every shape.
    private static let lean = 0.178
    /// The most of the height, and of the width, that a crest takes.
    private static let crestHeight = 0.68, crestWidth = 0.38

    /// A crest that is ready to draw.
    struct Crest: Sendable {
        let image: CGImage
        /// The same in gray, for the copy behind it.
        let gray: CGImage
        /// Only its shape, in white, for a line around it.
        let shape: CGImage
        let read: MatchupCrest

        /// Nil for a picture with nothing on it.
        init?(_ source: CGImage) {
            // enough for the largest art on an iPad, and little to read.
            let scale = min(1, 512 / Double(max(source.width, source.height)))
            let width = max(1, Int(Double(source.width) * scale)), height = max(1, Int(Double(source.height) * scale))
            guard let context = LiveGameDrawing.context(width, height) else { return nil }
            context.interpolationQuality = .high
            context.draw(source, in: CGRect(x: 0, y: 0, width: width, height: height))
            guard let image = context.makeImage(), let data = context.data else { return nil }
            let count = width * height * 4, bytes = UnsafeMutableRawBufferPointer(start: data, count: count)
            guard let read = MatchupCrest(pixels: Array(bytes), width: width, height: height) else { return nil }
            for at in stride(from: 0, to: count, by: 4) {
                let gray = (Int(bytes[at]) * 54 + Int(bytes[at + 1]) * 183 + Int(bytes[at + 2]) * 19) >> 8
                (bytes[at], bytes[at + 1], bytes[at + 2]) = (UInt8(gray), UInt8(gray), UInt8(gray))
            }
            guard let gray = context.makeImage() else { return nil }
            // the colors are multiplied by the alpha, so white is the alpha itself.
            for at in stride(from: 0, to: count, by: 4) { (bytes[at], bytes[at + 1], bytes[at + 2]) = (bytes[at + 3], bytes[at + 3], bytes[at + 3]) }
            guard let shape = context.makeImage() else { return nil }
            (self.image, self.gray, self.shape, self.read) = (image, gray, shape, read)
        }
    }

    static func image(_ tile: MatchupTile, crests: [Crest?], size: CGSize, scale: CGFloat) -> CGImage? {
        guard let context = context(Int((size.width * scale).rounded()), Int((size.height * scale).rounded())) else { return nil }
        // from the top, as the screen counts.
        context.translateBy(x: 0, y: size.height * scale)
        context.scaleBy(x: scale, y: -scale)
        draw(tile, crests: crests, size: size, scale: scale, in: context)
        return context.makeImage()
    }

    /// Draws in a context that counts from the top. Without its crest, a side is only its ground.
    static func draw(_ tile: MatchupTile, crests: [Crest?], size: CGSize, scale: CGFloat = 1, in context: CGContext) {
        let halves = [tile.leading, tile.trailing]
        for (side, half) in halves.enumerated() {
            context.saveGState()
            // the first side runs under the other, or the smooth edges of two clips leave a dark hair between them.
            context.addPath(side == 1 ? trailing(size) : CGPath(rect: CGRect(origin: .zero, size: size), transform: nil))
            context.clip()
            context.setFillColor(color(half.ground))
            context.fill(CGRect(origin: .zero, size: size))
            light(half.glow, at: CGPoint(x: side == 0 ? 0.08 : 0.92, y: side == 0 ? -0.1 : 1.1), reach: CGSize(width: 0.75, height: 1.1), size, in: context)
            // the shadow at the seam keeps two teams in blue apart.
            light(half.shade, at: CGPoint(x: 0.5, y: 0.5), reach: CGSize(width: 0.42, height: 1.2), size, in: context)
            if let crest = crests[side] {
                echo(crest, side: side, size, in: context)
                sign(crest, half, side: side, size, scale: scale, in: context)
            }
            context.restoreGState()
        }
    }

    private static func trailing(_ size: CGSize) -> CGPath {
        let path = CGMutablePath(), middle = size.width / 2, lean = size.height * lean
        path.addLines(between: [CGPoint(x: middle + lean, y: 0), CGPoint(x: size.width, y: 0), CGPoint(x: size.width, y: size.height), CGPoint(x: middle - lean, y: size.height)])
        path.closeSubpath()
        return path
    }

    /// A soft oval of light. `center` and `reach` are shares of the size.
    private static func light(_ rgb: LogoTile.RGB, at center: CGPoint, reach: CGSize, _ size: CGSize, in context: CGContext) {
        // eased, or the light has an edge where it ends.
        let steps = (0...6).map { Double($0) / 6 }, full = color(rgb)
        guard let gradient = CGGradient(colorsSpace: space, colors: steps.compactMap { full.copy(alpha: pow(1 - $0, 1.6)) } as CFArray, locations: steps.map { CGFloat($0) })
        else { return }
        context.saveGState()
        context.translateBy(x: center.x * size.width, y: center.y * size.height)
        context.scaleBy(x: reach.width * size.width, y: reach.height * size.height)
        context.drawRadialGradient(gradient, startCenter: .zero, startRadius: 0, endCenter: .zero, endRadius: 1, options: [])
        context.restoreGState()
    }

    /// The crest far larger than its side and in the ground's own color.
    private static func echo(_ crest: Crest, side: Int, _ size: CGSize, in context: CGContext) {
        let room = size.height * 2.3
        context.saveGState()
        context.translateBy(x: size.width * (side == 0 ? 0.12 : 0.88), y: size.height / 2)
        context.rotate(by: -12 * .pi / 180)
        context.setBlendMode(.overlay)
        context.setAlpha(0.34)
        place(crest.gray, whole(crest, fitting: CGSize(width: room, height: room), at: .zero), in: context)
        context.restoreGState()
    }

    private static func sign(_ crest: Crest, _ half: MatchupTile.Half, side: Int, _ size: CGSize, scale: CGFloat, in context: CGContext) {
        let tall = min(size.height * crestHeight, size.width * crestWidth), center = CGPoint(x: size.width * (side == 0 ? 0.255 : 0.745), y: size.height / 2)
        // a flag is a full block of color, so it looks as large as a crest when it is smaller. a wide crest is low and has the room beside it.
        let room = half.isFlag ? CGSize(width: tall * 0.98, height: tall * 0.72) : CGSize(width: tall * 1.08, height: tall)
        let frame = whole(crest, fitting: room, at: center)
        context.saveGState()
        // a shadow is in pixels from the bottom, whatever the context's own scale is.
        context.setShadow(offset: CGSize(width: 0, height: -size.height * 0.02 * scale), blur: size.height * 0.06 * scale, color: CGColor(gray: 0, alpha: 0.42))
        context.beginTransparencyLayer(auxiliaryInfo: nil)
        // the flags' files have a dark line around them, so a little of each side is cut off.
        let flag = ink(crest, in: frame).insetBy(dx: tall * 0.02, dy: tall * 0.02), round = tall * 0.09
        if half.isFlag {
            context.addPath(CGPath(roundedRect: flag, cornerWidth: round, cornerHeight: round, transform: nil))
            context.clip()
        } else if crest.read.needsLine(on: half.ground) {
            let line = max(0.7, size.height * 0.011)
            for step in 0..<16 {
                let turn = Double(step) / 16 * 2 * .pi
                place(crest.shape, frame.offsetBy(dx: line * cos(turn), dy: line * sin(turn)), in: context)
            }
        }
        place(crest.image, frame, in: context)
        if half.isFlag {
            // a red flag on red still ends somewhere. half of the line is outside the clip.
            context.addPath(CGPath(roundedRect: flag, cornerWidth: round, cornerHeight: round, transform: nil))
            context.setStrokeColor(CGColor(gray: 1, alpha: 0.28))
            context.setLineWidth(2 / scale)
            context.strokePath()
        }
        context.endTransparencyLayer()
        context.restoreGState()
    }

    /// Where the whole picture goes so that the drawn part of it fits the room. The files have margins of any size.
    private static func whole(_ crest: Crest, fitting room: CGSize, at center: CGPoint) -> CGRect {
        let read = crest.read, wide = Double(crest.image.width), high = Double(crest.image.height)
        let scale = min(room.width / (wide * read.width), room.height / (high * read.height))
        return CGRect(x: center.x - (read.left + read.width / 2) * wide * scale, y: center.y - (read.top + read.height / 2) * high * scale,
                      width: wide * scale, height: high * scale)
    }

    private static func ink(_ crest: Crest, in frame: CGRect) -> CGRect {
        CGRect(x: frame.minX + crest.read.left * frame.width, y: frame.minY + crest.read.top * frame.height,
               width: crest.read.width * frame.width, height: crest.read.height * frame.height)
    }

    private static func place(_ image: CGImage, _ frame: CGRect, in context: CGContext) {
        context.saveGState()
        context.interpolationQuality = .high
        context.translateBy(x: frame.minX, y: frame.maxY)
        context.scaleBy(x: 1, y: -1)
        context.draw(image, in: CGRect(origin: .zero, size: frame.size))
        context.restoreGState()
    }

    private static let space = CGColorSpace(name: CGColorSpace.sRGB)!

    private static func color(_ rgb: LogoTile.RGB) -> CGColor {
        CGColor(srgbRed: Double(rgb.red) / 255, green: Double(rgb.green) / 255, blue: Double(rgb.blue) / 255, alpha: 1)
    }

    private static func context(_ width: Int, _ height: Int) -> CGContext? {
        CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    }
}
