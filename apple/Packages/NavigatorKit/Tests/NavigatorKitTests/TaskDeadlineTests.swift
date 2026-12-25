import Foundation
import Testing
@testable import NavigatorKit

struct TaskDeadlineTests {
    @Test func returnsAtTheLimitWhileTheTaskKeepsRunning() async {
        // the task cannot finish before the limit, however slow the machine is:
        // it waits for the test. a clock check failed on busy ci runners.
        let (release, open) = AsyncStream<Void>.makeStream()
        let slow = Task<Int, Never> {
            for await _ in release {}
            return Task.isCancelled ? 0 : 7
        }
        #expect(await TaskDeadline.value(of: slow, within: .milliseconds(100)) == nil)
        // the task was not cancelled: it still answers.
        open.finish()
        #expect(await slow.value == 7)
    }

    @Test func returnsTheValueWhenTheTaskFinishesFirst() async {
        let quick = Task<Int, Never> { 3 }
        #expect(await TaskDeadline.value(of: quick, within: .seconds(5)) == 3)
        let done = Task<Void, Never> {}
        #expect(await TaskDeadline.wait(for: done, within: .seconds(5)))
    }

    @Test func callerCancellationEndsTheWait() async {
        let slow = Task<Void, Never> { try? await Task.sleep(for: .seconds(60)) }
        let waiter = Task { await TaskDeadline.wait(for: slow, within: .seconds(60)) }
        try? await Task.sleep(for: .milliseconds(50))
        let started = ContinuousClock.now
        waiter.cancel()
        #expect(await waiter.value == false)
        // far below the limit, with room for a busy ci runner.
        #expect(ContinuousClock.now - started < .seconds(20))
        slow.cancel()
    }
}
