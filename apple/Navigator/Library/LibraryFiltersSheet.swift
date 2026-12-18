#if os(iOS)
// the library tab is iphone and ipad only; apple tv browses from home and search.
import NavigatorKit
import SwiftUI

/// The filters sheet: watched state, favorites, genres, decades and age
/// ratings. Each change applies to the grid behind it after a short pause,
/// so there is no Apply step.
struct LibraryFiltersSheet: View {
    let model: LibraryBrowserModel

    @Environment(\.dismiss) private var dismiss
    @Environment(HapticsService.self) private var haptics

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Spacing.xl) {
                    // one of four, so the segmented control Search uses for
                    // its result type, not toggling chips.
                    VStack(alignment: .leading, spacing: Spacing.s) {
                        heading("Watched")
                        Picker("Watched", selection: Binding(get: { filters.watch }, set: { watch in
                            haptics.play(.selection)
                            update { $0.watch = watch }
                        })) {
                            ForEach(LibraryWatchFilter.allCases, id: \.self) { watch in
                                Text(watch.label)
                                    .navigatorFont(.control)
                                    .tag(watch)
                            }
                        }
                        .pickerStyle(.segmented)
                        .controlSize(.large)
                        .frame(minHeight: ControlMetrics.railHeight)
                        .accessibilityIdentifier("library-filter-watch")
                    }
                    Toggle("Favorites only", isOn: Binding(
                        get: { filters.favoritesOnly },
                        set: { value in
                            haptics.play(value ? .toggleOn : .toggleOff)
                            update { $0.favoritesOnly = value }
                        }
                    ))
                    .navigatorFont(TypeRole.bodyMedium.face(.semibold))
                    .tint(Palette.primary)
                    .accessibilityIdentifier("library-filter-favorites")
                    options
                }
                .padding(.horizontal, Spacing.xl)
                .padding(.top, Spacing.s)
                .padding(.bottom, Spacing.xxl)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigationTitle("Filters")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if filters.isActive {
                        Button("Clear") {
                            haptics.play(.selection)
                            model.clearFilters()
                        }
                        .accessibilityLabel("Clear filters")
                        .accessibilityIdentifier("library-filters-clear")
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    // the live count, so the sheet says what closing will show.
                    // it holds the last count while the next one loads.
                    Button(showLabel) { dismiss() }
                        .monospacedDigit()
                        .disabled(shownCount == 0)
                        .accessibilityIdentifier("library-filters-done")
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .task { if model.filterOptions == nil { model.loadFilterOptions() } }
        .onChange(of: model.store.total, initial: true) { _, total in
            if let total { lastCount = total }
        }
        .accessibilityIdentifier("library-filters")
    }

    private var filters: LibraryFilters { model.preferences.filters }

    /// The latest count the store has, kept while a new filter loads.
    @State private var lastCount: Int?

    private var shownCount: Int? { model.store.total ?? lastCount }

    private var showLabel: String {
        guard let count = shownCount else { return "Done" }
        return count == 0 ? "No titles" : "Show \(LibraryGrid.count(count))"
    }

    private func update(_ change: (inout LibraryFilters) -> Void) {
        var next = filters
        change(&next)
        model.setFilters(next)
    }

    @ViewBuilder private var options: some View {
        if let options = model.filterOptions {
            if !options.genres.isEmpty {
                group("Genres") {
                    ForEach(options.genres, id: \.self) { genre in
                        FilterChip(genre, selected: filters.genres.contains(genre),
                                   identifier: "library-filter-genre-\(genre)") {
                            update { $0.toggleGenre(genre) }
                        }
                    }
                }
            }
            if !options.decades.isEmpty {
                group("Decades") {
                    ForEach(options.decades, id: \.self) { decade in
                        let label = LibraryFilterOptions.decadeLabel(decade)
                        FilterChip(label, selected: filters.decades.contains(decade),
                                   identifier: "library-filter-decade-\(decade)") {
                            update { $0.toggleDecade(decade) }
                        }
                    }
                }
            }
            if !options.officialRatings.isEmpty {
                group("Ratings") {
                    ForEach(options.officialRatings, id: \.self) { rating in
                        FilterChip(rating, selected: filters.officialRatings.contains(rating),
                                   identifier: "library-filter-rating-\(rating)") {
                            update { $0.toggleOfficialRating(rating) }
                        }
                    }
                }
            }
        } else if model.filterOptionsFailed {
            VStack(alignment: .leading, spacing: Spacing.m) {
                Text("Could not load genres, decades and ratings.")
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
                Button("Try again") { model.loadFilterOptions() }
                    .navigatorButton(.secondary)
                    .accessibilityIdentifier("library-filters-retry")
            }
        } else {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding(.vertical, Spacing.xxl)
                .accessibilityLabel("Loading filters")
        }
    }

    /// A group as the stream filter pane draws one: its heading, then the
    /// chips flowing onto as many lines as they need.
    private func group<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: Spacing.s) {
            heading(title)
            FlowLayout(spacing: Spacing.s) {
                content()
            }
        }
    }

    private func heading(_ title: String) -> some View {
        Text(title)
            .navigatorFont(TypeRole.bodyMedium.face(.semibold))
            .foregroundStyle(Palette.foreground)
            .accessibilityAddTraits(.isHeader)
    }
}
#endif
