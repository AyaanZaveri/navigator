// macOS 14+. swiftc -O portrait.swift -o portrait && ./portrait INPUT.jpg OUTPUT.png
// The caller converts the square PNG to WebP without trimming the transparent margins.
// The only value sent to stdout is yaw in radians. The app decides which slot to mirror.
import CoreImage
import Foundation
import ImageIO
import UniformTypeIdentifiers
import Vision

enum Rejection: Error {
    case invalidImage, ambiguousFace, missingLandmarks, poorMask, clippedHead, missingShoulders, rendering
}

// A second face nearly as large can be another player in a doubles or presentation photo.
func dominantFace(_ faces: [CGRect]) throws -> CGRect {
    let sorted = faces.sorted { $0.width > $1.width }
    guard let first = sorted.first, first.width > 0, first.height > 0,
          sorted.dropFirst().allSatisfy({ $0.width < first.width * 0.65 }) else {
        throw Rejection.ambiguousFace
    }
    return first
}

// Vision face boxes use a lower-left origin, while the pixel buffer begins at the top.
// Require 2/3 coverage of the entire grid, including background. A competing instance
// across a substantial part of the face can indicate an occlusion.
func person(in box: CGRect, width: Int, height: Int, sample: (Int, Int) -> Int) throws -> Int {
    var votes = [Int: Int](), center = [Int: Int]()
    for row in 1...9 {
        let y = Int(((1 - box.maxY + CGFloat(row) * box.height / 10) * CGFloat(height)).rounded(.down))
        for column in 1...9 {
            let x = Int(((box.minX + CGFloat(column) * box.width / 10) * CGFloat(width)).rounded(.down))
            guard (0..<width).contains(x), (0..<height).contains(y) else { continue }
            let id = sample(x, y)
            guard id > 0 else { continue }
            votes[id, default: 0] += 1
            if (3...7).contains(column), (3...7).contains(row) { center[id, default: 0] += 1 }
        }
    }
    guard let best = votes.max(by: { $0.value < $1.value }), best.value >= 54,
          center[best.key, default: 0] >= 21, votes.values.reduce(0, +) - best.value <= 18 else { throw Rejection.poorMask }
    return best.key
}

func person(in box: CGRect, mask: CVPixelBuffer) throws -> Int {
    guard CVPixelBufferGetPixelFormatType(mask) == kCVPixelFormatType_OneComponent8,
          CVPixelBufferLockBaseAddress(mask, .readOnly) == kCVReturnSuccess else { throw Rejection.poorMask }
    defer { CVPixelBufferUnlockBaseAddress(mask, .readOnly) }
    guard let pixels = CVPixelBufferGetBaseAddress(mask)?.assumingMemoryBound(to: UInt8.self) else {
        throw Rejection.poorMask
    }
    let stride = CVPixelBufferGetBytesPerRow(mask)
    return try person(in: box, width: CVPixelBufferGetWidth(mask), height: CVPixelBufferGetHeight(mask)) {
        Int(pixels[$1 * stride + $0])
    }
}

func smooth(_ value: Double) -> Double {
    let t = min(1, max(0, value))
    return t * t * (3 - 2 * t)
}

// Shoulder fade in tile coordinates, independent of face size and headroom.
func fade(_ y: Double) -> Double {
    if y <= 0.52 { return 1 }
    if y <= 0.63 { return 1 - (y - 0.52) / 0.11 / 15 }
    if y <= 0.81 { return (14 - 10 * (y - 0.63) / 0.18) / 15 }
    return max(0, (0.93 - y) / 0.12 * 4 / 15)
}

func canvas(_ width: Int, _ height: Int) throws -> CGContext {
    guard let image = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
                                bytesPerRow: width * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { throw Rejection.rendering }
    return image
}

// Multiply all four channels together so translucent edges keep their original color.
func attenuate(_ pixels: UnsafeMutablePointer<UInt8>, _ offset: Int, _ factor: Double) {
    for i in offset..<(offset + 4) { pixels[i] = UInt8((Double(pixels[i]) * factor).rounded()) }
}

