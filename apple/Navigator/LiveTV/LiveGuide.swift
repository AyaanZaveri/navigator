#if os(iOS)
import NavigatorKit
import SwiftUI

/// Every size in the guide, from the window width and the text size.
struct LiveGuideLayout: Equatable {
    let gutter: CGFloat
    /// The channel column.
    let tileWidth: CGFloat
    let rowHeight: CGFloat
    /// The times over the rows.
    let headerHeight: CGFloat
    let pointsPerMinute: CGFloat
    /// The room for a channel's name beside its logo.
    let nameRoom: CGFloat
    private let nameFont: UIFont

    /// Between rows and between programs. A logo has none before its
    /// programs, so a channel and what is on it read as one strip.
    static let gap: CGFloat = Spacing.xs
    /// How far the programs reach under the logo, so they show behind its round corners.
    static let tuck: CGFloat = 20
    /// The mark of the time now, in the header. Its round corners take about 2 points off the width.
    static let nowMark = CGSize(width: 12, height: 7)
    /// The channel's name. It has the weight of a label and stays quieter than what is on.
    static let nameRole = TypeRole.cardSubtitle.face(.semibold)

    init(metrics: LayoutMetrics, gutter: CGFloat, textLines: CGFloat) {
        self.gutter = gutter
        // two lines of text with 12 above and below, and never under 60.
        rowHeight = max(60, (textLines + Spacing.xxl).rounded())
        // one line, with room under it for the mark of the time now.
        headerHeight = max(32, (textLines / 2 + Spacing.m).rounded())
        // the player's 3:2 tile, since most logos are wide. at the largest
        // text sizes the programs need the width more.
        tileWidth = min((rowHeight * 1.5).rounded(), metrics.isRoomy ? 132 : 104)
        // about an hour across a phone, and three or more across an ipad.
        pointsPerMinute = metrics.isRoomy ? 6 : 5
        nameRoom = max(0, metrics.width - gutter - tileWidth - Spacing.m * 2)
        nameFont = Self.nameRole.uiFont
    }

    var pitch: CGFloat { rowHeight + Self.gap }
    var width: CGFloat { x(LiveGuideTimeline.length) }
    func x(_ seconds: TimeInterval) -> CGFloat { CGFloat(seconds / 60) * pointsPerMinute }
    func seconds(_ x: CGFloat) -> TimeInterval { Double(x / pointsPerMinute) * 60 }

    /// Where a channel's name ends, from the end of its logo.
    func nameEnd(_ name: String) -> CGFloat {
        Spacing.m + min(nameRoom, (name as NSString).size(withAttributes: [.font: nameFont]).width.rounded(.up))
    }
}

/// Where the guide is scrolled, apart from the guide's own state, so the
/// time header follows a drag without redrawing the rows.
@MainActor
@Observable
final class LiveGuideScroll {
    var x: CGFloat = 0
    /// Rows share a scroll offset, but renew their offscreen cells at different
    /// points in a half hour. Only the rows in a changed group need to redraw.
    @Observable final class Window {
        var slots = 0..<8
    }
    private let windows = (0..<6).map { _ in Window() }
    private(set) var windowSize = 8

    func window(for row: Int) -> Window { windows[row % windows.count] }

    func updateWindows(x: CGFloat, width: CGFloat, slot: CGFloat) {
        let count = Int((width / slot).rounded(.up)) + 2
        if windowSize != count + 1 { windowSize = count + 1 }
        let last = Int(LiveGuideTimeline.length / LiveGuideTimeline.slot)
        let step = Int(max(0, x) / slot * CGFloat(windows.count))
        for (phase, window) in windows.enumerated() {
            let first = min(last, (step + phase) / windows.count)
            let slots = max(0, first - 1)..<min(last, first + count)
            if window.slots != slots { window.slots = slots }
        }
    }

    /// How much of the first row is under the times, from 0 to 1.
    var under: CGFloat = 0
    /// The half hours a swipe passes. Nil while the guide rests or the app moves it.
    @ObservationIgnored private var detent: HapticDetent?
    @ObservationIgnored private var throttle = HapticThrottle()

    /// Follows a swipe until the guide rests.
    func follow(_ phase: ScrollPhase) {
        switch phase {
        case .tracking, .interacting, .decelerating: detent = detent ?? HapticDetent()
        // the Now button moves the guide too, and nobody turned that wheel.
        case .idle, .animating: detent = nil
        @unknown default: detent = nil
        }
    }

    /// Moves to `x` and returns true when a half hour should tick.
    func move(to x: CGFloat, slot: CGFloat) -> Bool {
        self.x = x
        guard detent?.passed(x / slot) == true else { return false }
        return throttle.allows(at: .now)
    }
}

