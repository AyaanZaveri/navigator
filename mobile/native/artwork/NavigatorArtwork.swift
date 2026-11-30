import Accelerate
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

#if canImport(ExpoModulesCore)
internal import ExpoModulesCore

/// One native, background-rendered artwork bitmap for all of the app's blur surfaces.
final class NavigatorArtwork: Module {
  private let renderQueue = DispatchQueue(label: "app.navigator.artwork-render", qos: .userInitiated)

  func definition() -> ModuleDefinition {
    Name("NavigatorArtwork")

    AsyncFunction("render") { (sourcePath: String, specJSON: String, cacheKey: String, bypassCache: Bool) -> [String: Any] in
      try NavigatorArtworkRenderer.render(
        sourcePath: sourcePath,
        specJSON: specJSON,
        cacheKey: cacheKey,
        bypassCache: bypassCache
      )
    }.runOnQueue(renderQueue)
  }
}
#endif

enum NavigatorArtworkRenderer {
  struct Layer: Decodable {
    let sigma: Double
    let start: Double
    let end: Double
    let saturation: Double
  }

  struct Spec: Decodable {
    let width: Int
    let height: Int
    let imageEnd: Double
    let positionX: Double
    let positionY: Double
    let layers: [Layer]
    let sequential: Bool
    let softMask: Bool
    let episodeTint: Bool

    func validate() throws {
      guard (1...1280).contains(width), (1...1024).contains(height), width * height <= 1_048_576,
            imageEnd.isFinite, (0.12...1).contains(imageEnd),
            positionX.isFinite, (0...1).contains(positionX),
            positionY.isFinite, (0...1).contains(positionY),
            layers.count <= 6,
            layers.allSatisfy({ layer in
              layer.sigma.isFinite && (0...256).contains(layer.sigma) &&
              layer.start.isFinite && layer.end.isFinite &&
              (0...1).contains(layer.start) && (0...1).contains(layer.end) &&
              layer.end > layer.start &&
              layer.saturation.isFinite && (0...2).contains(layer.saturation)
            })
      else { throw RenderError.invalidSpec }
    }

    var imageHeight: Int { max(1, min(height, Int((Double(height) * imageEnd).rounded()))) }
  }

  enum RenderError: LocalizedError {
    case invalidSpec
    case invalidSource
    case invalidCacheKey
    case decodeFailed
    case convolutionFailed(Int)
    case encodeFailed

    var errorDescription: String? {
      switch self {
      case .invalidSpec: return "Invalid artwork geometry or blur layers."
      case .invalidSource: return "Artwork requires a bounded local image file."
      case .invalidCacheKey: return "Invalid artwork cache key."
      case .decodeFailed: return "Could not decode artwork."
      case .convolutionFailed(let code): return "Native artwork blur failed (\(code))."
      case .encodeFailed: return "Could not encode native artwork."
      }
    }
  }

  private static let colorSpace = CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB()
  private static let bitmapInfo = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
  private static let cacheLimit = 96 * 1024 * 1024
  private static let fileLimit = 8 * 1024 * 1024
  private static let sourceLimit = 32 * 1024 * 1024
  private static let maxCacheEntries = 240

