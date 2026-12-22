#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: browse.live-tv
/// The Live TV tab: the server's channels as a guide, one group at a time.
/// The tab shows only when the server has live TV.
struct LiveTVScreen: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Group {
            if let live = app.liveTV {
                LiveTVBrowser(live: live)
                    .id(ObjectIdentifier(live))
            } else {
                Palette.background.ignoresSafeArea()
            }
        }
        .tabRootTitle("Live TV")
        .accessibilityIdentifier("live-tv")
    }
}

private struct LiveTVBrowser: View {
    let live: LiveTVModel

    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .subheadline) private var titleLine: CGFloat = 20
    @ScaledMetric(relativeTo: .caption) private var detailLine: CGFloat = 16
    @State private var chipPosition = ScrollPosition(idType: String.self)
    @State private var showsGroups = false
    @State private var info: LiveProgramInfo?

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(size: proxy.size)
            // the other tab roots' gutter, so the title and the guide share an edge.
            let gutter = PosterGridLayout(metrics: metrics, textScale: 1).gutter
            let layout = LiveGuideLayout(metrics: metrics, gutter: gutter, textLines: titleLine + detailLine + Spacing.xxs)
            // the title, groups and times stay put, so the hours and the
            // way to another group are there on any of thousands of rows.
            VStack(alignment: .leading, spacing: 0) {
                TabRootLargeTitle(gutter: gutter)
                groups(gutter: gutter)
                    .padding(.top, Spacing.m)
                    .padding(.bottom, Spacing.s)
                content(layout: layout, size: proxy.size, bottomInset: proxy.safeAreaInsets.bottom)
            }
            // rows run under the floating tab bar, as on every tab.
            .ignoresSafeArea(.container, edges: .bottom)
        }
        .background(Palette.background)
        .task { await live.start() }
        .toolbar {
            if sizeClass != .regular {
                if hasGroupList {
                    ToolbarItem(placement: .topBarTrailing) { groupListButton }
                    if #available(iOS 26, *) { ToolbarSpacer(.fixed, placement: .topBarTrailing) }
                }
                AccountToolbarItem()
            }
        }
        .tabBarRowControls {
            if hasGroupList { groupListButton.modifier(OwnGlassCircle(enabled: true)) }
            AccountPill()
        }
        .sheet(isPresented: $showsGroups) { LiveGroupSheet(live: live) }
        .sheet(item: $info) { LiveProgramSheet(info: $0) }
    }

    // MARK: Groups

    /// A long row of chips is slow to search, so a provider with many
    /// groups gets a list too.
    // it stays while a group is hidden, since it is the way to get one back.
    private var hasGroupList: Bool { live.choices.count > 8 || !live.hiddenGroups.isEmpty }

    private var groupListButton: some View {
        Button {
            haptics.play(.selection)
            showsGroups = true
        } label: {
            LucideIcon(.list, size: 20)
                .foregroundStyle(Palette.foreground)
        }
        .accessibilityLabel("Channel groups")
        .accessibilityValue(live.selected.label)
        .accessibilityIdentifier("live-open-groups")
    }

    private func groups(gutter: CGFloat) -> some View {
        ScrollView(.horizontal) {
            LazyHStack(spacing: Spacing.s) {
                ForEach(live.choices) { group in
                    FilterChip(group.label, selected: group == live.selected, identifier: "live-group-\(group.id)") {
                        live.select(group)
                    }
                    .id(group.id)
                }
            }
            .scrollTargetLayout()
            .padding(.horizontal, gutter)
        }
        .frame(height: ControlMetrics.minHeight)
        .scrollPosition($chipPosition)
        .onChange(of: live.selected) { _, group in reveal(group, animated: true) }
        // the saved group, once the row has it.
        .onChange(of: live.groups?.count, initial: true) { reveal(live.selected, animated: false) }
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Channel groups")
        .accessibilityIdentifier("live-groups")
    }

    private func reveal(_ group: LiveChannelGroup, animated: Bool) {
        withAnimation(animated && !reduceMotion ? Motion.easeOut(0.25) : nil) { chipPosition.scrollTo(id: group.id, anchor: .center) }
    }

    // MARK: Guide

    @ViewBuilder private func content(layout: LiveGuideLayout, size: CGSize, bottomInset: CGFloat) -> some View {
        let guide = live.guide
        switch guide.phase {
        case .loading where (guide.total ?? 0) == 0:
            skeletons(layout: layout, size: size)
        case .failed:
            message(title: "Could not load channels", hint: "Check your connection and try again.") {
                Button("Try again") {
                    haptics.play(.selection)
                    Task { await live.refresh() }
                }
                .navigatorButton(.secondary)
                .accessibilityIdentifier("live-retry")
            }
        default:
            if guide.total == 0 {
                if live.selected == .favorites {
                    message(title: "No favorite channels", hint: "Press and hold a channel, then choose Add to Favorites.") {
                        Button("Show all channels") {
                            haptics.play(.selection)
                            live.select(.all)
                        }
                        .navigatorButton(.secondary)
                        .accessibilityIdentifier("live-show-all")
                    }
                } else if live.selected == .all, !live.hiddenGroups.isEmpty {
                    message(title: "All groups are hidden", hint: "Show a group to see its channels.") {
                        Button("Edit groups") {
                            haptics.play(.selection)
                            showsGroups = true
                        }
                        .navigatorButton(.secondary)
                        .accessibilityIdentifier("live-show-groups")
                    }
                } else {
                    message(title: "No channels", hint: "Add a tuner or a playlist on your Jellyfin server. Then pull down to refresh.") { EmptyView() }
                }
            } else {
                LiveGuide(store: guide, layout: layout, bottomInset: bottomInset + Spacing.xxl,
                          refresh: { await live.refresh() }, watch: watch, showInfo: { info = $0 })
                    // another group starts at its top and at now.
                    .id(ObjectIdentifier(guide))
            }
        }
    }

    private func watch(_ channel: LiveChannel, lineup: [LiveChannel]) {
        haptics.play(.impact)
        playback.watch(channel, lineup: lineup)
    }

    private func message<Actions: View>(title: String, hint: String, @ViewBuilder actions: @escaping () -> Actions) -> some View {
        ScrollView {
            LibraryMessage(title: title, hint: hint, icon: .tv, identifier: "live-message", actions: actions)
        }
        .refreshable { await live.refresh() }
    }

    /// The guide's own rows, so the channels land in place.
    private func skeletons(layout: LiveGuideLayout, size: CGSize) -> some View {
        VStack(alignment: .leading, spacing: LiveGuideLayout.gap) {
            Color.clear.frame(height: LiveGuideLayout.headerHeight)
            ForEach(0..<max(1, Int(size.height / layout.pitch)), id: \.self) { _ in
                HStack(spacing: Spacing.s) {
                    LiveGuideSkeleton(width: layout.tileWidth, height: layout.rowHeight)
                    LiveGuideSkeleton(width: max(0, size.width - layout.tileWidth - layout.gutter - Spacing.s), height: layout.rowHeight)
                }
            }
        }
        .padding(.leading, layout.gutter)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .clipped()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading channels")
        .accessibilityIdentifier("live-loading")
    }
}