// the rows are placed by hand, not in a lazy stack. a row needs the channel
// column fixed and the programs scrolling sideways together, and a lazy stack
// inside a sideways scroll view builds all ten thousand rows at once. rows
// have one height, so the ones on screen follow from the scroll offset.
/// The guide: channels down the side, programs across.
struct LiveGuide: View {
    let store: LiveGuideStore
    let layout: LiveGuideLayout
    let bottomInset: CGFloat
    /// Another group is on its way, so these rows step back until it is here.
    let isLeaving: Bool
    let refresh: () async -> Void
    let watch: (LiveChannel, [LiveChannel]) -> Void
    let showInfo: (LiveProgramInfo) -> Void
    /// Opens what a search found for later.
    let showLater: () -> Void

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(HapticsService.self) private var haptics
    @Environment(PlaybackController.self) private var playback
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var now = Date.now
    @State private var start = LiveGuideTimeline.start(for: .now)
    private static let initialRows = 0..<16
    @State private var rows = initialRows
    @State private var logos = initialRows.map { _ in LiveLogoDisplay() }
    @State private var scroll = LiveGuideScroll()
    @State private var sideways = ScrollPosition(edge: .leading)
    @State private var viewport: CGFloat = 0

    var body: some View {
        // the guide draws its own loading rows, so the times are there at
        // once and the channels land in place.
        let loading = store.phase == .loading && (store.total ?? 0) == 0
        let total = loading ? Self.loadingRows : store.total ?? 0
        // Resolve each logo once, before the two scroll views build their columns.
        let places = places(total: total)
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.l) {
                HStack(alignment: .top, spacing: -LiveGuideLayout.tuck) {
                    // the logos lie over the programs, which slide under them.
                    channels(places, total: total).zIndex(1)
                    ScrollView(.horizontal) {
                        programs(places, total: total)
                    }
                    .scrollPosition($sideways)
                    .scrollIndicators(.hidden)
                    .onScrollGeometryChange(for: CGFloat.self) { max(0, $0.contentOffset.x) } action: { _, x in
                        if scroll.move(to: x, slot: layout.x(LiveGuideTimeline.slot)) { haptics.play(.guideTime) }
                    }
                    // a tick for each half hour that passes the logos, and on
                    // through a fling until it stops, as a picker wheel does.
                    .onScrollPhaseChange { _, phase in
                        scroll.follow(phase)
                        if phase == .interacting { haptics.prepare(.guideTime) }
                    }
                    .onScrollGeometryChange(for: CGRect.self) { $0.bounds } action: { _, bounds in
                        scroll.updateWindows(x: bounds.minX, width: bounds.width, slot: layout.x(LiveGuideTimeline.slot))
                    }
                }
                if store.hasLater {
                    Button("Show later programs", action: showLater)
                        .navigatorButton(.secondary)
                        .accessibilityIdentifier("live-show-later")
                }
            }
            .padding(.leading, layout.gutter)
            .padding(.bottom, bottomInset)
            .opacity(isLeaving ? 0.4 : 1)
            .animation(Motion.easeOut(0.3), value: isLeaving)
        }
        .onScrollGeometryChange(for: CGFloat.self) { min(1, max(0, ($0.contentOffset.y + $0.contentInsets.top) / 12)) } action: { _, under in
            scroll.under = under
        }
        .onScrollGeometryChange(for: Range<Int>.self) { visibleRows($0, total: total) } action: { _, rows in
            // One display per reusable place, independent of the number of channels.
            while logos.count < rows.count { logos.append(LiveLogoDisplay()) }
            self.rows = rows
            load()
        }
        .scrollDisabled(loading)
        .refreshable { await refresh() }
        .accessibilityIdentifier("live-guide")
        .overlay {
            if loading {
                Color.clear
                    .allowsHitTesting(false)
                    .accessibilityElement()
                    .accessibilityLabel("Loading channels")
                    .accessibilityIdentifier("live-loading")
            }
        }
        // the rows run under the times and dissolve there, as search results do under their field.
        .modifier(PinnedOnTop {
            LiveGuideHeader(layout: layout, start: start, now: now, scroll: scroll) {
                withAnimation(reduceMotion ? nil : Motion.easeOut(0.35)) { sideways.scrollTo(x: 0) }
            }
        })
        .onAppear {
            // a search that fits only tonight's program opens the guide there. "Now" is the way back.
            if let time = store.opensAt, time > start { sideways.scrollTo(x: layout.x(time.timeIntervalSince(start))) }
            for row in rows { if let channel = store.channel(at: row) { logos[row % max(1, rows.count)].refresh(channel, source: settings.channelLogoSource) } }
        }
        .onChange(of: store.total, initial: true) { load() }
        .onChange(of: settings.channelLogoSource, initial: true) { prepareLogos(up: false, visible: true) }
        // the first channels after a jump arrive when no row has moved.
        .onChange(of: store.channel(at: rows.upperBound - 1) == nil) { prepareLogos(up: false, visible: true) }
        // in steps, since a list of the next rows is not worth making for each one.
        .onChange(of: rows.lowerBound / 6) { old, new in prepareLogos(up: new < old) }
        .task(id: LogoStock(step: rows.lowerBound / 6, isRead: store.channel(at: min(total, rows.upperBound + Self.logoStock) - 1) != nil,
                            source: settings.channelLogoSource, paused: isLeaving || playback.live != nil), priority: .utility) { await stockLogos() }
        .onChange(of: start) { load() }
        .onChange(of: isLeaving) { load() }
        .task { await followTheClock() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { tick() }
        }
    }

    /// More than the tallest ipad shows.
    private static let loadingRows = 30

    // MARK: Columns

    /// A place on screen that rows take turns in.
    private struct Place: Identifiable {
        let id: Int
        let index: Int
        let frame: LiveLogoDisplay.Frame?
    }

    // a row that leaves one end becomes the next one at the other end. making
    // new views for each row took many times longer than a frame.
    private func places(total: Int) -> [Place] {
        let shown = rows.clamped(to: 0..<total)
        let count = max(1, rows.count)
        // in the order of the places, not of the rows, so none of them moves in the list.
        let source = settings.channelLogoSource
        return shown.map { index in
            let id = index % count
            let frame = logos[id].frame(at: index, channel: store.channel(at: index), source: source)
            return Place(id: id, index: index, frame: frame)
        }.sorted { $0.id < $1.id }
    }

    private func channels(_ places: [Place], total: Int) -> some View {
        ZStack(alignment: .topLeading) {
            ForEach(places) { place in
                LiveGuideChannel(store: store, index: place.index, frame: place.frame, layout: layout, watch: watch)
                    .equatable()
                    .offset(y: CGFloat(place.index) * layout.pitch)
                    .accessibilitySortPriority(Double(-place.index))
            }
        }
        .frame(width: layout.tileWidth, height: height(total), alignment: .topLeading)
    }

    private func programs(_ places: [Place], total: Int) -> some View {
        ZStack(alignment: .topLeading) {
            ForEach(places) { place in
                LiveGuideRow(store: store, index: place.index, frame: place.frame, scroll: scroll,
                             start: start, now: now, layout: layout, watch: watch, showInfo: showInfo)
                    .equatable()
                    .offset(y: CGFloat(place.index) * layout.pitch)
                    .accessibilitySortPriority(Double(-place.index))
            }
        }
        .frame(width: layout.width, height: height(total), alignment: .topLeading)
        .padding(.leading, LiveGuideLayout.tuck)
        .padding(.trailing, layout.gutter)
    }

    private func height(_ total: Int) -> CGFloat { max(0, CGFloat(total) * layout.pitch - LiveGuideLayout.gap) }

    // MARK: What is on screen

    /// The rows to draw: the visible ones and a few on each side. Always the
    /// same number, so each row has a place to take over.
    private func visibleRows(_ geometry: ScrollGeometry, total: Int) -> Range<Int> {
        guard total > 0 else { return 0..<0 }
        let spare = 3
        // the whole view: rows show under the header and the tab bar too.
        let count = min(total, Int((geometry.bounds.height / layout.pitch).rounded(.up)) + 1 + spare * 2)
        let first = Int((geometry.bounds.minY / layout.pitch).rounded(.down)) - spare
        let lower = min(max(0, first), total - count)
        return lower..<lower + count
    }

    // the store loads the guide's whole length, so a sideways scroll asks for nothing. rows on their way out need no more.
    private func load() { if !isLeaving { store.show(rows: rows, from: start) } }

    /// Makes the logos of the rows a scroll reaches next: five screens the
    /// way it moves, and one the other way. Channels that just arrived need the
    /// `visible` ones first, so they do not wait out the pause a passing row takes.
    private func prepareLogos(up: Bool, visible: Bool = false) {
        let below = Array(rows.upperBound..<rows.upperBound + (up ? 12 : 60))
        let above = Array((rows.lowerBound - (up ? 60 : 12)..<rows.lowerBound).reversed())
        let near = (visible ? Array(rows) : []) + (up ? above + below : below + above)
        LiveLogoTiles.shared.prepare(near.compactMap { store.channel(at: $0) }, source: settings.channelLogoSource, service: app.service)
    }

    /// How many rows get their logos while the guide rests.
    private static let logoStock = 800

    /// What starts that work over. The rows can still be on their way.
    private struct LogoStock: Hashable {
        let step: Int, isRead: Bool, source: ChannelLogoSource, paused: Bool
    }

    /// Makes the logos of the rows below, then of those above. A channel that opens needs the network more.
    private func stockLogos() async {
        guard !isLeaving, playback.live == nil, (try? await Task.sleep(for: .seconds(1.5))) != nil, let total = store.total else { return }
        // More pages can arrive during the wait. Only visit the rows we will prepare.
        let below = (rows.upperBound..<max(rows.upperBound, total)).prefix(Self.logoStock)
        let above = (0..<rows.lowerBound).reversed().prefix(Self.logoStock - below.count)
        let channels = (Array(below) + above).compactMap { store.channel(at: $0) }
        await LiveLogoTiles.shared.stock(channels, source: settings.channelLogoSource, service: app.service)
    }

    // MARK: Clock

    private func followTheClock() async {
        while !Task.isCancelled {
            let toMinute = 60 - Date.now.timeIntervalSince1970.truncatingRemainder(dividingBy: 60)
            guard (try? await Task.sleep(for: .seconds(toMinute))) != nil else { return }
            tick()
        }
    }

    private func tick() {
        now = .now
        let next = LiveGuideTimeline.start(for: now)
        // the guide moves on by a half hour only at rest at its start: a
        // viewer reading tonight's programs must not have them slide away.
        if next != start, scroll.x < 1 || now.timeIntervalSince(start) > LiveGuideTimeline.chunk { start = next }
    }
}