func shoulders(_ image: CGImage) throws -> CGImage {
    let w = image.width, h = image.height
    let crop = try canvas(w, h)
    crop.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
    let rgba = crop.data!.assumingMemoryBound(to: UInt8.self)
    func alpha(_ x: Int, _ y: Int) -> UInt8 { rgba[(y * w + x) * 4 + 3] }
    let unit = Double(w) / 2.72, eye = 1.59 * unit
    // Find the connected hair or cap above the eyes. Ignore loose mask fragments.
    var top = Int(eye), center = w / 2
    let radius = w * 15 / 100
    for y in stride(from: top, through: 0, by: -1) {
        var count = 0, sum = 0
        for x in (center - radius)..<(center + radius) where alpha(x, y) > 120 {
            count += 1
            sum += x
        }
        if Double(count) < Double(w) * 0.046 { break }
        // Follow an off-center cap or bun as it narrows above the forehead.
        center = min(w * 65 / 100, max(w * 35 / 100, sum / count))
        top = y
    }
    let crown = (eye - Double(top)) / unit
    guard top > 0, crown >= 0.3 else { throw Rejection.clippedHead }
    func visible(_ x: Int) -> Bool { (0..<h).lazy.filter { alpha(x, $0) > 127 }.prefix(6).count == 6 }
    var left = 0, right = w - 1
    while left < w * 23 / 100 && !visible(left) { left += 1 }
    while right > w * 77 / 100 && !visible(right) { right -= 1 }
    guard let bottom = (Int(eye + 0.9 * unit)..<h).reversed().first(where: { y in
        (0..<w).lazy.filter { alpha($0, y) > 127 }.prefix(6).count == 6
    }) else { throw Rejection.missingShoulders }
    // When a spectator bleeds into the mask above the crown, bring the taper
    // closer to that temple only. Leave clean edges and cap visors alone.
    let above = max(0, top - Int(0.12 * unit))
    let strayLeft = (0..<(w / 2)).contains { alpha($0, above) > 127 }
    let strayRight = ((w / 2)..<w).contains { alpha($0, above) > 127 }
    for y in 0..<h {
        let belowEyes = (Double(y) - eye) / unit
        let halfWidth = 1.16 + max(0, belowEyes - 0.42) * 0.27
        let hair = smooth(Double(y - top) / (0.10 * unit) + 0.85)
        let base = hair * smooth(Double(bottom - y) / (0.55 * unit))
        for x in 0..<w {
            let distance = Double(abs(x - w / 2)) / unit
            let stray = x < w / 2 ? strayLeft : strayRight
            let temple = stray ? smooth((0.75 + max(0, belowEyes) - distance) / 0.22) : 1
            let edge = temple * smooth((halfWidth - distance) / 0.42)
            let side = smooth(Double(min(x - left, right - x)) / (0.29 * unit))
            attenuate(rgba, (y * w + x) * 4, base * edge * side)
        }
    }

    // At 112 × 63 each half is 56 wide. Keep at least 6.1% clear above a cap.
    let target = 0.41 * 56.0 / 63.0
    let size = min(target, 0.385 / max(crown, 0.5))
    let line = max(0.344 + (target - 0.32) * 0.46, 0.061 + size * crown)
    let n = 252
    let width = size * 2.72 * Double(n), height = width * Double(h) / Double(w)
    let y = (line - 1.59 * size) * Double(n)
    let square = try canvas(n, n)
    guard let cutout = crop.makeImage() else { throw Rejection.rendering }
    square.interpolationQuality = .high
    square.draw(cutout, in: CGRect(x: (Double(n) - width) / 2, y: Double(n) - y - height, width: width, height: height))
    let pixels = square.data!.assumingMemoryBound(to: UInt8.self)
    for row in 0..<n {
        let factor = fade((Double(row) + 0.5) / Double(n))
        for x in 0..<n { attenuate(pixels, (row * n + x) * 4, factor) }
    }
    guard let portrait = square.makeImage() else { throw Rejection.rendering }
    return portrait
}