/// Every group in one list with a search field, for a provider with many.
/// Edit turns each row into a switch that hides its group.
private struct LiveGroupSheet: View {
    let live: LiveTVModel

    @Environment(\.dismiss) private var dismiss
    @Environment(HapticsService.self) private var haptics
    @State private var query = ""
    @State private var editing = false
    @FocusState private var searching: Bool

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    private var found: [LiveChannelGroup] {
        let groups = editing ? live.providerGroups : live.choices
        return term.isEmpty ? groups : groups.filter { $0.label.localizedStandardContains(term) }
    }

    var body: some View {
        let found = found
        NavigationStack {
            ScrollViewReader { reader in
                List {
                    Section {
                        ForEach(found) { group in
                            if editing { hideRow(group) } else { chooseRow(group) }
                        }
                    } header: {
                        if editing, !found.isEmpty { note(found) }
                    }
                }
                // the list's own margin is a section's; the field above is part of this one. the note brings its own.
                .contentMargins(.top, editing ? 0 : Spacing.s, for: .scrollContent)
                .onAppear {
                    if !editing { reader.scrollTo(live.selected.id, anchor: .center) }
                }
                // a new list for each mode: a kept one holds its place, which hides the note under the search field.
                .id(editing)
            }
            .overlay {
                if found.isEmpty {
                    LibraryMessage(title: "No groups found", hint: "Try another name.", icon: .search, identifier: "live-groups-empty") { EmptyView() }
                }
            }
            .modifier(PinnedOnTop {
                SearchField(title: "Search groups", prompt: "Search groups", text: $query, identifier: "live-groups-search",
                            focus: $searching, iconColor: Palette.foreground, height: ControlMetrics.minHeight)
                    .padding(.horizontal, Spacing.l)
                    .padding(.bottom, Spacing.xs)
            })
            .navigationTitle(editing ? "Edit groups" : "Channel groups")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // a tap on a group already chooses it, so there is nothing to confirm.
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton { dismiss() }
                        .accessibilityIdentifier("live-groups-close")
                }
                if !live.providerGroups.isEmpty {
                    ToolbarItem(placement: .primaryAction) {
                        if editing {
                            SheetConfirmButton(title: "Done") { edit(false) }
                                .accessibilityIdentifier("live-groups-done")
                        } else {
                            Button("Edit") { edit(true) }
                                .accessibilityLabel("Edit groups")
                                .accessibilityIdentifier("live-groups-edit")
                        }
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        // each change is saved at once, so closing the sheet any way keeps it.
        .onDisappear { live.applyHidden() }
        .accessibilityIdentifier("live-groups-sheet")
    }

    private func edit(_ editing: Bool) {
        haptics.play(.selection)
        query = ""
        self.editing = editing
        if !editing { live.applyHidden() }
    }

    private func chooseRow(_ group: LiveChannelGroup) -> some View {
        Button {
            haptics.play(.selection)
            live.select(group)
            dismiss()
        } label: {
            row(group) {
                if group == live.selected {
                    LucideIcon(.check, size: 18, strokeWidth: 2.5)
                        .foregroundStyle(Palette.primary)
                }
            }
        }
        .accessibilityAddTraits(group == live.selected ? .isSelected : [])
        .accessibilityIdentifier("live-group-row-\(group.id)")
    }

    private func hideRow(_ group: LiveChannelGroup) -> some View {
        let hidden = live.isHidden(group)
        return Button {
            haptics.play(hidden ? .toggleOn : .toggleOff)
            live.setHidden(!hidden, [group])
        } label: {
            row(group, dimmed: hidden) {
                LucideIcon(hidden ? .eyeOff : .eye, size: 20)
                    .foregroundStyle(hidden ? Palette.glassMutedForeground : Palette.foreground)
            }
        }
        .accessibilityValue(hidden ? "Hidden" : "Shown")
        .accessibilityHint(hidden ? "Shows this group" : "Hides this group")
        .accessibilityIdentifier("live-group-hide-\(group.id)")
    }

    /// What the eyes below do, with a quiet button for all of them at once.
    private func note(_ groups: [LiveChannelGroup]) -> some View {
        let hides = groups.contains { !live.isHidden($0) }
        let count = "\(groups.count) \(groups.count == 1 ? "group" : "groups")"
        return HStack(spacing: Spacing.m) {
            Text(term.isEmpty ? "Choose the groups to show in the guide and Search. Favorites always show." : "\(count) found")
                .font(TypeRole.footnote.font)
                .frame(maxWidth: .infinity, alignment: .leading)
            // a provider can send hundreds of groups: hide all, then show the few to keep.
            // with a search it acts on every row found, such as all the 24/7 groups.
            Button {
                haptics.play(hides ? .toggleOff : .toggleOn)
                live.setHidden(hides, groups)
            } label: {
                Text(hides ? "Hide all" : "Show all")
                    .font(TypeRole.control.font.weight(.semibold))
                    .fixedSize()
                    .frame(minHeight: ControlMetrics.minHeight)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(term.isEmpty ? (hides ? "Hide all groups" : "Show all groups") : (hides ? "Hide these \(count)" : "Show these \(count)"))
            .accessibilityIdentifier("live-groups-hide-all")
        }
        // the sheet is glass over bright tiles, where gray is lost.
        .foregroundStyle(Palette.foreground)
        .textCase(nil)
    }

    private func row<Mark: View>(_ group: LiveChannelGroup, dimmed: Bool = false, @ViewBuilder mark: () -> Mark) -> some View {
        HStack(spacing: Spacing.m) {
            LiveGroupMark(icon: LiveGroupIcon(group))
                .opacity(dimmed ? 0.5 : 1)
            Text(group.label)
                .font(TypeRole.row.font)
                .foregroundStyle(dimmed ? Palette.glassMutedForeground : Palette.foreground)
            Spacer(minLength: 0)
            mark()
        }
        .contentShape(Rectangle())
    }
}

/// Holds a view over a list, which scrolls under it and fades there.
private struct PinnedOnTop<Bar: View>: ViewModifier {
    @ViewBuilder let bar: () -> Bar

    func body(content: Content) -> some View {
        if #available(iOS 26, *) {
            content.safeAreaBar(edge: .top, spacing: 0, content: bar)
                .scrollEdgeEffectStyle(.soft, for: .top)
        } else {
            content.safeAreaInset(edge: .top, spacing: 0) { bar().background(.bar) }
        }
    }
}

/// A country's flag, or a Lucide icon in the same space so the names line up.
private struct LiveGroupMark: View {
    let icon: LiveGroupIcon

    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 22

    var body: some View {
        Group {
            switch icon {
            case let .flag(code):
                Image("flag-\(code)")
                    .resizable()
                    .clipShape(Circle())
                    // white flags need an edge on a light row.
                    .overlay { Circle().strokeBorder(Palette.border, lineWidth: 1) }
            case let .symbol(symbol):
                LucideIcon(symbol, size: size * 20 / 22)
                    // the sheet is glass over bright tiles, where gray is lost.
                    .foregroundStyle(Palette.foreground)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
#endif
