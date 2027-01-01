import CoreGraphics
import Foundation
import NavigatorKit

// parity: search.live-games
/// Draws a game's art: the two teams' colors as they flow around each other
/// (`MatchupGround`), with fine grain and each team's crest on its side.
// one picture that is drawn once: a row that scrolls has no grain, shadows or clips to work out on every frame.
enum LiveGameDrawing {

    /// A crest that is ready to draw.
    struct Crest: Sendable {
        let image: CGImage
        /// Only its shape, in white and in black, for a line around it.
        let shape, shade: CGImage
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
            // the colors are multiplied by the alpha, so white is the alpha itself.
            for at in stride(from: 0, to: count, by: 4) { (bytes[at], bytes[at + 1], bytes[at + 2]) = (bytes[at + 3], bytes[at + 3], bytes[at + 3]) }
            guard let shape = context.makeImage() else { return nil }
            for at in stride(from: 0, to: count, by: 4) { (bytes[at], bytes[at + 1], bytes[at + 2]) = (0, 0, 0) }
            guard let shade = context.makeImage() else { return nil }
            (self.image, self.shape, self.shade, self.read) = (image, shape, shade, read)
        }
    }

    /// Only the colors, small, to be shown larger while the crests load.
    static func ground(_ tile: MatchupTile, _ shape: MatchupGround.Shape, isDark: Bool) -> CGImage? { picture(MatchupGround(tile, shape, isDark: isDark)) }

    /// Without its crest, a side is only its colors.
    static func image(_ tile: MatchupTile, _ shape: MatchupGround.Shape, isDark: Bool, crests: [Crest?], portraits: [CGImage]? = nil, size: CGSize, scale: CGFloat, hasBar: Bool = false) -> CGImage? {
        let ground = MatchupGround(tile, shape, isDark: isDark), width = Int((size.width * scale).rounded()), height = Int((size.height * scale).rounded())
        guard let context = context(width, height), let colors = picture(ground) else { return nil }
        context.interpolationQuality = .high
        context.draw(colors, in: CGRect(x: 0, y: 0, width: width, height: height))
        grain(context, width, height, amount: isDark ? 20 : 13, size: shape == .tile ? 1 : max(1, Int((scale * 0.67).rounded())))
        // from the top, as the screen counts.
        context.translateBy(x: 0, y: size.height * scale)
        context.scaleBy(x: scale, y: -scale)
        if let portraits, portraits.count == 2 {
            let layout = Shoulders(size)
            for (side, half) in [tile.leading, tile.trailing].enumerated() {
                let rect = layout.portrait(side)
                context.saveGState()
                context.setShadow(offset: CGSize(width: 0, height: -rect.height * 0.02 * scale), blur: rect.height * 0.03 * scale,
                                  color: CGColor(red: 0.039, green: 0.008, blue: 0.098, alpha: 0.376))
                if half.portrait?.mirrored(leading: side == 0) == true {
                    context.translateBy(x: 2 * rect.midX, y: 0)
                    context.scaleBy(x: -1, y: 1)
                }
                place(portraits[side], rect, in: context)
                context.restoreGState()
            }
            if shape == .tile, let tint = CGGradient(colorsSpace: space,
                colors: [CGColor(red: 0.024, green: 0.020, blue: 0.082, alpha: 0),
                         CGColor(red: 0.008, green: 0.012, blue: 0.067, alpha: 0.54)] as CFArray, locations: nil) {
                context.drawLinearGradient(tint, start: CGPoint(x: 0, y: size.height * 0.6), end: CGPoint(x: 0, y: size.height), options: [])
            }
            if hasBar, let image = context.makeImage(),
               let soft = ImagePipeline.progressivelyBlurred(image, layers: ArtworkQuality.resume.layers, size: size) {
                place(soft, CGRect(origin: .zero, size: size), in: context)
            }
            // The flags stay sharp and unmirrored above the soft shoulders.
            for (side, crest) in crests.enumerated() {
                if let crest { shoulderFlag(crest, layout.flag(side), scale, context) }
            }
            return context.makeImage()
        }
        for (side, half) in [tile.leading, tile.trailing].enumerated() {
            guard let crest = crests[side] else { continue }
            let spot = spot(side, shape, size, hasBar: hasBar)
            sign(crest, half, on: ground, at: spot.center, tall: spot.tall, size, scale: scale, in: context)
        }
        guard hasBar, let art = context.makeImage() else { return context.makeImage() }
        // the blur of a continue watching card, which has the same bar.
        return ImagePipeline.progressivelyBlurred(art, layers: ArtworkQuality.resume.layers, size: size)
    }

    // parity: search.tennis-portraits
    /// A centered 16:9 composition also fits a taller program sheet.
    struct Shoulders {
        let unit: CGFloat
        let center: CGPoint

        init(_ size: CGSize) {
            unit = min(size.width / 112, size.height / 63)
            center = CGPoint(x: size.width / 2, y: size.height / 2)
        }

        func portrait(_ side: Int) -> CGRect {
            let x = center.x + (side == 0 ? -22.4 : 22.4) * unit
            return CGRect(x: x - 31.5 * unit, y: center.y - 31.5 * unit, width: 63 * unit, height: 63 * unit)
        }

        func flag(_ side: Int) -> CGRect {
            let x = center.x + (side == 0 ? -40 : 40) * unit, height = 16 * unit * 2 / 3
            return CGRect(x: x - 8 * unit, y: center.y + 10.5 * unit - height / 2, width: 16 * unit, height: height)
        }
    }

    /// Do not trim the transparent margin. The eye line and headroom depend on it.
    static func isPortrait(_ image: CGImage) -> Bool {
        guard image.width == 252, image.height == 252, let probe = context(252, 252), let data = probe.data else { return false }
        probe.draw(image, in: CGRect(x: 0, y: 0, width: 252, height: 252))
        let pixels = data.assumingMemoryBound(to: UInt8.self)
        return pixels[(100 * 252 + 126) * 4 + 3] > 120 && pixels[(249 * 252 + 126) * 4 + 3] < 20
    }

    private static func shoulderFlag(_ crest: Crest, _ frame: CGRect, _ scale: CGFloat, _ context: CGContext) {
        let read = crest.read, radius = frame.width * 0.085
        let path = CGPath(roundedRect: frame, cornerWidth: radius, cornerHeight: radius, transform: nil)
        let w = frame.width / max(read.width - 0.044, 0.01), h = frame.height / max(read.height - 0.046, 0.01)
        let imageFrame = CGRect(x: frame.minX - (read.left + 0.022) * w, y: frame.minY - (read.top + 0.023) * h, width: w, height: h)
        context.saveGState()
        context.setShadow(offset: CGSize(width: 0, height: -frame.width * 0.055 * scale), blur: frame.width * 0.15 * scale,
                          color: CGColor(gray: 0.04, alpha: 0.6))
        context.beginTransparencyLayer(auxiliaryInfo: nil)
        context.addPath(path)
        context.clip()
        place(crest.image, imageFrame, in: context)
        context.addPath(path)
        context.setStrokeColor(CGColor(gray: 1, alpha: 0.29))
        context.setLineWidth(frame.width * 0.038)
        context.strokePath()
        context.endTransparencyLayer()
        context.restoreGState()
    }

    private static func picture(_ ground: MatchupGround) -> CGImage? {
        guard let context = context(ground.width, ground.height), let data = context.data else { return nil }
        data.copyMemory(from: ground.pixels, byteCount: ground.pixels.count)
        return context.makeImage()
    }

    /// `size` is how many pixels wide one grain is.
    private static func grain(_ context: CGContext, _ width: Int, _ height: Int, amount: Double, size: Int) {
        guard let data = context.data else { return }
        let bytes = data.bindMemory(to: UInt8.self, capacity: width * height * 4)
        for y in 0..<height {
            for x in 0..<width {
                let at = (y * width + x) * 4, alpha = Int(bytes[at + 3])
                guard alpha > 0 else { continue }
                let change = Int((MatchupGround.grain(x / size, y / size) * amount * Double(alpha) / 255).rounded())
                // a color is multiplied by its alpha, so it cannot be more than that.
                for part in at..<at + 3 { bytes[part] = UInt8(min(alpha, max(0, Int(bytes[part]) + change))) }
            }
        }
    }

    /// Where a side's crest is, or its letters, and how high. Over a progress bar it is higher and a little smaller.
    static func spot(_ side: Int, _ shape: MatchupGround.Shape, _ size: CGSize, hasBar: Bool = false) -> (center: CGPoint, tall: CGFloat) {
        // the crests of a wide sheet stay together in its middle.
        let wide = min(size.width, size.height * 1.45), turn: CGFloat = side == 0 ? -1 : 1
        return switch shape {
        case .tile: (CGPoint(x: size.width * (0.5 + 0.245 * turn), y: size.height / 2 - (hasBar ? LiveTileBar.lift : 0)), min(hasBar ? LiveTileBar.tallest(size.height) : size.height * 0.68, size.width * 0.38))
        case .sheet: (CGPoint(x: size.width / 2 + wide * 0.193 * turn, y: size.height * 0.485), wide * 0.296)
        }
    }

    private static func sign(_ crest: Crest, _ half: MatchupTile.Half, on ground: MatchupGround, at center: CGPoint, tall: CGFloat, _ size: CGSize, scale: CGFloat, in context: CGContext) {
        // a flag is a full block of color, so it looks as large as a crest when it is smaller. a wide crest is low and has the room beside it.
        let room = half.isFlag ? CGSize(width: tall * 0.98, height: tall * 0.72) : CGSize(width: tall * 1.12, height: tall)
        let frame = whole(crest, fitting: room, at: center)
        context.saveGState()
        // a shadow is in pixels from the bottom, whatever the context's own scale is.
        context.setShadow(offset: CGSize(width: 0, height: -tall * 0.035 * scale), blur: tall * 0.11 * scale, color: CGColor(gray: 0, alpha: 0.37))
        context.beginTransparencyLayer(auxiliaryInfo: nil)
        // the flags' files have a dark line around them, so a little of each side is cut off.
        let flag = ink(crest, in: frame).insetBy(dx: tall * 0.02, dy: tall * 0.02), round = tall * 0.09
        let behind = ground.color(center.x / size.width, center.y / size.height)
        if half.isFlag {
            context.addPath(CGPath(roundedRect: flag, cornerWidth: round, cornerHeight: round, transform: nil))
            context.clip()
        } else if crest.read.needsLine(on: behind) {
            let line = max(0.7, tall * 0.016)
            for step in 0..<16 {
                let turn = Double(step) / 16 * 2 * .pi
                place(MatchupCrest.isLight(behind) ? crest.shade : crest.shape, frame.offsetBy(dx: line * cos(turn), dy: line * sin(turn)), in: context)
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
        let across = wide * read.width, down = high * read.height
        // a round crest fills the room and a long one does not, so the round one is held back until they look as large.
        let scale = min(room.width / across, room.height / down, room.height * 0.95 / (across * down).squareRoot())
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

    private static func context(_ width: Int, _ height: Int) -> CGContext? {
        CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    }
}