  static func render(sourcePath: String, specJSON: String, cacheKey: String, bypassCache: Bool) throws -> [String: Any] {
    let started = ProcessInfo.processInfo.systemUptime
    let spec = try JSONDecoder().decode(Spec.self, from: Data(specJSON.utf8))
    try spec.validate()
    guard !cacheKey.isEmpty, cacheKey.utf8.count <= 128,
          cacheKey.utf8.allSatisfy({ (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || $0 == 45 || $0 == 95 })
    else { throw RenderError.invalidCacheKey }

    let fm = FileManager.default
    let directory = try fm.url(for: .cachesDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
      .appendingPathComponent("navigator-artwork-v1", isDirectory: true)
    try fm.createDirectory(at: directory, withIntermediateDirectories: true)
    let destination = directory.appendingPathComponent(cacheKey + ".png")
    func result(cacheHit: Bool) -> [String: Any] {
      [
        "uri": destination.absoluteString,
        "width": spec.width,
        "height": spec.height,
        "renderMs": (ProcessInfo.processInfo.systemUptime - started) * 1000,
        "cacheHit": cacheHit,
      ]
    }

    if !bypassCache, let size = (try? destination.resourceValues(forKeys: [.fileSizeKey]))?.fileSize,
       size > 0, size <= fileLimit {
      try? fm.setAttributes([.modificationDate: Date()], ofItemAtPath: destination.path)
      return result(cacheHit: true)
    }

    let sourceURL: URL
    if sourcePath.hasPrefix("file://"), let url = URL(string: sourcePath), url.isFileURL,
       (url.host ?? "").isEmpty || url.host == "localhost" {
      sourceURL = url
    } else if sourcePath.hasPrefix("/") {
      sourceURL = URL(fileURLWithPath: sourcePath)
    } else {
      throw RenderError.invalidSource
    }
    let sourceValues = try sourceURL.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
    guard sourceValues.isRegularFile == true, let sourceSize = sourceValues.fileSize,
          sourceSize > 0, sourceSize <= sourceLimit else { throw RenderError.invalidSource }
    let original = try rasterize(sourceURL, spec: spec)
    let pixels = try composite(original, spec: spec)
    let png = try encodePNG(pixels, width: spec.width, height: spec.height)
    guard png.count <= fileLimit else { throw RenderError.encodeFailed }
    try png.write(to: destination, options: .atomic)
    // Measure the actual generation and file write, excluding eviction of unrelated cached artwork.
    let rendered = result(cacheHit: false)
    pruneCache(directory, keeping: destination)
    return rendered
  }

  /// Decode the oriented image at a bounded size, use the same top-origin cover
  /// positioning as the app, and extend only the fitted image's real bottom row.
  static func rasterize(_ url: URL, spec: Spec) throws -> [UInt8] {
    guard let imageSource = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
          let properties = CGImageSourceCopyPropertiesAtIndex(imageSource, 0, nil) as? [CFString: Any],
          let sourceWidth = properties[kCGImagePropertyPixelWidth] as? Int,
          let sourceHeight = properties[kCGImagePropertyPixelHeight] as? Int,
          sourceWidth > 0, sourceHeight > 0 else { throw RenderError.decodeFailed }

    let orientation = properties[kCGImagePropertyOrientation] as? Int ?? 1
    let rotated = (5...8).contains(orientation)
    let orientedWidth = Double(rotated ? sourceHeight : sourceWidth)
    let orientedHeight = Double(rotated ? sourceWidth : sourceHeight)
    let coverScale = max(Double(spec.width) / orientedWidth, Double(spec.imageHeight) / orientedHeight)
    let requested = min(max(orientedWidth, orientedHeight), ceil(max(orientedWidth, orientedHeight) * coverScale))
    // Large panoramas may require a wider decode before the cover crop. Keep
    // the thumbnail bounded even for extreme source aspect ratios.
    let maximumSide = max(1, Int(min(4096, requested)))
    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true,
      kCGImageSourceCreateThumbnailWithTransform: true,
      kCGImageSourceThumbnailMaxPixelSize: maximumSide,
      kCGImageSourceShouldCacheImmediately: true,
    ]
    guard let image = CGImageSourceCreateThumbnailAtIndex(imageSource, 0, options as CFDictionary) else {
      throw RenderError.decodeFailed
    }
    let stride = spec.width * 4
    var result = [UInt8](repeating: 0, count: stride * spec.height)
    try result.withUnsafeMutableBytes { storage in
      guard let base = storage.baseAddress,
            let context = CGContext(data: base, width: spec.width, height: spec.imageHeight,
              bitsPerComponent: 8, bytesPerRow: stride, space: colorSpace, bitmapInfo: bitmapInfo)
      else { throw RenderError.decodeFailed }
      context.interpolationQuality = .high
      context.setFillColor(CGColor(gray: 0, alpha: 1))
      context.fill(CGRect(x: 0, y: 0, width: spec.width, height: spec.imageHeight))
      let scale = max(Double(spec.width) / Double(image.width), Double(spec.imageHeight) / Double(image.height))
      let drawWidth = Double(image.width) * scale
      let drawHeight = Double(image.height) * scale
      // Quartz draw coordinates start at the bottom. Storage rows start at
      // the top, so convert the requested top-origin vertical crop position.
      let x = -(drawWidth - Double(spec.width)) * spec.positionX
      let y = -(drawHeight - Double(spec.imageHeight)) * (1 - spec.positionY)
      context.draw(image, in: CGRect(x: x, y: y, width: drawWidth, height: drawHeight))
      context.flush()
      let lastRow = base.advanced(by: stride * (spec.imageHeight - 1))
      for row in spec.imageHeight..<spec.height {
        base.advanced(by: stride * row).copyMemory(from: lastRow, byteCount: stride)
      }
    }
    return result
  }

  /// Three box kernels approximate a Gaussian with the same variance as
  /// the existing calibrated renderer. Accelerate performs edge extension.
  private static func gaussian(_ source: [UInt8], width: Int, height: Int, sigma: Double) throws -> [UInt8] {
    if sigma <= 0 { return source }
    let ideal = sqrt(4 * sigma * sigma + 1)
    let lower = max(1, Int(floor(ideal)) | 1)
    let low = Double(lower) > ideal ? lower - 2 : lower
    let lowD = Double(low)
    let count = Int(((12 * sigma * sigma - 3 * lowD * lowD - 12 * lowD - 9) / (-4 * lowD - 4)).rounded())
    var current = source
    var scratch = [UInt8](repeating: 0, count: source.count)
    for pass in 0..<3 {
      let kernel = pass < count ? low : low + 2
      if kernel <= 1 { continue }
      let status = current.withUnsafeBytes { input in
        scratch.withUnsafeMutableBytes { output in
          var sourceBuffer = vImage_Buffer(
            data: UnsafeMutableRawPointer(mutating: input.baseAddress!),
            height: vImagePixelCount(height), width: vImagePixelCount(width), rowBytes: width * 4)
          var targetBuffer = vImage_Buffer(
            data: output.baseAddress!,
            height: vImagePixelCount(height), width: vImagePixelCount(width), rowBytes: width * 4)
          // This box filter operates identically on each channel, regardless
          // of the RGBA storage order. Opaque alpha remains 255.
          return vImageBoxConvolve_ARGB8888(
            &sourceBuffer, &targetBuffer, nil, 0, 0,
            UInt32(kernel), UInt32(kernel), nil, vImage_Flags(kvImageEdgeExtend))
        }
      }
      guard status == kvImageNoError else { throw RenderError.convolutionFailed(status) }
      swap(&current, &scratch)
    }
    return current
  }

  private static func clamp(_ value: Double, _ lower: Double, _ upper: Double) -> Double {
    min(upper, max(lower, value))
  }

  private static func byte(_ value: Double) -> UInt8 { UInt8(clamp(value.rounded(), 0, 255)) }

  private static func maskAlpha(_ position: Double, layer: Layer, soft: Bool) -> Double {
    let t = clamp((position - layer.start) / (layer.end - layer.start), 0, 1)
    if !soft { return t }
    // Same sampled smoothstep ramp as the five-stop native gradient.
    let stops = [0.0, 0.2, 0.5, 0.8, 1.0]
    let alpha = [0.0, 0.104, 0.5, 0.896, 1.0]
    var i = 1
    while i < stops.count - 1 && t > stops[i] { i += 1 }
    let progress = (t - stops[i - 1]) / (stops[i] - stops[i - 1])
    return alpha[i - 1] + (alpha[i] - alpha[i - 1]) * progress
  }

  static func composite(_ original: [UInt8], spec: Spec) throws -> [UInt8] {
    var result = original
    for layer in spec.layers {
      let blurred = try gaussian(spec.sequential ? result : original, width: spec.width, height: spec.height, sigma: layer.sigma)
      result.withUnsafeMutableBufferPointer { out in
        blurred.withUnsafeBufferPointer { src in
          for y in 0..<spec.height {
            let alpha = maskAlpha((Double(y) + 0.5) / Double(spec.height), layer: layer, soft: spec.softMask)
            if alpha <= 0 { continue }
            for x in 0..<spec.width {
              let index = (y * spec.width + x) * 4
              let r = Double(src[index]), g = Double(src[index + 1]), b = Double(src[index + 2])
              let luminance = 0.213 * r + 0.715 * g + 0.072 * b
              let red = clamp(luminance + (r - luminance) * layer.saturation, 0, 255)
              let green = clamp(luminance + (g - luminance) * layer.saturation, 0, 255)
              let blue = clamp(luminance + (b - luminance) * layer.saturation, 0, 255)
              out[index] = byte(Double(out[index]) + (red - Double(out[index])) * alpha)
              out[index + 1] = byte(Double(out[index + 1]) + (green - Double(out[index + 1])) * alpha)
              out[index + 2] = byte(Double(out[index + 2]) + (blue - Double(out[index + 2])) * alpha)
            }
          }
        }
      }
    }
    if spec.episodeTint { applyEpisodeTint(&result, original: original, spec: spec) }
    return result
  }

  private static func linear(_ value: Double) -> Double {
    value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4)
  }
  private static func srgb(_ value: Double) -> Double {
    value <= 0.0031308 ? 12.92 * value : 1.055 * pow(value, 1 / 2.4) - 0.055
  }