/// The half hours over the programs, and the day at the leading edge. Away
/// from now, the day becomes the way back.
private struct LiveGuideHeader: View {
    let layout: LiveGuideLayout
    let start: Date
    let now: Date
    let scroll: LiveGuideScroll
    let returnToNow: () -> Void

    @Environment(HapticsService.self) private var haptics

    var body: some View {
        let away = scroll.x > layout.x(LiveGuideTimeline.slot)
        HStack(spacing: 0) {
            Group {
                if away {
                    Button {
                        haptics.play(.selection)
                        returnToNow()
                    } label: {
                        HStack(spacing: Spacing.xxs) {
                            LucideIcon(.chevronLeft, size: 14, strokeWidth: 2.5)
                            Text("Now")
                        }
                        .navigatorFont(TypeRole.facts.face(.semibold))
                        .foregroundStyle(Palette.primary)
                        // the row is about 32 tall; the touch area reaches past it.
                        .frame(width: layout.tileWidth, height: layout.headerHeight, alignment: .leading)
                        .contentShape(Rectangle().inset(by: -8))
                    }
                    .cardButton()
                    .accessibilityLabel("Back to now")
                    .accessibilityIdentifier("live-guide-now")
                } else {
                    Text("Today")
                        .navigatorFont(TypeRole.facts.face(.semibold))
                        .foregroundStyle(Palette.foreground)
                        .frame(width: layout.tileWidth, alignment: .leading)
                        .accessibilityAddTraits(.isHeader)
                }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            Color.clear
                .frame(maxWidth: .infinity)
                .frame(height: layout.headerHeight)
                .overlay(alignment: .leading) { times }
                .clipped()
                .overlay(alignment: .bottomLeading) { nowMark }
        }
        .padding(.leading, layout.gutter)
        .padding(.bottom, LiveGuideLayout.gap)
        .background { ground.opacity(scroll.under) }
    }

    /// The rows dissolve as they go under the header, but the system's effect
    /// is weak at its lower edge, and the times are words with no glass.
    private var ground: some View {
        LinearGradient(stops: [0, 0.35, 0.85, 0.95, 0.95, 0.8, 0.4, 0.12, 0].enumerated().map { place, ink in
            .init(color: Palette.background.opacity(ink), location: Double(place) / 8)
        }, startPoint: .top, endPoint: .bottom)
        .padding(.vertical, -layout.headerHeight / 2)
        .allowsHitTesting(false)
    }

    /// Where the aired part of every row ends. The rows have no line of their
    /// own, since it would run behind the names.
    private var nowMark: some View {
        let half = LiveGuideLayout.nowMark.width / 2
        return LiveNowMark()
            .fill(Palette.primary)
            .frame(width: LiveGuideLayout.nowMark.width, height: LiveGuideLayout.nowMark.height)
            // the room before the first time keeps the mark whole on the hour.
            .offset(x: layout.x(now.timeIntervalSince(start)) - scroll.x)
            .frame(maxWidth: .infinity, alignment: .leading)
            .clipped()
            .padding(.leading, -half)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private var times: some View {
        let slot = layout.x(LiveGuideTimeline.slot)
        let first = max(0, Int(scroll.x / slot))
        let last = Int(LiveGuideTimeline.length / LiveGuideTimeline.slot)
        return ZStack(alignment: .leading) {
            // enough labels for the widest ipad.
            ForEach(first..<max(first, min(last, first + 12)), id: \.self) { index in
                let time = start.addingTimeInterval(Double(index) * LiveGuideTimeline.slot)
                let x = CGFloat(index) * slot - scroll.x
                LiveGuideTimeLabel(time: time, now: now)
                    .equatable()
                    // gone before the day beside it cuts it in half.
                    .opacity(1 + min(0, x) / 24)
                    .offset(x: x)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// The position changes every frame. Format the label only when its date changes.
private struct LiveGuideTimeLabel: View, Equatable {
    let time: Date
    let now: Date

    var body: some View {
        let clock = LiveTime.clock(time)
        let label = Calendar.current.isDate(time, inSameDayAs: now) ? clock : "\(LiveTime.day(time)) \(clock)"
        Text(label)
            .navigatorFont(.facts)
            .monospacedDigit()
            .foregroundStyle(Palette.mutedForeground)
            .lineLimit(1)
            .fixedSize()
    }
}

/// A triangle that points down, with soft corners.
private struct LiveNowMark: Shape {
    nonisolated func path(in rect: CGRect) -> Path {
        let radius: CGFloat = 1.25
        var path = Path()
        path.move(to: CGPoint(x: rect.midX, y: rect.minY))
        path.addArc(tangent1End: CGPoint(x: rect.maxX, y: rect.minY), tangent2End: CGPoint(x: rect.midX, y: rect.maxY), radius: radius)
        path.addArc(tangent1End: CGPoint(x: rect.midX, y: rect.maxY), tangent2End: CGPoint(x: rect.minX, y: rect.minY), radius: radius)
        path.addArc(tangent1End: CGPoint(x: rect.minX, y: rect.minY), tangent2End: CGPoint(x: rect.midX, y: rect.minY), radius: radius)
        path.closeSubpath()
        return path
    }
}

/// A channel's logo at the leading edge of its row. A tap watches it.
private struct LiveGuideChannel: View, Equatable {
    let store: LiveGuideStore
    let index: Int
    let frame: LiveLogoDisplay.Frame?
    let layout: LiveGuideLayout
    let watch: (LiveChannel, [LiveChannel]) -> Void

    nonisolated static func == (lhs: LiveGuideChannel, rhs: LiveGuideChannel) -> Bool {
        lhs.store === rhs.store && lhs.frame == rhs.frame && lhs.index == rhs.index && lhs.layout == rhs.layout
    }

    var body: some View {
        if let frame {
            let channel = frame.channel
            Button {
                watch(channel, store.lineup(around: index))
            } label: {
                LiveLogoTileView(frame: frame, size: CGSize(width: layout.tileWidth, height: layout.rowHeight))
            }
            .cardButton()
            .liveChannelMenu(channel, lineup: { store.lineup(around: index) })
            .accessibilityLabel([store.title(of: channel), channel.number.map { "channel \($0)" }, channel.hasFavorite ? "favorite" : nil]
                .compactMap { $0 }.joined(separator: ", "))
            .accessibilityHint("Watch channel")
            .accessibilityIdentifier("live-channel-\(channel.id)")
        } else {
            // the tile a channel has before its logo.
            let shape = RoundedRectangle(cornerRadius: Radius.large, style: .continuous)
            shape.fill(LiveChannelLogo.emptyColor)
                .overlay { shape.strokeBorder(LiveChannelLogo.edge, lineWidth: 1) }
                .frame(width: layout.tileWidth, height: layout.rowHeight)
                .accessibilityHidden(true)
        }
    }
}

/// A channel's name, on the first line of its programs. It stays at the logo
/// while they load, scroll and change under it. The logo and the programs say
/// it to VoiceOver.
private struct LiveGuideName: View, Equatable {
    let name: String?
    let index: Int
    let layout: LiveGuideLayout
    let isHere: Bool

    /// The ink of the name, and of the time beside it.
    static let ink = Palette.foreground.opacity(0.72)

    nonisolated static func == (lhs: LiveGuideName, rhs: LiveGuideName) -> Bool {
        lhs.name == rhs.name && lhs.index == rhs.index && lhs.layout == rhs.layout && lhs.isHere == rhs.isHere
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.xxs) {
            Text(name ?? " ")
                .navigatorFont(LiveGuideLayout.nameRole)
                .foregroundStyle(Self.ink)
                .lineLimit(1)
                .opacity(isHere ? 1 : 0)
                .overlay(alignment: .leading) { LiveGuideBar(index: index, share: 0.6, height: 10).opacity(isHere ? 0 : 1) }
            // the line of the title, so the name is on the first of the two.
            Text(verbatim: " ").navigatorFont(.cardTitle)
        }
        .frame(width: layout.nameRoom, height: layout.rowHeight, alignment: .leading)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// A bar where words will be. Its length differs from row to row.
private struct LiveGuideBar: View {
    let index: Int
    var share: CGFloat = 1
    let height: CGFloat

    private static let widths: [CGFloat] = [132, 96, 116, 84, 144]

    var body: some View {
        // the skeleton gray is the cell's own gray in dark mode, so this is a step up from it.
        RoundedRectangle(cornerRadius: height / 2)
            .fill(Palette.foreground.opacity(0.1))
            .frame(width: Self.widths[index % Self.widths.count] * share, height: height)
    }
}

// parity: browse.live-tv
/// One channel's programs. Equatable, and it reads the store itself, so a
/// scroll redraws only the rows that change.
private struct LiveGuideRow: View, Equatable {
    let store: LiveGuideStore
    let index: Int
    let frame: LiveLogoDisplay.Frame?
    let scroll: LiveGuideScroll
    let start: Date
    let now: Date
    let layout: LiveGuideLayout
    let watchChannel: (LiveChannel, [LiveChannel]) -> Void
    let showProgram: (LiveProgramInfo) -> Void
    init(store: LiveGuideStore, index: Int, frame: LiveLogoDisplay.Frame?, scroll: LiveGuideScroll, start: Date, now: Date, layout: LiveGuideLayout,
         watch: @escaping (LiveChannel, [LiveChannel]) -> Void, showInfo: @escaping (LiveProgramInfo) -> Void) {
        self.store = store
        self.index = index
        self.frame = frame
        self.scroll = scroll
        self.start = start
        self.now = now
        self.layout = layout
        watchChannel = watch
        showProgram = showInfo
    }

    nonisolated static func == (lhs: LiveGuideRow, rhs: LiveGuideRow) -> Bool {
        lhs.store === rhs.store && lhs.frame == rhs.frame && lhs.index == rhs.index
            && lhs.scroll === rhs.scroll && lhs.start == rhs.start && lhs.now == rhs.now && lhs.layout == rhs.layout
    }

    var body: some View {
        let channel = frame?.channel
        let end = start.addingTimeInterval(LiveGuideTimeline.length)
        let blocks = channel.map { store.blocks(for: $0, from: start, to: end) }
            ?? LiveGuideTimeline.blocks(channelID: "", programs: [], loaded: [], from: start, to: end)
        LiveGuideStrip(row: self, blocks: blocks, capacity: capacity(for: blocks), nameEnd: layout.nameEnd(channel.map(store.title) ?? "") + Spacing.s)
    }

    /// The largest number of events in any one window. Reuse a button for
    /// the next event only after its old event has left the window.
    private func capacity(for blocks: [LiveGuideBlock]) -> Int {
        let span = scroll.windowSize
        var lower = 0, count = 1
        for index in blocks.indices {
            let slot = Int(blocks[index].start.timeIntervalSince(start) / LiveGuideTimeline.slot)
            let edge = start.addingTimeInterval(Double(slot + 1 - span) * LiveGuideTimeline.slot)
            while blocks[lower].end <= edge { lower += 1 }
            count = max(count, index - lower + 1)
        }
        return count
    }
}

/// A sideways swipe changes the visible slice without rebuilding the day's schedule or measuring the name.
private struct LiveGuideStrip: View {
    let row: LiveGuideRow
    let blocks: [LiveGuideBlock]
    let capacity: Int
    let nameEnd: CGFloat

    private struct Place: Identifiable {
        let id: Int
        let index: Int
    }

    /// The part of the day that was still on its way when the row was drawn.
    @State private var waited: Wait?
    /// The name fades in once for the whole row, even when the schedule splits into cells.
    @State private var waitedName: Int?

    private struct Wait: Equatable {
        let row: Int
        let block: LiveGuideBlock
    }

    var body: some View {
        let slots = row.scroll.window(for: row.index).slots
        let from = row.start.addingTimeInterval(Double(slots.lowerBound) * LiveGuideTimeline.slot)
        let to = row.start.addingTimeInterval(Double(slots.upperBound) * LiveGuideTimeline.slot)
        let visible = blocks.indices.filter { blocks[$0].end > from && blocks[$0].start < to }
        // A circular set of places, like the vertical channel column. During a
        // resize the new window can arrive before the row updates its capacity.
        let size = max(capacity, visible.count)
        let places = visible.map { Place(id: $0 % size, index: $0) }.sorted { $0.id < $1.id }
        // what is on is known before the rest. a gap that is over by now must not hide it.
        let waits = visible.first { blocks[$0].content == .loading && blocks[$0].end > row.now }.map { Wait(row: row.index, block: blocks[$0]) }
        let shown = waited?.row == row.index ? waited : waits
        // At most one spare slot precedes the screen. Only events within reach of the pinned name
        // before the next slot boundary need to follow the scroll position.
        let reach = row.layout.x(Double(slots.lowerBound + 2) * LiveGuideTimeline.slot) + nameEnd
        ZStack(alignment: .topLeading) {
            if let shown {
                event(shown.block, reach: reach)
                    .id(shown.block.start)
                    .transition(.opacity)
            }
            ForEach(places) { place in
                let block = blocks[place.index]
                if block.content != .loading || block.end <= row.now {
                    event(block, reach: reach)
                        .opacity(shown.map { $0.block.start <= block.start } == true ? 0 : 1)
                }
            }
        }
        .frame(width: row.layout.width, height: row.layout.rowHeight, alignment: .topLeading)
        .onChange(of: row.frame == nil ? row.index : nil, initial: true) { _, missing in
            withAnimation(waitedName == row.index ? Motion.revealTile : nil) { waitedName = missing }
        }
        .onChange(of: waits, initial: true) { _, waits in
            withAnimation(waited?.row == row.index ? Motion.revealTile : nil) { waited = waits }
        }
    }

    private func event(_ block: LiveGuideBlock, reach: CGFloat) -> some View {
        LiveGuideEvent(row: row, block: block, nameEnd: nameEnd,
                       showsName: row.frame != nil && waitedName != row.index,
                       follows: row.layout.x(block.start.timeIntervalSince(row.start)) < reach)
            .equatable()
    }
}

/// Retain the button, its menu and its text while the event stays in the visible slice.
private struct LiveGuideEvent: View, Equatable {
    let row: LiveGuideRow
    let block: LiveGuideBlock
    let nameEnd: CGFloat
    let showsName: Bool
    let follows: Bool
    @Environment(\.colorScheme) private var scheme

    nonisolated static func == (lhs: LiveGuideEvent, rhs: LiveGuideEvent) -> Bool {
        lhs.block == rhs.block && lhs.follows == rhs.follows && lhs.showsName == rhs.showsName
            && lhs.nameEnd == rhs.nameEnd && lhs.row == rhs.row
    }

    private var layout: LiveGuideLayout { row.layout }
    private var now: Date { row.now }
    private var index: Int { row.index }
    private var frame: LiveLogoDisplay.Frame? { row.frame }

    private func isOn(_ block: LiveGuideBlock) -> Bool { block.start <= now && now < block.end }

    var body: some View {
        let start = row.start
        let channel = row.frame?.channel
        // the first program reaches under the logo.
        let lead = block.start <= start ? LiveGuideLayout.tuck : 0
        let width = max(2, layout.x(block.end.timeIntervalSince(block.start)) - LiveGuideLayout.gap)
        let x = layout.x(block.start.timeIntervalSince(start)) - lead
        Group {
            if let channel {
                let airing = isOn(block)
                let program = block.program
                let lineup = { row.store.lineup(around: index) }
                let showInfo = { (program: LiveProgram) in row.showProgram(LiveProgramInfo(channel: channel, program: program, lineup: lineup())) }
                Button {
                    if let program, !airing { showInfo(program) } else { row.watchChannel(channel, lineup()) }
                } label: {
                    label(block, channel: channel, width: width, lead: lead, x: x)
                }
                // a cell can be hours long. it shrinks by as much as a short one, or the
                // part on screen would slide toward a center that is far away.
                .cardButton(scale: 1 - (1 - Motion.episodePressScale) * min(1, 300 / (lead + width)))
                .liveChannelMenu(channel, lineup: lineup, showInfo: program.map { program in { showInfo(program) } }) {
                    preview(block, channel: channel)
                }
                .accessibilityLabel(spoken(block, channel: channel, airing: airing))
                .accessibilityHint(program != nil && !airing ? "Show program info" : "Watch channel")
                .accessibilityIdentifier(program.map { "live-program-\($0.id)" } ?? "live-row-\(channel.id)")
            } else {
                label(block, channel: nil, width: width, lead: lead, x: x)
                    .accessibilityHidden(true)
            }
        }
        .offset(x: x)
    }

    /// The cell over its hold menu. ios fits the whole cell on the screen, and
    /// a long one, such as a day without a schedule, would shrink to a line.
    private func preview(_ block: LiveGuideBlock, channel: LiveChannel) -> some View {
        HStack(spacing: 0) {
            if let frame {
                LiveLogoTileView(frame: frame, size: CGSize(width: layout.tileWidth, height: layout.rowHeight))
            }
            VStack(alignment: .leading, spacing: Spacing.xxs) {
                HStack(spacing: Spacing.s) {
                    Text(row.store.title(of: channel)).navigatorFont(LiveGuideLayout.nameRole)
                    if let program = block.program { Text(LiveTime.clock(program.start)).navigatorFont(.cardSubtitle).monospacedDigit().fixedSize() }
                }
                .foregroundStyle(LiveGuideName.ink)
                Text(block.program?.name ?? Self.noSchedule).navigatorFont(.cardTitle).foregroundStyle(Palette.foreground)
            }
            .lineLimit(1)
            .padding(.horizontal, Spacing.m)
            .frame(width: 208, alignment: .leading)
        }
        .background(colors(isOn: isOn(block)).rest)
    }

    /// The part of a cell before the time now, with what lies under the logo.
    private func aired(_ block: LiveGuideBlock, width: CGFloat, lead: CGFloat) -> CGFloat {
        let done = min(width, layout.x(now.timeIntervalSince(block.start)))
        return done > 0 ? lead + done : 0
    }

    /// The whole row has the channel's color, and a richer shade of it up to
    /// the time now. The program that is on has all of it, and the rest about
    /// half, so now is still the first thing to see.
    private func colors(isOn: Bool) -> (rest: Color, aired: Color) {
        let tile = frame?.result?.logo, dark = scheme == .dark
        let tint = dark ? tile?.dark : tile?.light
        let rest = tint?.color ?? Palette.muted
        let aired = tint?.aired ?? Palette.muted.mix(with: Palette.foreground, by: dark ? 0.08 : 0.05, in: .device)
        guard !isOn else { return (rest, aired) }
        let less = tint == nil ? 0.35 : 0.45
        return (rest.mix(with: Palette.background, by: less, in: .device), aired.mix(with: Palette.background, by: less, in: .device))
    }

    /// `width` is the program's time; `lead` is the part under the logo before it.
    private func label(_ block: LiveGuideBlock, channel: LiveChannel?, width: CGFloat, lead: CGFloat, x: CGFloat) -> some View {
        // without a program nothing says that the channel is on, so its cell is a quiet one.
        // one that the viewer looks for is as strong as what is on.
        let isOn = block.program.map { isOn(block) || row.store.isMatch($0) } ?? false
        let colors = colors(isOn: isOn), aired = aired(block, width: width, lead: lead)
        // what the end of a title fades into.
        let end = aired < lead + width ? colors.rest : colors.aired
        let shape = RoundedRectangle(cornerRadius: min(Radius.large, (lead + width) / 2), style: .continuous)
        return ZStack(alignment: .leading) {
            colors.rest
            colors.aired.frame(width: aired)
            // under 10 minutes there is no room for a word; the cell still opens the program.
            if width > Self.leastWords {
                words(block, isOn: isOn, nameEnd: nameEnd, width: width, startX: x + lead)
                    .padding(.leading, lead + Spacing.m)
                if follows {
                    // the end of a title that waits fades out. it sits past the cell's
                    // end until then, and costs less than a mask on every cell.
                    HStack(spacing: 0) {
                        LinearGradient(colors: [end.opacity(0), end], startPoint: .leading, endPoint: .trailing).frame(width: 16)
                        end.frame(width: Spacing.m)
                    }
                    .visualEffect { [width] content, proxy in
                        content.offset(x: Self.fade - min(Self.fade, Self.hidden(proxy, before: width - Self.fade)))
                    }
                    .padding(.leading, lead + width - Self.fade)
                }
            }
        }
        .frame(width: lead + width, height: layout.rowHeight, alignment: .leading)
        .overlay(alignment: .leading) {
            if follows {
                // Each button clips and scales its own slice of the pinned name.
                LiveGuideName(name: channel.map(row.store.title), index: index, layout: layout, isHere: showsName)
                    .equatable()
                    .visualEffect { [x] content, proxy in
                        // A later cell starts past the name, so its offset can be negative.
                        // On a bounce at the start, keep the name with the first cell.
                        let left = proxy.frame(in: .scrollView(axis: .horizontal)).minX
                        return content.offset(x: Spacing.m + max(-x, LiveGuideLayout.tuck - left))
                    }
            }
        }
        .clipShape(shape)
        .contentShape(shape)
    }

    /// The time on the line of the channel's name, and the title under it.
    private func words(_ block: LiveGuideBlock, isOn: Bool, nameEnd: CGFloat, width: CGFloat, startX: CGFloat) -> some View {
        // During a leading bounce the name moves with the first cell. Reserve the same
        // space for it even when the cell is entirely to the right of the logo.
        let minimum = max(0, nameEnd - Spacing.m - startX)
        let follows = self.follows
        return VStack(alignment: .leading, spacing: Spacing.xxs) {
            Text(block.program.map { LiveTime.clock($0.start) } ?? " ")
                .navigatorFont(.cardSubtitle)
                .monospacedDigit()
                .foregroundStyle(isOn ? LiveGuideName.ink : Palette.mutedForeground)
                .fixedSize()
                // the name lies over every program that slides under it, so the time keeps clear of
                // it, and goes when there is no room left in its own cell.
                .visualEffect { [width] content, proxy in
                    let pushed = follows ? max(minimum, Self.hidden(proxy, before: nameEnd)) : 0
                    // the fade at the end of the title comes in as the cell goes under the logo.
                    let end = min(Self.fade, max(Spacing.m, pushed + Spacing.m - nameEnd))
                    let room = width - Spacing.m - pushed - proxy.size.width - end
                    return content
                        .offset(x: pushed)
                        // quick, so that it does not rest half seen.
                        .opacity(max(0, min(1, 1 + room / Spacing.xs)))
                }
            title(block, isOn: isOn)
                .frame(width: width - Spacing.m * 2, alignment: .leading)
                // the title waits at the logo while its program slides under it, and
                // fades before there is too little left to read.
                .visualEffect { [width] content, proxy in
                    let hidden = follows ? Self.hidden(proxy, before: Spacing.m) : 0
                    let full = min(72, width)
                    return content
                        .offset(x: hidden)
                        .opacity(hidden > 0 ? max(0, min(1, (width - hidden - Self.leastWords) / (full - Self.leastWords))) : 1)
                }
        }
        .lineLimit(1)
    }

    @ViewBuilder private func title(_ block: LiveGuideBlock, isOn: Bool) -> some View {
        if block.content == .loading {
            // a space holds the line. what is on comes first, so only that part has a bar.
            Text(verbatim: " ").navigatorFont(.cardTitle)
                .overlay(alignment: .leading) { if self.isOn(block) { LiveGuideBar(index: index, height: 12) } }
        } else {
            Text(block.program?.name ?? Self.noSchedule)
                .navigatorFont(isOn ? .cardTitle : .cardTitle.face(.regular))
                .foregroundStyle(isOn ? Palette.foreground : Palette.mutedForeground)
        }
    }

    private static let noSchedule = "No schedule"
    /// The narrowest cell with words.
    nonisolated private static let leastWords: CGFloat = 48
    /// The fade at the end of a title, and the air after it.
    nonisolated private static let fade: CGFloat = 16 + Spacing.m

    /// How much of a program is under the logo, from a part of its cell that
    /// starts `before` points into it.
    nonisolated private static func hidden(_ proxy: GeometryProxy, before: CGFloat) -> CGFloat {
        max(0, LiveGuideLayout.tuck + before - proxy.frame(in: .scrollView(axis: .horizontal)).minX)
    }

    private func spoken(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool) -> String {
        let name = row.store.title(of: channel)
        guard let program = block.program else { return block.content == .loading ? name : "\(name), no schedule" }
        return "\(program.name), \(name), \(airing ? "on now, " : "")\(LiveTime.day(program.start)) \(LiveTime.range(program))"
    }
}
#endif
