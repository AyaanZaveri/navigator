#if os(iOS)
import NavigatorKit
import SwiftUI

/// What the Download pill says and shows in each state. The title page uses
/// it for one file, and the downloaded title page for a whole show.
struct DownloadPillLabel: View {
    let phase: DownloadPhase
    var speed: String?
    /// The words before anything is saved.
    var idleTitle = "Download"
    var isFindingVersions = false
    /// Takes the place of "Download failed", such as "2 failed".
    var failure: String?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: Spacing.s) {
            // A wait of unknown length takes the system spinner; the ring
            // appears once there is progress to show.
            ZStack {
                if phase.shimmers {
                    ProgressView()
                        .controlSize(.small)
                } else {
                    DownloadRing(phase: phase, diameter: ControlMetrics.iconSize + 2)
                }
            }
            .frame(width: ControlMetrics.iconSize + 2, height: ControlMetrics.iconSize + 2)
            text
        }
        // A cancel or remove swaps the whole label as one piece, so
        // "Downloading 50%" and "Download" never overlap at different widths.
        .id(phase == .none)
        .transition(reduceMotion ? .opacity : AnyTransition(.blurReplace))
        // finishing moves instead: the label narrows, so the ring slides into
        // its new place while the text morphs. one spring for every part, so
        // the ring, its arc and the text travel together
        .animation(reduceMotion ? nil : DownloadMotion.finish, value: phase == .ready)
        // The status changes in place, as a system button's does. A fade
        // would show the old and new labels over each other at different
        // widths. The percent and the ring keep their own animations.
        .transaction { transaction in
            // only the removal animates; the item is leaving, so a snap read as a glitch
            if !transaction.removesDownload { transaction.animation = nil }
        }
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder private var text: some View {
        switch phase {
        case .none:
            ViewThatFits(in: .horizontal) {
                Text(idleTitle)
                Text("Download")
            }
        case .transferring(_?), .ready:
            // "Download" stays one text that never changes, so as the label
            // narrows it only slides with the ring. only the ending swaps,
            // with the same blur swap as the percent. morphing the whole line
            // drew the old and new words over each other at two positions.
            // the menu's label does not animate a swapped view, so both
            // phases share these texts instead of switching views
            let done = phase == .ready
            let ending = done ? "ed" : "ing \(phase.percent ?? 0)%"
            // The speed follows the percent while it fits on one line.
            let fullEnding = done ? ending : speed.map { "\(ending) · \($0)" } ?? ending
            ViewThatFits(in: .horizontal) {
                statusLine(ending: fullEnding, done: done)
                statusLine(ending: ending, done: done)
            }
        case .paused:
            Text(phase.percent.map { "Paused · \($0)%" } ?? "Paused")
                .monospacedDigit()
        case .failed:
            Text(failure ?? phase.label)
        case .preparing where isFindingVersions:
            // the full phrase when the pill has room; beside shuffle it
            // falls back to one word. voiceover always reads the full phrase
            ViewThatFits(in: .horizontal) {
                shimmer("Finding versions")
                shimmer("Searching")
            }
        case .waiting:
            // the full reason when the pill has room, as with the versions above
            ViewThatFits(in: .horizontal) {
                shimmer(phase.label)
                shimmer("Waiting")
            }
        case .preparing, .queued, .transferring(nil):
            shimmer(phase.label)
        }
    }

    private func shimmer(_ text: String) -> some View {
        ShimmerText(text: text, role: .action, color: Palette.mutedForeground, highlight: Palette.foreground)
    }

    /// "Downloading 45%" or "Downloaded", as a fixed stem and an ending.
    private func statusLine(ending: String, done: Bool) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 0) {
            Text("Download")
            // the hidden text sets the width, so the label narrows on the
            // finish spring. the visible endings sit over it and only change
            // opacity: the menu's label animates that, but not a swapped text,
            // and a per-letter roll from "ing 98%" to "ed" read as broken
            Text(done ? "ed" : ending)
                .monospacedDigit()
                .hidden()
                .overlay(alignment: .leading) {
                    ZStack(alignment: .leading) {
                        // the percent holds at 99 until the file is ready, so
                        // 99 is what was on screen. state kept for it inside
                        // the menu's label did not update reliably
                        Text(done ? "ing 99%" : ending)
                            .monospacedDigit()
                            // no digit roll while it fades, or the roll plays
                            // through the fade
                            .contentTransition(reduceMotion || done ? .identity : .numericText())
                            .animation(reduceMotion ? nil : Motion.easeOut(0.2), value: ending)
                            // the exit runs shorter than the enter, so the two
                            // endings barely overlap
                            .opacity(done ? 0 : 1)
                            .blur(radius: done && !reduceMotion ? 2 : 0)
                            .animation(reduceMotion ? nil : Motion.easeOut(0.15), value: done)
                        Text("ed")
                            .opacity(done ? 1 : 0)
                            .blur(radius: done || reduceMotion ? 0 : 2)
                            .animation(reduceMotion ? nil : DownloadMotion.finish, value: done)
                    }
                    .fixedSize()
                }
        }
        .fixedSize()
    }
}
#endif