  /// The adaptive veil uses brightness exclusively for the tint strength.
  /// Every pixel under the copy still comes from the fitted still itself.
  private static func applyEpisodeTint(_ pixels: inout [UInt8], original: [UInt8], spec: Spec) {
    let seam = Double(spec.imageHeight) / Double(spec.height)
    let referenceSeam = (393.0 * 9 / 16) / 368
    let sampleStart = Int(floor((clamp(seam * 0.85, 0.12, 0.70) / clamp(seam, 0.16, 0.98) - 0.12) * 16))
    var peak = 0.0
    for row in max(0, min(15, sampleStart))..<16 {
      let y = Int((Double(row) * Double(spec.imageHeight - 1) / 15).rounded())
      var r = 0, g = 0, b = 0
      for x in 0..<spec.width {
        let i = (y * spec.width + x) * 4
        r += Int(original[i])
        g += Int(original[i + 1])
        b += Int(original[i + 2])
      }
      let divisor = Double(spec.width * 255)
      peak = max(peak, srgb(0.2126 * linear(Double(r) / divisor) + 0.7152 * linear(Double(g) / divisor) + 0.0722 * linear(Double(b) / divisor)))
    }
    let adaptation = clamp((peak - 0.78) / 0.22, 0, 1)
    let maxAlpha = ((0.62 + 0.10 * adaptation) * 1000).rounded() / 1000
    let veil = [60 - 24 * adaptation, 60 - 24 * adaptation, 63 - 23 * adaptation].map { $0.rounded() }
    let referenceStops = [0.0, 0.43, 0.50, 0.56, 0.61, 0.68, 0.78, 0.96, 1]
    let locations = referenceStops.map { position in
      position <= referenceSeam ? position / referenceSeam * seam : seam + (position - referenceSeam) / (1 - referenceSeam) * (1 - seam)
    }
    let tint = [0.0, 0, 0.18, 0.31, 0.41, 0.50, 0.58, 0.62, 0.62].map { $0 / 0.62 * maxAlpha }
    pixels.withUnsafeMutableBufferPointer { out in
      var j = 1
      for y in 0..<spec.height {
        let position = (Double(y) + 0.5) / Double(spec.height)
        while j < locations.count - 1 && position > locations[j] { j += 1 }
        let span = locations[j] - locations[j - 1]
        let t = span > 0 ? clamp((position - locations[j - 1]) / span, 0, 1) : 1
        let alpha = tint[j - 1] + (tint[j] - tint[j - 1]) * t
        if alpha <= 0 { continue }
        for x in 0..<spec.width {
          let index = (y * spec.width + x) * 4
          for c in 0..<3 { out[index + c] = byte(Double(out[index + c]) * (1 - alpha) + veil[c] * alpha) }
        }
      }
    }
  }

