#if os(iOS)
import NavigatorKit
import SwiftUI

/// Every size in the guide, from the window width and the text size.
struct LiveGuideLayout: Equatable {
    let gutter: CGFloat
    /// The channel column.
    let tileWidth: CGFloat
    let rowHeight: CGFloat
    let pointsPerMinute: CGFloat

    /// Between rows and between programs. A logo has none before its
    /// programs, so a channel and what is on it read as one strip.
    static let gap: CGFloat = Spacing.xs
    /// How far the programs reach under the logo, so they show behind its round corners.
    static let tuck: CGFloat = 20
    static let headerHeight: CGFloat = 32
    /// The mark of the time now, in the header. Its round corners take about 2 points off the width.
    static let nowMark = CGSize(width: 12, height: 7)

    init(metrics: LayoutMetrics, gutter: CGFloat, textLines: CGFloat) {
        self.gutter = gutter
        // two lines of text with 12 above and below, and never under 60.
        rowHeight = max(60, (textLines + Spacing.xxl).rounded())
        // the player's 3:2 tile, since most logos are wide. at the largest
        // text sizes the programs need the width more.
        tileWidth = min((rowHeight * 1.5).rounded(), metrics.isRoomy ? 132 : 104)
        // about an hour across a phone, and three or more across an ipad.
        pointsPerMinute = metrics.isRoomy ? 6 : 5
    }

    var pitch: CGFloat { rowHeight + Self.gap }
    var width: CGFloat { x(LiveGuideTimeline.length) }
    func x(_ seconds: TimeInterval) -> CGFloat { CGFloat(seconds / 60) * pointsPerMinute }
    func seconds(_ x: CGFloat) -> TimeInterval { Double(x / pointsPerMinute) * 60 }
}

/// Where the guide is scrolled sideways, apart from the guide's own state,
/// so the time header follows a drag without redrawing the rows.
@MainActor
@Observable
final class LiveGuideScroll {
    var x: CGFloat = 0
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
    let refresh: () async -> Void
    let watch: (LiveChannel, [LiveChannel]) -> Void
    let showInfo: (LiveProgramInfo) -> Void

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(HapticsService.self) private var haptics
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var now = Date.now
    @State private var start = LiveGuideTimeline.start(for: .now)
    private static let initialRows = 0..<16
    @State private var rows = initialRows
    @State private var logos = initialRows.map { _ in LiveLogoDisplay() }
    @State private var slots = 0..<8
    @State private var scroll = LiveGuideScroll()
    @State private var sideways = ScrollPosition(edge: .leading)
    @State private var viewport: CGFloat = 0

