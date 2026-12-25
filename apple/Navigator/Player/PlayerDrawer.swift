import NavigatorKit
import NavigatorPlayer
import SwiftUI

/// The floating right drawer of the player and the live player: its glass,
/// its motion and its ways to close.
/// Ported from `mobile/components/playback/player-drawer.tsx`.
struct PlayerDrawerShell<Content: View, Accessory: View>: View {
    let title: String
    let identifier: String
    let layout: PlayerLayoutMetrics
    /// Called when the drawer has closed.
    let onClose: () -> Void
    @ViewBuilder let content: Content
    /// A control at the end of the title's line.
    @ViewBuilder let accessory: Accessory

    @State private var shown = false
    @State private var drag: CGFloat = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    private var width: CGFloat { layout.drawerWidth }
    private var sizes: PlayerDrawerSizes { layout.drawerSizes }
    private var slideOffset: CGFloat { width + layout.drawerTrailingInset + 24 }

    /// A drawer is a large surface, so it moves on a 0.45-second spring with
    /// no bounce: an overshoot would pull its edge away from the screen edge.
    /// It closes faster than it opens. The glass itself supplies the
    /// liquid feel when a control or row is pressed.
    private var openSpring: Animation { .spring(duration: 0.45, bounce: 0) }
    private var closeSpring: Animation { .spring(duration: 0.3, bounce: 0) }

    var body: some View {
        ZStack(alignment: .trailing) {
            Color.black.opacity(0.3)
                .opacity(shown ? 1 : 0)
                // A fade, not a spring: an opacity change shows no spring.
                .animation(reduceMotion ? nil : .easeOut(duration: shown ? 0.3 : 0.2), value: shown)
                .contentShape(Rectangle())
                .onTapGesture { dismiss() }
                .accessibilityElement()
                .accessibilityLabel("Dismiss \(title)")
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { dismiss() }
                .accessibilityIdentifier("player-drawer-dismiss")

            surface
                .frame(width: width)
                .padding(.top, layout.drawerTopInset)
                .padding(.bottom, layout.drawerBottomInset)
                .padding(.trailing, layout.drawerTrailingInset)
                .offset(x: shown ? max(0, drag) : slideOffset)
                #if os(iOS)
                .gesture(swipe)
                #endif
        }
        .ignoresSafeArea()
        .onAppear {
            withAnimation(reduceMotion ? nil : openSpring) { shown = true }
        }
        #if os(tvOS)
        .onExitCommand { dismiss() }
        #endif
    }

    private var shape: UnevenRoundedRectangle {
        UnevenRoundedRectangle(
            topLeadingRadius: PlayerLayoutMetrics.drawerRadius,
            bottomLeadingRadius: PlayerLayoutMetrics.drawerRadius,
            bottomTrailingRadius: layout.drawerTrailingRadius,
            topTrailingRadius: layout.drawerTrailingRadius,
            style: .continuous
        )
    }

    @ViewBuilder private var surface: some View {
        let panel = VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Text(title)
                    .playerFont(.drawerTitle(sizes.titleFont))
                    .foregroundStyle(.white)
                    .accessibilityAddTraits(.isHeader)
                    // the taller control would be read first.
                    .accessibilitySortPriority(1)
                Spacer(minLength: 8)
                // measured to the circle that shows, not to the larger target around it.
                accessory.padding(.trailing, sizes.titleButtonInset(cornerRadius: layout.drawerTrailingRadius)
                    - (8 + sizes.rowPadding) - (sizes.stepTargetSize - sizes.stepCircleSize) / 2)
            }
            .frame(minHeight: sizes.titleHeight, alignment: .leading)
            // lines up with the rows: the list's 8-point inset and the row's own.
            .padding(.horizontal, 8 + sizes.rowPadding)
            .padding(.vertical, 8)
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    content
                }
                .padding(.horizontal, 8)
                .padding(.top, 2)
                .padding(.bottom, 8)
            }
            .scrollIndicators(.automatic)
        }
        .clipShape(shape)
        .environment(\.playerDrawerSizes, sizes)
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape) { dismiss() }
        .accessibilityIdentifier(identifier)

        #if os(iOS)
        if #available(iOS 26, *), !reduceTransparency {
            panel.glassEffect(.regular.tint(Color(red: 16 / 255, green: 16 / 255, blue: 20 / 255).opacity(0.34)), in: shape)
        } else {
            panel.background(shape.fill(PlayerStyle.drawerFallbackFill).shadow(color: .black.opacity(0.45), radius: 20, y: 16))
        }
        #else
        panel.background(shape.fill(PlayerStyle.drawerFallbackFill))
        #endif
    }

    // MARK: Dismissal

    private func dismiss() {
        guard shown else { return }
        guard !reduceMotion else {
            shown = false
            onClose()
            return
        }
        withAnimation(closeSpring, completionCriteria: .logicallyComplete) {
            shown = false
        } completion: {
            onClose()
        }
    }

    #if os(iOS)
    private var swipe: some Gesture {
        DragGesture(minimumDistance: 12)
            .onChanged { value in
                guard abs(value.translation.width) > abs(value.translation.height) else { return }
                drag = max(0, value.translation.width)
            }
            .onEnded { value in
                let velocity = value.predictedEndTranslation.width - value.translation.width
                if drag > width * 0.28 || velocity > 650 * 0.25 {
                    dismiss()
                } else {
                    withAnimation(closeSpring) { drag = 0 }
                }
            }
    }
    #endif
}

