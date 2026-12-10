import NavigatorPlayer
import SwiftUI

/// Host-drawn text subtitles in the web default style: white Sunghyun Sans
/// Medium with a black outline and a soft shadow, no box.
struct PlayerSubtitleText: View {
    let text: String
    let fontSize: CGFloat

    var body: some View {
        let spacing = fontSize * (PlayerSubtitleStyle.lineHeight - 1.2)
        ZStack {
            // The outline: eight copies around the glyphs.
            ForEach(Array(PlayerSubtitleStyle.outlineOffsets.enumerated()), id: \.offset) { _, offset in
                Text(text)
                    .playerFont(.subtitle(fontSize))
                    .lineSpacing(spacing)
                    .foregroundStyle(.black)
                    .offset(x: offset.x, y: offset.y)
            }
            Text(text)
                .playerFont(.subtitle(fontSize))
                .lineSpacing(spacing)
                .foregroundStyle(.white)
        }
        .multilineTextAlignment(.center)
        .shadow(color: .black.opacity(0.65), radius: 2, y: 1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(text)
        .accessibilityIdentifier("player-subtitle")
    }
}

/// Picture subtitles placed where they were authored in the picture.
struct PlayerSubtitleBitmaps: View {
    let engine: any PlayerEngine

    var body: some View {
        GeometryReader { proxy in
            let bounds = CGRect(origin: .zero, size: proxy.size)
            let picture = engine.pictureRect(in: bounds)
            let coded = engine.codedVideoSize
            ForEach(engine.subtitleBitmaps) { bitmap in
                let frame = SubtitleBitmapLayout.frame(position: bitmap.position, canvasSize: bitmap.canvasSize, codedSize: coded, picture: picture)
                Image(decorative: bitmap.image, scale: 1)
                    .resizable()
                    .frame(width: frame.width, height: frame.height)
                    .position(x: frame.midX, y: frame.midY)
            }
        }
        .allowsHitTesting(false)
        // Hidden from VoiceOver; UI tests still find the identifier.
        .accessibilityElement(children: .ignore)
        .accessibilityIdentifier("player-subtitle-bitmap")
        .accessibilityHidden(true)
    }
}