  private static func encodePNG(_ pixels: [UInt8], width: Int, height: Int) throws -> Data {
    guard let provider = CGDataProvider(data: Data(pixels) as CFData),
          let image = CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32,
            bytesPerRow: width * 4, space: colorSpace, bitmapInfo: CGBitmapInfo(rawValue: bitmapInfo),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)
    else { throw RenderError.encodeFailed }
    let output = NSMutableData()
    guard let destination = CGImageDestinationCreateWithData(output, UTType.png.identifier as CFString, 1, nil) else {
      throw RenderError.encodeFailed
    }
    CGImageDestinationAddImage(destination, image, nil)
    guard CGImageDestinationFinalize(destination) else { throw RenderError.encodeFailed }
    return output as Data
  }

  private static func pruneCache(_ directory: URL, keeping: URL) {
    let fm = FileManager.default
    let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]
    guard let files = try? fm.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys), options: [.skipsHiddenFiles]) else { return }
    let entries = files.compactMap { url -> (url: URL, size: Int, date: Date)? in
      guard url.pathExtension == "png", let values = try? url.resourceValues(forKeys: keys),
            values.isRegularFile == true, let size = values.fileSize else { return nil }
      return (url, size, values.contentModificationDate ?? .distantPast)
    }.sorted { $0.date < $1.date }
    var total = entries.reduce(0) { $0 + $1.size }
    var count = entries.count
    for entry in entries where (total > cacheLimit || count > maxCacheEntries) && entry.url != keeping {
      if (try? fm.removeItem(at: entry.url)) != nil {
        total -= entry.size
        count -= 1
      }
    }
  }
}