extension EnvironmentValues {
    /// Set by `PlayerDrawerShell` for every panel inside it.
    @Entry var playerDrawerSizes = PlayerDrawerSizes.compact
}

/// The Audio and Subtitles sections of the drawer.
struct PlayerTrackSections: View {
    let engine: any PlayerEngine
    /// Says why there are no subtitles. Nil leaves the section out.
    var noSubtitles: String?
    let onSelectAudio: (Int) -> Void
    let onSelectSubtitle: (Int?) -> Void

    @Environment(\.playerDrawerSizes) private var sizes

    var body: some View {
        let audio = PlayerTrackLanguage.sorted(Array(engine.audioTracks.enumerated())) { $0.element.display(index: $0.offset) }
        let subtitles = PlayerTrackLanguage.sorted(Array(engine.subtitleTracks.enumerated())) { $0.element.display(index: $0.offset) }
        if !audio.isEmpty {
            PlayerDrawerSection("Audio") {
                ForEach(Array(audio.enumerated()), id: \.element.element.id) { position, entry in
                    let display = entry.element.display(index: entry.offset)
                    DrawerRow(
                        label: display.label,
                        detail: display.detail,
                        format: display.format,
                        formatDetail: display.formatDetail,
                        leading: .language(display.language, flag: display.flag),
                        selected: engine.selectedAudioTrackID == entry.element.id,
                        identifier: position == 0 ? "playback-audio-select-first" : "playback-audio-select-\(position)",
                        selectedIdentifier: "playback-audio-active"
                    ) { onSelectAudio(entry.element.id) }
                }
            }
        }
        if !subtitles.isEmpty {
            PlayerDrawerSection("Subtitles") {
                DrawerRow(
                    label: "Off",
                    leading: .icon(.captionsOff),
                    selected: engine.selectedSubtitleTrackID == nil,
                    identifier: "playback-subtitle-off",
                    selectedIdentifier: "playback-subtitle-active"
                ) { onSelectSubtitle(nil) }
                ForEach(Array(subtitles.enumerated()), id: \.element.element.id) { position, entry in
                    let display = entry.element.display(index: entry.offset)
                    DrawerRow(
                        label: display.label,
                        detail: display.detail,
                        // a broadcaster's captions seldom say their language.
                        leading: entry.element.isCaptions && display.language == nil ? .icon(.captions) : .language(display.language, flag: display.flag),
                        selected: engine.selectedSubtitleTrackID == entry.element.id,
                        identifier: position == 0 ? "playback-subtitle-select-first" : "playback-subtitle-select-\(position)",
                        selectedIdentifier: "playback-subtitle-active"
                    ) { onSelectSubtitle(entry.element.id) }
                }
            }
        }
        if subtitles.isEmpty, let noSubtitles {
            PlayerDrawerSection("Subtitles") {
                Text(noSubtitles)
                    .playerFont(.drawerEmpty(sizes.emptyFont))
                    .foregroundStyle(.white.opacity(0.65))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, sizes.rowPadding)
                    .padding(.vertical, 6)
                    .accessibilityIdentifier("playback-subtitle-none")
            }
        }
        if audio.isEmpty, subtitles.isEmpty, noSubtitles == nil {
            Text("No audio or subtitle tracks are available for this stream.")
                .playerFont(.drawerEmpty(sizes.emptyFont))
                .foregroundStyle(.white.opacity(0.65))
                .padding(12)
        }
    }
}

