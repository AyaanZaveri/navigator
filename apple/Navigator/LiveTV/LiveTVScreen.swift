#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: browse.live-tv, browse.live-tv-search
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
        .tabRootTitle("Live TV", buttons: 2)
        .accessibilityIdentifier("live-tv")
    }
}

private struct LiveTVBrowser: View {
    let live: LiveTVModel

    @Environment(AppRouter.self) private var router
    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .subheadline) private var titleLine: CGFloat = 20
    @ScaledMetric(relativeTo: .caption) private var detailLine: CGFloat = 16
    @State private var chipPosition = ScrollPosition(idType: String.self)
    @State private var showsGroups = false
    /// `hasGroupList`, a moment later, so the button fades in with the groups.
    @State private var showsListButton = false
    @State private var info: LiveProgramInfo?
    /// The guide on screen: that of the last group, for the moment the next one needs for its channels.
    @State private var shown: LiveGuideStore?
    /// The field is in the place of the groups.
    @State private var isSearching = false
    @State private var query = ""
    @FocusState private var editing: Bool
    /// How many times the guide on screen has changed, so that a new one is over the old one.
    @State private var turns = 0

    /// What a change of the guide waits for.
    private struct Turn: Hashable {
        let guide: ObjectIdentifier, isLoading: Bool
    }

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(size: proxy.size)
            // the other tab roots' gutter, so the buttons and the guide share an edge.
            let gutter = PosterGridLayout(metrics: metrics, textScale: 1).gutter
            let layout = LiveGuideLayout(metrics: metrics, gutter: gutter, textLines: titleLine + detailLine + Spacing.xxs)
            // a guide of what was found takes over at once: it answers each letter.
            ZStack { content((term.isEmpty ? nil : live.found) ?? shown ?? live.guide, layout: layout, bottomInset: proxy.safeAreaInsets.bottom) }
                // rows run under the floating tab bar, as on every tab.
                .ignoresSafeArea(.container, edges: .bottom)
                // the groups and times stay put, so the hours and the
                // way to another group are there on any of thousands of rows.
                .modifier(PinnedOnTop {
                    groups(gutter: gutter)
                        .opacity(isSearching ? 0 : 1)
                        .disabled(isSearching)
                        .accessibilityHidden(isSearching)
                        // over the groups, so the guide stays where it is.
                        .overlay { if isSearching { searchRow(gutter: gutter).transition(.opacity) } }
                        .padding(.top, TabRootBar.contentGap(sizeClass))
                        .padding(.bottom, Spacing.s)
                })
        }
        .background(Palette.background)
        .task { await live.start() }
        .task(id: Turn(guide: ObjectIdentifier(live.guide), isLoading: live.guide.phase == .loading)) {
            let next = live.guide
            guard let shown else { return shown = next }
            guard shown !== next else { return }
            // most servers answer within a second, and loading rows for that long are only a flash.
            if next.phase == .loading, (try? await Task.sleep(for: .milliseconds(1200))) == nil { return }
            withAnimation(Motion.revealTile) {
                self.shown = next
                turns += 1
            }
        }
        .task(id: term) { await live.filterGuide(term) }
        // a group chosen from the list is a wish for that guide.
        .onChange(of: live.selected) { if isSearching { endSearch() } }
        .onChange(of: router.tab) { _, tab in
            if tab != .liveTV { editing = false }
        }
        .onChange(of: hasGroupList, initial: true) { before, has in
            withAnimation(before == has ? nil : Motion.revealTile) { showsListButton = has }
        }
        .tabBarRowControls {
            if sizeClass == .regular {
                searchButton.modifier(OwnGlassCircle())
                if showsListButton { groupListButton.modifier(OwnGlassCircle()) }
            } else {
                // one capsule on a phone, which leaves the title more room.
                HStack(spacing: 0) {
                    searchButton
                    if showsListButton { groupListButton }
                }
                .glassSurface(in: Capsule(), interactive: true, fallback: .fill(Palette.secondary))
            }
            TabBarRowSpacer()
            AccountPill()
        }
        // a phone's keyboard comes up where the tab bar is.
        .toolbarVisibility(editing && sizeClass != .regular ? .hidden : .automatic, for: .tabBar)
        .sheet(isPresented: $showsGroups) { LiveGroupSheet(live: live) }
        .sheet(item: $info) { LiveProgramSheet(info: $0) }
    }

    // MARK: Search

    private var term: String { isSearching ? query.trimmingCharacters(in: .whitespacesAndNewlines) : "" }

    private var searchButton: some View {
        Button {
            haptics.play(.selection)
            // ready before the first letter.
            Task { await live.prepareSearch(opened: true) }
            withAnimation(Motion.layerDissolve) { isSearching = true }
            editing = true
        } label: {
            LucideIcon(.search, size: 20)
                .foregroundStyle(Palette.foreground)
                .frame(width: AccountButton.size, height: AccountButton.size)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Search live TV")
        .accessibilityIdentifier("live-open-search")
    }

    private func searchRow(gutter: CGFloat) -> some View {
        HStack(spacing: Spacing.s) {
            SearchField(title: "Search channels and programs", prompt: "Search channels and programs", text: $query, identifier: "live-search",
                        focus: $editing, height: AccountButton.size)
                .frame(maxWidth: 560)
            Button {
                haptics.play(.selection)
                endSearch()
            } label: {
                LucideIcon(.x, size: 20)
                    .foregroundStyle(Palette.foreground)
                    .modifier(OwnGlassCircle())
            }
            .cardButton()
            .accessibilityLabel("Close search")
            .accessibilityIdentifier("live-search-close")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, gutter)
        // the field has to be there before it can take the keyboard. it also
        // appears when the viewer comes back to this tab, to see what was found.
        .onAppear { if query.isEmpty { editing = true } }
    }

    /// Search lists later programs with their times.
    private func showLater() {
        haptics.play(.selection)
        router.liveSearch = term
        router.tab = .search
    }

    private func endSearch() {
        editing = false
        withAnimation(Motion.layerDissolve) { isSearching = false }
        query = ""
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
                .frame(width: AccountButton.size, height: AccountButton.size)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Channel groups")
        .accessibilityValue(live.selected.label)
        .accessibilityIdentifier("live-open-groups")
    }

    private func groups(gutter: CGFloat) -> some View {
        ScrollView(.horizontal) {
            LazyHStack(spacing: Spacing.s) {
                ForEach(live.choices) { group in
                    let isOn = group == live.selected
                    FilterChip(selected: isOn, accessibilityLabel: group.label, identifier: "live-group-\(group.id)", compact: true, checks: false) {
                        live.select(group)
                    } label: { ink in
                        HStack(spacing: 6) {
                            // quiet, since many groups share one: the names and the flags are what people look for.
                            LiveGroupMark(icon: LiveGroupIcon(group), size: 18, ink: isOn ? ink : Palette.glassMutedForeground)
                            FilterChipText(title: group.label, ink: ink)
                        }
                        // a round flag is as far from the end as from the top.
                        .padding(.leading, -Spacing.xs)
                    }
                    .id(group.id)
                    .transition(.opacity)
                }
            }
            // the server's groups come after the first two, and nothing may pop in.
            .animation(Motion.revealTile, value: live.groups)
            .scrollTargetLayout()
            .padding(.horizontal, gutter)
        }
        .scrollPosition($chipPosition)
        .onChange(of: live.selected) { _, group in reveal(group, animated: true) }
        // the saved group, once the row has it.
        .onChange(of: live.groups?.count, initial: true) { reveal(live.selected, animated: false) }
        .filterChipRow()
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Channel groups")
        .accessibilityIdentifier("live-groups")
    }

    private func reveal(_ group: LiveChannelGroup, animated: Bool) {
        withAnimation(animated && !reduceMotion ? Motion.easeOut(0.25) : nil) { chipPosition.scrollTo(id: group.id, anchor: .center) }
    }

    // MARK: Guide

    @ViewBuilder private func content(_ guide: LiveGuideStore, layout: LiveGuideLayout, bottomInset: CGFloat) -> some View {
        switch guide.phase {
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
            if guide.total == 0, guide.phase != .loading {
                if guide.isSearch {
                    message(title: "Nothing on live TV", hint: "Try a channel, a show or a team.", icon: .search) { EmptyView() }
                } else if guide.group == .favorites {
                    message(title: "No favorite channels", hint: "Press and hold a channel, then choose Add to Favorites.") {
                        Button("Show all channels") {
                            haptics.play(.selection)
                            live.select(.all)
                        }
                        .navigatorButton(.secondary)
                        .accessibilityIdentifier("live-show-all")
                    }
                } else if guide.group == .all, !live.hiddenGroups.isEmpty {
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
                LiveGuide(store: guide, layout: layout, bottomInset: bottomInset + Spacing.xxl, isLeaving: !guide.isSearch && guide !== live.guide,
                          refresh: { if guide.isSearch { await guide.reload() } else { await live.refresh() } }, watch: watch, showInfo: { info = $0 }, showLater: showLater)
                    .background(Palette.background)
                    // another group starts at its top and at now.
                    .id(guide.id)
                    .scrollDismissesKeyboard(.immediately)
                    // it comes in over the old one, which stays until then, so the page does not get dark between them.
                    .transition(.asymmetric(insertion: .opacity, removal: .opacity.animation(.linear(duration: 0.01).delay(0.3))))
                    .zIndex(Double(turns))
            }
        }
    }

    private func watch(_ channel: LiveChannel, lineup: [LiveChannel]) {
        haptics.play(.impact)
        playback.watch(channel, lineup: lineup)
    }

    private func message<Actions: View>(title: String, hint: String, icon: Lucide = .tv, @ViewBuilder actions: @escaping () -> Actions) -> some View {
        ScrollView {
            LibraryMessage(title: title, hint: hint, icon: icon, identifier: "live-message", actions: actions)
        }
        .refreshable { await live.refresh() }
    }
}

/// Every group in one list with a search field, for a provider with many.
/// Edit turns each row into a switch that hides its group.
private struct LiveGroupSheet: View {
    let live: LiveTVModel

    @Environment(\.dismiss) private var dismiss
    @Environment(HapticsService.self) private var haptics
    @State private var query = ""
    @State private var editing: Bool
    @FocusState private var searching: Bool

    init(live: LiveTVModel) {
        self.live = live
        // with every group hidden there is none to choose, so open on the switches that bring them back.
        let groups = live.providerGroups
        _editing = State(initialValue: !groups.isEmpty && groups.allSatisfy { live.isHidden($0) })
    }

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

/// A country's flag, or a Lucide icon in the same space so the names line up.
private struct LiveGroupMark: View {
    let icon: LiveGroupIcon
    let ink: Color
    @ScaledMetric private var size: CGFloat

    // the sheet is glass over bright tiles, where gray is lost.
    init(icon: LiveGroupIcon, size: CGFloat = 22, ink: Color = Palette.foreground) {
        self.icon = icon
        self.ink = ink
        _size = ScaledMetric(wrappedValue: size, relativeTo: .body)
    }

    var body: some View {
        Group {
            switch icon {
            case let .flag(code):
                Image("flag-\(code)")
                    .resizable()
                    .clipShape(Circle())
            case let .symbol(symbol):
                LucideIcon(symbol, size: size * 20 / 22)
                    .foregroundStyle(ink)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
#endif