    var body: some View {
        // the guide draws its own loading rows, so the times are there at
        // once and the channels land in place.
        let loading = store.phase == .loading && (store.total ?? 0) == 0
        let total = loading ? Self.loadingRows : store.total ?? 0
        VStack(spacing: 0) {
            LiveGuideHeader(layout: layout, start: start, now: now, scroll: scroll) {
                withAnimation(reduceMotion ? nil : Motion.easeOut(0.35)) { sideways.scrollTo(x: 0) }
            }
            ScrollView {
                HStack(alignment: .top, spacing: -LiveGuideLayout.tuck) {
                    // the logos lie over the programs, which slide under them.
                    channels(total: total).zIndex(1)
                    ScrollView(.horizontal) {
                        programs(total: total)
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
                    .onScrollGeometryChange(for: Range<Int>.self) { visibleSlots($0) } action: { _, slots in
                        self.slots = slots
                        load()
                    }
                }
                .padding(.leading, layout.gutter)
                .padding(.bottom, bottomInset)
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
        }
        .onChange(of: store.total, initial: true) { load() }
        .onChange(of: settings.channelLogoSource, initial: true) { prepareLogos(up: false, visible: true) }
        // the first channels after a jump arrive when no row has moved.
        .onChange(of: store.channel(at: rows.upperBound - 1) == nil) { prepareLogos(up: false, visible: true) }
        // in steps, since a list of the next rows is not worth making for each one.
        .onChange(of: rows.lowerBound / 6) { old, new in prepareLogos(up: new < old) }
        .onChange(of: start) { load() }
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
    }

    // a row that leaves one end becomes the next one at the other end. making
    // new views for each row took many times longer than a frame.
    private func places(total: Int) -> [Place] {
        let shown = rows.clamped(to: 0..<total)
        let count = max(1, rows.count)
        // in the order of the places, not of the rows, so none of them moves in the list.
        return shown.map { Place(id: $0 % count, index: $0) }.sorted { $0.id < $1.id }
    }

    private func channels(total: Int) -> some View {
        ZStack(alignment: .topLeading) {
            ForEach(places(total: total)) { place in
                LiveGuideChannel(store: store, index: place.index, logo: logos[place.id], layout: layout, watch: watch)
                    .equatable()
                    .offset(y: CGFloat(place.index) * layout.pitch)
                    .accessibilitySortPriority(Double(-place.index))
            }
        }
        .frame(width: layout.tileWidth, height: height(total), alignment: .topLeading)
    }

    private func programs(total: Int) -> some View {
        ZStack(alignment: .topLeading) {
            ForEach(places(total: total)) { place in
                LiveGuideRow(store: store, index: place.index, logo: logos[place.id], slots: slots,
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
        let count = min(total, Int((geometry.containerSize.height / layout.pitch).rounded(.up)) + 1 + spare * 2)
        let first = Int((geometry.visibleRect.minY / layout.pitch).rounded(.down)) - spare
        let lower = min(max(0, first), total - count)
        return lower..<lower + count
    }

    /// The visible half hours and one on each side.
    private func visibleSlots(_ geometry: ScrollGeometry) -> Range<Int> {
        let slot = layout.x(LiveGuideTimeline.slot)
        let count = Int((geometry.containerSize.width / slot).rounded(.up)) + 1
        let first = Int((max(0, geometry.contentOffset.x) / slot).rounded(.down))
        let last = Int(LiveGuideTimeline.length / LiveGuideTimeline.slot)
        return max(0, first - 1)..<max(1, min(last, first + count + 1))
    }

    private func load() {
        store.show(rows: rows,
                   from: start.addingTimeInterval(Double(slots.lowerBound) * LiveGuideTimeline.slot),
                   to: start.addingTimeInterval(Double(slots.upperBound) * LiveGuideTimeline.slot))
    }

    /// Makes the logos of the rows a scroll reaches next: five screens the
    /// way it moves, and one the other way. Channels that just arrived need the
    /// `visible` ones first, so they do not wait out the pause a passing row takes.
    private func prepareLogos(up: Bool, visible: Bool = false) {
        let below = Array(rows.upperBound..<rows.upperBound + (up ? 12 : 60))
        let above = Array((rows.lowerBound - (up ? 60 : 12)..<rows.lowerBound).reversed())
        let near = (visible ? Array(rows) : []) + (up ? above + below : below + above)
        LiveLogoTiles.shared.prepare(near.compactMap { store.channel(at: $0) }, source: settings.channelLogoSource, service: app.service)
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
                        // the row is 32 tall; the touch area reaches past it.
                        .frame(width: layout.tileWidth, height: LiveGuideLayout.headerHeight, alignment: .leading)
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
                .frame(height: LiveGuideLayout.headerHeight)
                .overlay(alignment: .leading) { times }
                .clipped()
                .overlay(alignment: .bottomLeading) { nowMark }
        }
        .padding(.leading, layout.gutter)
        .background(alignment: .bottom) { Palette.border.frame(height: 1).opacity(0.6) }
        .background(Palette.background)
        .padding(.bottom, LiveGuideLayout.gap)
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
                Text(label(time))
                    .navigatorFont(.facts)
                    .monospacedDigit()
                    .foregroundStyle(Palette.mutedForeground)
                    .lineLimit(1)
                    .fixedSize()
                    .offset(x: CGFloat(index) * slot - scroll.x)
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// The first label of a new day names it, so 12:30 AM is not read as today's.
    private func label(_ time: Date) -> String {
        let clock = LiveTime.clock(time)
        return Calendar.current.isDate(time, inSameDayAs: now) ? clock : "\(LiveTime.day(time)) \(clock)"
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

/// The program fill is a step stronger up to the time now. It lies over
/// the words, which only gain contrast from it.
private struct LiveAiredFill: View {
    let width: CGFloat

    var body: some View {
        // at 10% the detail line drops under 4.5:1.
        Palette.foreground.opacity(0.08)
            .frame(width: width)
            .allowsHitTesting(false)
    }
}

/// A channel at the leading edge of its row. A tap watches it.
private struct LiveGuideChannel: View, Equatable {
    let store: LiveGuideStore
    let index: Int
    let logo: LiveLogoDisplay
    let layout: LiveGuideLayout
    let watch: (LiveChannel, [LiveChannel]) -> Void

    nonisolated static func == (lhs: LiveGuideChannel, rhs: LiveGuideChannel) -> Bool {
        lhs.store === rhs.store && lhs.logo === rhs.logo && lhs.index == rhs.index && lhs.layout == rhs.layout
    }

    var body: some View {
        if let channel = store.channel(at: index) {
            Button {
                watch(channel, store.lineup(around: index))
            } label: {
                LiveChannelLogo(channel: channel, size: CGSize(width: layout.tileWidth, height: layout.rowHeight), guideDisplay: logo)
            }
            .cardButton()
            .liveChannelMenu(channel, lineup: { store.lineup(around: index) })
            .accessibilityLabel([channel.name, channel.number.map { "channel \($0)" }, channel.hasFavorite ? "favorite" : nil]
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

// parity: browse.live-tv
/// One channel's programs. Equatable, and it reads the store itself, so a
/// scroll redraws only the rows that change.
private struct LiveGuideRow: View, Equatable {
    let store: LiveGuideStore
    let index: Int
    let logo: LiveLogoDisplay
    @Environment(AppSettings.self) private var settings
    @Environment(\.colorScheme) private var scheme
    /// The half hours to draw.
    let slots: Range<Int>
    let start: Date
    let now: Date
    let layout: LiveGuideLayout
    let watchChannel: (LiveChannel, [LiveChannel]) -> Void
    let showProgram: (LiveProgramInfo) -> Void

    init(store: LiveGuideStore, index: Int, logo: LiveLogoDisplay, slots: Range<Int>, start: Date, now: Date, layout: LiveGuideLayout,
         watch: @escaping (LiveChannel, [LiveChannel]) -> Void, showInfo: @escaping (LiveProgramInfo) -> Void) {
        self.store = store
        self.index = index
        self.logo = logo
        self.slots = slots
        self.start = start
        self.now = now
        self.layout = layout
        watchChannel = watch
        showProgram = showInfo
    }

    nonisolated static func == (lhs: LiveGuideRow, rhs: LiveGuideRow) -> Bool {
        lhs.store === rhs.store && lhs.logo === rhs.logo && lhs.index == rhs.index
            && lhs.slots == rhs.slots && lhs.start == rhs.start && lhs.now == rhs.now && lhs.layout == rhs.layout
    }

    private struct Cell: Identifiable {
        let id: Int
        let block: LiveGuideBlock
    }

    /// The programs on screen, by their place in the row, so the next channel
    /// to take the row reuses the cells.
    private func cells(_ channel: LiveChannel) -> [Cell] {
        let from = start.addingTimeInterval(Double(slots.lowerBound) * LiveGuideTimeline.slot)
        let to = start.addingTimeInterval(Double(slots.upperBound) * LiveGuideTimeline.slot)
        return store.blocks(for: channel, from: start, to: start.addingTimeInterval(LiveGuideTimeline.length))
            .filter { $0.end > from && $0.start < to }
            .enumerated().map { Cell(id: $0.offset, block: $0.element) }
    }

    var body: some View {
        if let channel = store.channel(at: index) {
            ZStack(alignment: .topLeading) {
                ForEach(cells(channel)) { cell in
                    let width = layout.x(cell.block.end.timeIntervalSince(cell.block.start)) - LiveGuideLayout.gap
                    // the first program reaches under the logo.
                    let lead = cell.block.start <= start ? LiveGuideLayout.tuck : 0
                    self.cell(cell.block, channel: channel, width: max(2, width), lead: lead)
                        .offset(x: layout.x(cell.block.start.timeIntervalSince(start)) - lead)
                }
            }
            .frame(width: layout.width, height: layout.rowHeight, alignment: .topLeading)
        } else {
            LiveGuideLoadingRow(index: index, slots: slots, nowX: layout.x(now.timeIntervalSince(start)), layout: layout)
        }
    }

    @ViewBuilder private func cell(_ block: LiveGuideBlock, channel: LiveChannel, width: CGFloat, lead: CGFloat) -> some View {
        switch block.content {
        // a row that waits for its schedule already names its channel, on
        // the same cell, so the program lands in place.
        case .loading where !(block.start <= now && now < block.end):
            ZStack(alignment: .leading) {
                Palette.muted
                LiveAiredFill(width: aired(block, width: width, lead: lead))
            }
            .frame(width: lead + width, height: layout.rowHeight, alignment: .leading)
            .clipShape(RoundedRectangle(cornerRadius: min(Radius.large, (lead + width) / 2), style: .continuous))
                .accessibilityHidden(true)
        case .loading, .unknown, .program:
            let airing = block.start <= now && now < block.end
            let program = block.program
            let lineup = { store.lineup(around: index) }
            let showInfo = { (program: LiveProgram) in showProgram(LiveProgramInfo(channel: channel, program: program, lineup: lineup())) }
            Button {
                if let program, !airing { showInfo(program) } else { watchChannel(channel, lineup()) }
            } label: {
                label(block, channel: channel, airing: airing, width: width, lead: lead)
            }
            // a cell can be hours long. it shrinks by as much as a short one, or the
            // part on screen would slide toward a center that is far away.
            .cardButton(scale: 1 - (1 - Motion.episodePressScale) * min(1, 300 / (lead + width)))
            .liveChannelMenu(channel, lineup: lineup, showInfo: program.map { program in { showInfo(program) } }) {
                preview(block, channel: channel, airing: airing)
            }
            .accessibilityLabel(spoken(block, channel: channel, airing: airing))
            .accessibilityHint(program != nil && !airing ? "Show program info" : "Watch channel")
            .accessibilityIdentifier(program.map { "live-program-\($0.id)" } ?? "live-row-\(channel.id)")
        }
    }

    /// The cell over its hold menu. ios fits the whole cell on the screen, and
    /// a long one, such as a day without a schedule, would shrink to a line.
    private func preview(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool) -> some View {
        HStack(spacing: 0) {
            LiveChannelLogo(channel: channel, size: CGSize(width: layout.tileWidth, height: layout.rowHeight), guideDisplay: logo)
            VStack(alignment: .leading, spacing: Spacing.xxs) {
                Text(title(block, channel: channel)).navigatorFont(.cardTitle).foregroundStyle(Palette.foreground)
                Text(detail(block, channel: channel, airing: airing)).navigatorFont(.cardSubtitle).monospacedDigit()
                    .foregroundStyle(Palette.mutedForeground)
            }
            .lineLimit(1)
            .padding(.horizontal, Spacing.m)
            .frame(width: 208, alignment: .leading)
        }
        .background(programFill(block, channel: channel, airing: airing))
    }

    /// The part of a cell before the time now, with what lies under the logo.
    private func aired(_ block: LiveGuideBlock, width: CGFloat, lead: CGFloat) -> CGFloat {
        let done = min(width, layout.x(now.timeIntervalSince(block.start)))
        return done > 0 ? lead + done : 0
    }

    private func programFill(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool) -> Color {
        // a channel without a schedule is still on now.
        guard airing, block.content != .loading,
              let tile = logo.shown(channel, source: settings.channelLogoSource),
              let tint = scheme == .dark ? tile.darkTint : tile.lightTint else { return Palette.muted }
        return Color(tint)
    }

    /// `width` is the program's time; `lead` is the part under the logo before it.
    private func label(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool, width: CGFloat, lead: CGFloat) -> some View {
        let fill = programFill(block, channel: channel, airing: airing)
        let inset = min(Spacing.m, width / 6)
        let shape = RoundedRectangle(cornerRadius: min(Radius.large, (lead + width) / 2), style: .continuous)
        let aired = aired(block, width: width, lead: lead)
        // color means on now. nothing says how long that lasts without a
        // schedule, so the color ends an hour from now, not at the end of the day.
        let fades = airing && block.content == .unknown
        let end = fades ? Palette.muted : fill
        return ZStack(alignment: .leading) {
            if fades {
                LinearGradient(stops: [.init(color: fill, location: min(1, aired / (lead + width))),
                                       .init(color: end, location: min(1, (aired + layout.x(60 * 60)) / (lead + width)))],
                               startPoint: .leading, endPoint: .trailing)
            } else {
                fill
            }
            // under 10 minutes there is no room for a word; the cell still opens the program.
            if width > Self.leastWords {
                VStack(alignment: .leading, spacing: Spacing.xxs) {
                    Text(title(block, channel: channel))
                        .navigatorFont(.cardTitle)
                        .foregroundStyle(airing ? Palette.foreground : Palette.mutedForeground)
                    Text(detail(block, channel: channel, airing: airing))
                        .navigatorFont(.cardSubtitle)
                        .monospacedDigit()
                        .foregroundStyle(Palette.mutedForeground)
                }
                .lineLimit(1)
                .frame(width: width - inset * 2, alignment: .leading)
                // the name waits at the logo while its program slides under it, and
                // fades before there is too little left to read.
                .visualEffect { [width] content, proxy in
                    let hidden = Self.hidden(proxy, before: inset)
                    let full = min(72, width)
                    return content
                        .offset(x: hidden)
                        .opacity(hidden > 0 ? max(0, min(1, (width - hidden - Self.leastWords) / (full - Self.leastWords))) : 1)
                }
                .padding(.leading, lead + inset)
                // the end of a name that waits fades out. it sits past the cell's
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
            LiveAiredFill(width: aired)
        }
        .frame(width: lead + width, height: layout.rowHeight, alignment: .leading)
        .clipShape(shape)
        .contentShape(shape)
    }

    /// The narrowest cell with words.
    nonisolated private static let leastWords: CGFloat = 48
    /// The fade at the end of a name, and the air after it.
    nonisolated private static let fade: CGFloat = 16 + Spacing.m

    /// How much of a program is under the logo, from a part of its cell that
    /// starts `before` points into it.
    nonisolated private static func hidden(_ proxy: GeometryProxy, before: CGFloat) -> CGFloat {
        max(0, LiveGuideLayout.tuck + before - proxy.frame(in: .scrollView(axis: .horizontal)).minX)
    }

    private func title(_ block: LiveGuideBlock, channel: LiveChannel) -> String {
        // with no schedule the row still says which channel it is.
        block.program?.name ?? (block.start <= now ? channel.name : "No information")
    }

    /// What is on now names its channel, since logos are often unclear;
    /// what comes later gives its time.
    private func detail(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool) -> String {
        guard let program = block.program else {
            // a space keeps the name on its line until the schedule arrives.
            return block.content == .loading ? " " : block.start <= now ? "No schedule" : channel.name
        }
        return airing ? channel.name : LiveTime.clock(program.start)
    }

    private func spoken(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool) -> String {
        guard let program = block.program else { return block.content == .loading ? channel.name : "\(channel.name), no schedule" }
        return "\(program.name), \(channel.name), \(airing ? "on now, " : "")\(LiveTime.day(program.start)) \(LiveTime.range(program))"
    }
}

/// The programs of a channel that has not loaded: the guide's own cells,
/// with bars where the words will be.
private struct LiveGuideLoadingRow: View {
    let index: Int
    /// The half hours to draw.
    let slots: Range<Int>
    let nowX: CGFloat
    let layout: LiveGuideLayout

    /// The lengths of the programs in half hours, for six rows that differ,
    /// as a real schedule does. Each repeats through the day.
    private static let lengths = [[2, 1, 3], [1, 2, 2], [3, 2], [1, 1, 4], [2, 2, 1], [4, 2]]
    private static let titleWidths: [CGFloat] = [132, 96, 116, 84, 144]

    private struct Cell: Identifiable {
        /// Its place in the row.
        let id: Int
        let x: CGFloat
        let width: CGFloat
    }

    private var cells: [Cell] {
        let lengths = Self.lengths[index % Self.lengths.count]
        let slot = layout.x(LiveGuideTimeline.slot)
        var cells: [Cell] = [], start = 0, place = 0
        while start < slots.upperBound {
            let length = lengths[place % lengths.count]
            if start + length > slots.lowerBound {
                cells.append(Cell(id: place, x: CGFloat(start) * slot, width: CGFloat(length) * slot - LiveGuideLayout.gap))
            }
            start += length
            place += 1
        }
        return cells
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            ForEach(cells) { cell in
                self.cell(cell).offset(x: cell.x - lead(cell))
            }
        }
        .frame(width: layout.width, height: layout.rowHeight, alignment: .topLeading)
        .accessibilityHidden(true)
    }

    private func cell(_ cell: Cell) -> some View {
        let lead = lead(cell)
        let title = min(Self.titleWidths[(index + cell.id) % Self.titleWidths.count], cell.width - Spacing.m * 2)
        return ZStack(alignment: .leading) {
            Palette.muted
            LiveAiredFill(width: nowX > cell.x ? lead + min(cell.width, nowX - cell.x) : 0)
            VStack(alignment: .leading, spacing: Spacing.xxs) {
                bar(width: title, height: 12, line: TypeRole.cardTitle.lineHeight ?? 20)
                bar(width: title * 0.6, height: 10, line: TypeRole.cardSubtitle.lineHeight ?? 16)
            }
            .padding(.leading, lead + Spacing.m)
        }
        .frame(width: lead + cell.width, height: layout.rowHeight, alignment: .leading)
        .clipShape(RoundedRectangle(cornerRadius: Radius.large, style: .continuous))
    }

    /// The first program reaches under the logo.
    private func lead(_ cell: Cell) -> CGFloat { cell.x == 0 ? LiveGuideLayout.tuck : 0 }

    private func bar(width: CGFloat, height: CGFloat, line: CGFloat) -> some View {
        // the skeleton gray is the cell's own gray in dark mode, so these are a step up from it.
        RoundedRectangle(cornerRadius: height / 2)
            .fill(Palette.foreground.opacity(0.1))
            .frame(width: width, height: height)
            .frame(height: line)
    }
}
#endif