/// A titled group of rows in the drawer.
struct PlayerDrawerSection<Rows: View>: View {
    let title: String
    @ViewBuilder let rows: Rows
    @Environment(\.playerDrawerSizes) private var sizes

    init(_ title: String, @ViewBuilder rows: () -> Rows) {
        self.title = title
        self.rows = rows()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .playerFont(.drawerSection(sizes.sectionFont))
                .foregroundStyle(.white.opacity(0.58))
                .padding(.horizontal, sizes.rowPadding)
                .accessibilityAddTraits(.isHeader)
            VStack(spacing: 2) { rows }
        }
    }
}

extension PlayerDrawerShell where Accessory == EmptyView {
    init(title: String, identifier: String, layout: PlayerLayoutMetrics, onClose: @escaping () -> Void, @ViewBuilder content: () -> Content) {
        self.init(title: title, identifier: identifier, layout: layout, onClose: onClose, content: content) { EmptyView() }
    }
}

// parity: player.tracks
/// The drawer for audio and subtitle tracks and chapters.
struct PlayerDrawer: View {
    let model: PlayerModel
    let engine: any PlayerEngine
    let panel: PlayerModel.Drawer
    let layout: PlayerLayoutMetrics

    var body: some View {
        PlayerDrawerShell(title: panel.title, identifier: "player-drawer-\(panel.rawValue)", layout: layout, onClose: model.closeDrawer) {
            switch panel {
            case .tracks: tracks
            case .chapters: chapters
            }
        }
    }

    // MARK: Tracks

    @ViewBuilder private var tracks: some View {
        PlayerTrackSections(engine: engine, onSelectAudio: { model.selectAudio($0) }, onSelectSubtitle: { model.selectSubtitle($0) })
        secondarySubtitles
        if model.canChangeStreamingQuality {
            // a header keeps the row from reading as one more subtitle track
            PlayerDrawerSection("Video") {
                PlayerQualityPicker(quality: model.streamingQuality, onSelect: model.selectStreamingQuality)
            }
        }
        // last, so the track lists keep their places; timing is the rarer change
        PlayerTimingSection(model: model, engine: engine)
    }

    // parity: player.subtitle-secondary
    /// A second text track drawn above or over the main one. Off, then every
    /// text track but the main one.
    @ViewBuilder private var secondarySubtitles: some View {
        let options = PlayerTrackLanguage.sorted(Array(model.secondarySubtitleOptions.enumerated())) {
            PlayerTrackLanguage.display(name: $0.element.title, language: $0.element.language, codec: $0.element.codec, index: $0.offset)
        }
        if !options.isEmpty {
            PlayerDrawerSection("Second subtitles") {
                DrawerRow(
                    label: "Off",
                    leading: .icon(.captionsOff),
                    selected: model.secondarySubtitle.selectedIndex == nil,
                    identifier: "playback-second-subtitle-off",
                    selectedIdentifier: "playback-second-subtitle-active"
                ) { model.selectSecondarySubtitle(nil) }
                ForEach(Array(options.enumerated()), id: \.element.element.id) { position, entry in
                    let display = PlayerTrackLanguage.display(name: entry.element.title, language: entry.element.language, codec: entry.element.codec, index: entry.offset)
                    let selected = model.secondarySubtitle.selectedIndex == entry.element.streamIndex
                    DrawerRow(
                        label: display.label,
                        // some servers cannot send a track built into the video; say so on the row, not nothing.
                        detail: selected && model.secondarySubtitle.failed ? "Could not load. Choose another track." : display.detail,
                        leading: .language(display.language, flag: display.flag),
                        selected: selected,
                        identifier: position == 0 ? "playback-second-subtitle-select-first" : "playback-second-subtitle-select-\(position)",
                        selectedIdentifier: "playback-second-subtitle-active"
                    ) { model.selectSecondarySubtitle(entry.element) }
                }
            }
        }
    }

    // MARK: Chapters