@available(macOS 14, *)
func portrait(_ url: URL) throws -> (CGImage, Double) {
    // Bound the source before decoding. Give Vision the original file so it can
    // handle its color profile, and apply the same EXIF orientation to both images.
    guard let file = CGImageSourceCreateWithURL(url as CFURL, nil),
          let info = CGImageSourceCopyPropertiesAtIndex(file, 0, nil) as? [CFString: Any],
          let width = info[kCGImagePropertyPixelWidth] as? Int, (1...2048).contains(width),
          let height = info[kCGImagePropertyPixelHeight] as? Int, (1...2048).contains(height),
          let orientation = CGImagePropertyOrientation(rawValue: info[kCGImagePropertyOrientation] as? UInt32 ?? 1),
          let image = CIImage(contentsOf: url, options: [.applyOrientationProperty: false]) else {
        throw Rejection.invalidImage
    }
    let handler = VNImageRequestHandler(url: url, orientation: orientation)
    let faces = VNDetectFaceLandmarksRequest()
    let instances = VNGeneratePersonInstanceMaskRequest()
    let matte = VNGeneratePersonSegmentationRequest()
    matte.qualityLevel = .accurate
    try handler.perform([faces, instances, matte])
    let found = faces.results ?? []
    let box = try dominantFace(found.map(\.boundingBox))
    let source = image.oriented(orientation)
    let w = source.extent.width, h = source.extent.height, fw = box.width * w
    // Vision represents a profile as Float(π/2), which rounds slightly above Double.pi/2.
    guard let face = found.first(where: { $0.boundingBox == box }), face.confidence >= 0.8, fw >= 60,
          let yaw = face.yaw?.doubleValue, abs(yaw) <= Double(Float(Double.pi / 2)),
          let left = face.landmarks?.leftEye, let right = face.landmarks?.rightEye,
          left.pointCount > 0, right.pointCount > 0 else { throw Rejection.missingLandmarks }
    // A sideways image with missing or incorrect EXIF would place the eyes on a vertical line.
    if let roll = face.roll?.doubleValue, abs(roll) > Double.pi / 4 { throw Rejection.missingLandmarks }
    let eyes = left.normalizedPoints + right.normalizedPoints
    let eye = (box.minY + box.height * eyes.reduce(CGFloat.zero) { $0 + $1.y } / CGFloat(eyes.count)) * h
    guard (h - eye) / fw > 0.45 else { throw Rejection.clippedHead }
    guard let mask = instances.results?.first, let matte = matte.results?.first else { throw Rejection.poorMask }
    let id = try person(in: box, mask: mask.instanceMask)
    guard mask.allInstances.contains(id) else { throw Rejection.poorMask }
    let selected = try mask.generateScaledMaskForImage(forInstances: IndexSet(integer: id), from: handler)
    func scaled(_ buffer: CVPixelBuffer) -> CIImage {
        let mask = CIImage(cvPixelBuffer: buffer)
        return mask.transformed(by: CGAffineTransform(scaleX: w / mask.extent.width, y: h / mask.extent.height))
            .cropped(to: source.extent)
    }
    let combined = scaled(selected).applyingFilter("CIMinimumCompositing", parameters: [
        kCIInputBackgroundImageKey: scaled(matte.pixelBuffer)
    ])
    let cutout = source.applyingFilter("CIBlendWithMask", parameters: [
        kCIInputMaskImageKey: combined, kCIInputBackgroundImageKey: CIImage(color: .clear)
    ])
    // The top is 1.59 face widths above the eyes and the bottom is 1.95 below.
    let scale = 280 / (2.72 * fw)
    let frame = cutout.transformed(by: CGAffineTransform(a: scale, b: 0, c: 0, d: scale,
        tx: 140 - box.midX * w * scale, ty: (1.95 * fw - eye) * scale))
    let rect = CGRect(x: 0, y: 0, width: 280, height: (3.54 * fw * scale).rounded())
    guard let crop = CIContext().createCGImage(frame, from: rect) else { throw Rejection.rendering }
    return (try shoulders(crop), yaw)
}

#if PORTRAIT_TESTS
// swiftc -D PORTRAIT_TESTS portrait.swift -o test-portrait && ./test-portrait
let bounds = CGRect(x: 0, y: 0, width: 1, height: 1)
let bystander = CGRect(x: 0, y: 0, width: 0.4, height: 0.4)
let peer = CGRect(x: 0, y: 0, width: 0.8, height: 0.8)
precondition((try? dominantFace([bystander, bounds])) == bounds)
precondition((try? dominantFace([bounds, peer])) == nil)
precondition((try? dominantFace([])) == nil)
func winner(_ sample: (Int, Int) -> Int) -> Int? {
    try? person(in: bounds, width: 10, height: 10, sample: sample)
}
precondition(winner { x, _ in x < 8 ? 3 : 2 } == 3)
precondition(winner { x, _ in x < 6 ? 1 : 0 } == nil)
precondition(winner { x, _ in x == 5 ? 2 : 1 } == nil)
precondition(winner { _, _ in 0 } == nil)
let upperLeft = CGRect(x: 0, y: 0.5, width: 0.5, height: 0.5)
let oriented = try person(in: upperLeft, width: 100, height: 80) { x, y in x < 50 && y < 40 ? 7 : 8 }
precondition(oriented == 7)
precondition(fade(0.52) == 1 && fade(0.81) < 0.27 && fade(0.93) == 0)
#else
do {
    guard #available(macOS 14, *), CommandLine.arguments.count == 3 else {
        throw Rejection.invalidImage
    }
    let (image, yaw) = try portrait(URL(fileURLWithPath: CommandLine.arguments[1]))
    let url = URL(fileURLWithPath: CommandLine.arguments[2])
    guard let output = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil) else {
        throw Rejection.rendering
    }
    CGImageDestinationAddImage(output, image, nil)
    guard CGImageDestinationFinalize(output) else { throw Rejection.rendering }
    // The feed records yaw in the inclusive range -1.57 ... 1.57.
    print(min(1.57, max(-1.57, yaw)))
} catch {
    FileHandle.standardError.write(Data("portrait: \(error)\n".utf8))
    exit(1)
}
#endif
