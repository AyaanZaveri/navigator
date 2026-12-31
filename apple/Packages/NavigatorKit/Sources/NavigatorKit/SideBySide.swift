import Foundation

/// Works on the parts of a list at the same time, one for each fast core, and
/// puts the answers together in the list's order.
// a search over a whole guide is the same work thirty thousand times. four parts are enough: a phone has two fast cores,
// and the page still has to draw.
@concurrent
func sideBySide<Item: Sendable, Answer: Sendable>(_ items: [Item], atLeast least: Int = 1000,
                                                  _ work: @escaping @Sendable (ArraySlice<Item>) -> [Answer]) async -> [Answer] {
    let parts = min(4, ProcessInfo.processInfo.activeProcessorCount), size = max(least, (items.count + parts - 1) / parts)
    guard items.count > size else { return work(items[...]) }
    return await withTaskGroup(of: (Int, [Answer]).self) { group in
        for from in stride(from: 0, to: items.count, by: size) {
            group.addTask { (from, work(items[from..<min(items.count, from + size)])) }
        }
        var answers: [(from: Int, found: [Answer])] = []
        for await answer in group { answers.append(answer) }
        return answers.sorted { $0.from < $1.from }.flatMap(\.found)
    }
}