    // parity: player.chapters
    @ViewBuilder private var chapters: some View {
        let list = model.chapters
        let current = PlayerTimelineMath.activeChapterIndex(list, currentTime: model.effectiveTime)
        let thumbnailWidth = layout.drawerSizes.chapterWidth(drawerWidth: layout.drawerWidth)
        ScrollViewReader { proxy in
            VStack(spacing: 2) {
                ForEach(Array(list.enumerated()), id: \.offset) { index, chapter in
                    DrawerRow(
                        label: chapter.title.isEmpty ? "Chapter \(index + 1)" : chapter.title,
                        detail: PlayerClockFormat.playbackTime(chapter.time),
                        leading: .chapter(model.chapterPreviews.images[chapter.time], width: thumbnailWidth),
                        selected: current == index,
                        identifier: "player-chapter-\(index)",
                        selectedIdentifier: "player-chapter-active"
                    ) {
                        model.selectChapter(chapter)
                    }
                    .id(index)
                }
            }
            .onAppear {
                if let current { proxy.scrollTo(current, anchor: .center) }
            }
        }
    }
}

/// One selectable row: a flag, icon, chapter frame or channel logo, the label and detail,
/// and a checkmark when selected.
struct DrawerRow: View {
    /// Concentric with the drawer: its 24-point corner minus the 8-point inset.
    static let radius = PlayerLayoutMetrics.drawerRadius - 8

    enum Leading {
        case none
        case icon(PlayerIcon)
        case language(String?, flag: String?)
        case chapter(CGImage?, width: CGFloat)
        #if os(iOS)
        case channel(LiveChannel)
        #endif
    }

    let label: String
    var labelLines = 2
    var detail: String?
    /// The detail is about something that goes on now, so a glint crosses it.
    var detailShimmers = false
    /// How much of what the detail names has run, from 0 to 1.
    var progress: Double?
    /// The detail in words for VoiceOver, where the row shows more than text.
    var spokenDetail: String?
    /// An audio format logo key, drawn in place of the codec words.
    var format: String?
    /// The detail left beside the logo, such as `Commentary` or `5.1`.
    var formatDetail: String?
    var leading: Leading = .none
    let selected: Bool
    var identifier: String?
    var selectedIdentifier: String?
    let action: () -> Void

    @Environment(\.playerDrawerSizes) private var sizes

    var body: some View {
        Button {
            PlayerHaptics.selection()
            action()
        } label: {
            HStack(spacing: hasPicture ? sizes.rowPictureSpacing : sizes.rowSpacing) {
                leadingView
                VStack(alignment: .leading, spacing: 2) {
                    Text(label)
                        .playerFont(.drawerRow(sizes.rowFont))
                        .foregroundStyle(selected ? Color.white : Color.white.opacity(0.92))
                        .lineLimit(labelLines)
                        .multilineTextAlignment(.leading)
                    if let format {
                        HStack(spacing: 6) {
                            // the same artwork as the stream filters, so a format reads the same everywhere.
                            // a little brighter than the detail text; the thin atmos and truehd marks wash out at 0.58
                            StreamFormatLogo(format: format, color: .white.opacity(0.72), lightInk: true, compact: !sizes.roomy)
                            // a blank line keeps the row as tall as a text detail when the logo stands alone
                            Text(formatDetail ?? " ")
                                .playerFont(.drawerDetail(sizes.detailFont))
                                .foregroundStyle(.white.opacity(0.58))
                                .lineLimit(1)
                        }
                    } else if let detail {
                        HStack(spacing: ProgressCapsule.gap) {
                            // before the text, as on the Continue Watching cards. a bar under it would make a third line.
                            if let progress {
                                // the text's own gray, so a column of bars stays behind the names.
                                ProgressCapsule(progress: progress, track: .white.opacity(0.2), fill: .white.opacity(0.58),
                                                width: sizes.progressWidth, height: sizes.progressHeight)
                            }
                            Group {
                                if detailShimmers {
                                    ShimmerText(text: detail, playerFont: .drawerDetail(sizes.detailFont),
                                                color: .white.opacity(0.58), highlight: .white)
                                } else {
                                    Text(detail)
                                        .playerFont(.drawerDetail(sizes.detailFont))
                                        .foregroundStyle(.white.opacity(0.58))
                                }
                            }
                            .lineLimit(1)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                ZStack {
                    if selected {
                        PlayerIconView(icon: .check, size: sizes.checkSize)
                            .accessibilityIdentifier(selectedIdentifier ?? "")
                    }
                }
                .frame(width: sizes.leadingWidth)
            }
            .padding(.leading, hasPicture ? sizes.rowPicturePadding : sizes.rowPadding)
            .padding(.trailing, sizes.rowPadding)
            .padding(.vertical, sizes.rowPaddingVertical)
            .frame(minHeight: sizes.rowHeight)
            .background(
                RoundedRectangle(cornerRadius: DrawerRow.radius, style: .continuous)
                    .fill(selected ? Color.white.opacity(0.14) : Color.clear)
            )
            .contentShape(RoundedRectangle(cornerRadius: DrawerRow.radius, style: .continuous))
        }
        .buttonStyle(DrawerRowStyle())
        .accessibilityLabel((spokenDetail ?? detail).map { "\(label), \($0)" } ?? label)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
        .accessibilityIdentifier(identifier ?? "")
    }

    /// A picture sits closer to the row's edge than an icon does.
    private var hasPicture: Bool {
        switch leading {
        case .none, .icon, .language: false
        default: true
        }
    }

    @ViewBuilder private var leadingView: some View {
        switch leading {
        case .none:
            EmptyView()
        case .icon(let icon):
            PlayerIconView(icon: icon, size: sizes.iconSize, color: .white.opacity(0.62)).frame(width: sizes.leadingWidth)
        case .language(let language, let flag):
            if let flag {
                Image("flag-\(flag)")
                    .resizable()
                    .frame(width: sizes.flagSize, height: sizes.flagSize)
                    .clipShape(Circle())
                    .overlay(Circle().strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
                    .accessibilityHidden(true)
                    .frame(width: sizes.leadingWidth)
            } else {
                PlayerIconView(icon: language == nil ? .circleHelp : .earth, size: sizes.iconSize, color: .white.opacity(0.62))
                    .frame(width: sizes.leadingWidth)
            }
        case .chapter(let image, let width):
            // Concentric with the row: its corner minus the 6-point inset.
            let shape = RoundedRectangle(cornerRadius: DrawerRow.radius - 6, style: .continuous)
            ZStack {
                shape.fill(Color.white.opacity(0.08))
                if let image {
                    Image(decorative: image, scale: 1)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .transition(.opacity.animation(.easeOut(duration: 0.15)))
                } else {
                    PlayerIconView(icon: .clapperboard, size: sizes.chapterIconSize, color: .white.opacity(0.5))
                }
            }
            .frame(width: width, height: (width * 9 / 16).rounded())
            .clipShape(shape)
            .overlay(shape.strokeBorder(Color.white.opacity(0.1), lineWidth: 1))
        #if os(iOS)
        case .channel(let channel):
            // the guide's tile in the guide's shape, with the chapter frame's corner.
            LiveChannelLogo(channel: channel, size: CGSize(width: sizes.channelLogoWidth, height: sizes.channelLogoHeight),
                            cornerRadius: DrawerRow.radius - 6, hasEdge: false)
        #endif
        }
    }
}

/// A round button at the end of a drawer's title line, the same circle as the timing buttons.
struct PlayerDrawerButton<Glyph: View>: View {
    let label: String
    var identifier: String?
    let action: () -> Void
    /// Gets the icon size of the drawer it is in.
    @ViewBuilder let glyph: (Double) -> Glyph

    @Environment(\.playerDrawerSizes) private var sizes

    var body: some View {
        Button {
            PlayerHaptics.selection()
            action()
        } label: {
            glyph(sizes.iconSize)
                .foregroundStyle(.white)
                .frame(width: sizes.stepCircleSize, height: sizes.stepCircleSize)
                // the target is larger than the circle, and never under 44 points.
                .contentShape(Circle().inset(by: (sizes.stepCircleSize - sizes.stepTargetSize) / 2))
        }
        // it turns while it works, so it does not dim too.
        .buttonStyle(PlayerDrawerCircleStyle(dimsWhenDisabled: false))
        .frame(width: sizes.stepTargetSize, height: sizes.stepTargetSize)
        .accessibilityLabel(label)
        .accessibilityIdentifier(identifier ?? "")
    }
}

private struct DrawerRowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(
                RoundedRectangle(cornerRadius: DrawerRow.radius, style: .continuous)
                    .fill(Color.white.opacity(configuration.isPressed ? 0.1 : 0))
            )
            #if os(tvOS)
            .modifier(TVFocusLift())
            #endif
    }
}

#if os(tvOS)
/// A focus highlight for custom-styled buttons on Apple TV.
struct TVFocusLift: ViewModifier {
    @Environment(\.isFocused) private var focused

    func body(content: Content) -> some View {
        content
            .background(RoundedRectangle(cornerRadius: DrawerRow.radius, style: .continuous).fill(Color.white.opacity(focused ? 0.2 : 0)))
            .scaleEffect(focused ? 1.03 : 1)
            .animation(.easeOut(duration: 0.15), value: focused)
    }
}
#endif
