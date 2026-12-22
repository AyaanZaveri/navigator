import Testing
@testable import NavigatorKit

@Suite("Volume swipe")
struct SwipeVolumeTests {
    @Test("An output that follows the system never touches the player's volume")
    func follows() {
        var volume = SwipeVolume()
        let askedFirst = volume.ask(0.3, system: 0.8)
        #expect(askedFirst == 0.3)
        let switchedFirst = volume.settle(wanted: 0.3, before: 0.8, system: 0.3)
        #expect(!switchedFirst)
        // a coarse output that stopped a step away still moved.
        let switchedSecond = volume.settle(wanted: 0.1, before: 0.8, system: 0.25)
        #expect(!switchedSecond)
        #expect(!volume.usesPlayer)
        #expect(volume.gain == 1)
        #expect(volume.heard(system: 0.3) == 0.3)
    }

    @Test("An output that ignores the change hands the swipe to the player")
    func refuses() {
        var volume = SwipeVolume()
        _ = volume.ask(0.2, system: 0.8)
        let switchedFirst = volume.settle(wanted: 0.2, before: 0.8, system: 0.8)
        #expect(switchedFirst)
        #expect(volume.usesPlayer)
        #expect(abs(volume.heard(system: 0.8) - 0.2) < 1e-9)
        // from here only the player changes, and never above the output.
        let askedFirst = volume.ask(0.4, system: 0.8)
        #expect(askedFirst == nil)
        #expect(abs(volume.gain - 0.5) < 1e-9)
        let askedSecond = volume.ask(1, system: 0.8)
        #expect(askedSecond == nil)
        #expect(volume.heard(system: 0.8) == 0.8)
        let askedThird = volume.ask(0, system: 0.8)
        #expect(askedThird == nil)
        #expect(volume.gain == 0)
    }

    @Test("A small change or a refused raise is no reason to switch")
    func keepsTheSystem() {
        var volume = SwipeVolume()
        let switchedFirst = volume.settle(wanted: 0.75, before: 0.8, system: 0.8)
        #expect(!switchedFirst)
        let switchedSecond = volume.settle(wanted: 1, before: 0.8, system: 0.8)
        #expect(!switchedSecond)
        #expect(!volume.usesPlayer)
    }

    @Test("A new output starts on the system volume at full gain")
    func newOutput() {
        var volume = SwipeVolume()
        volume.useThePlayer(wanted: 0.1, system: 0.5)
        #expect(volume.usesPlayer)
        volume.outputChanged()
        #expect(volume == SwipeVolume())
        let askedFirst = volume.ask(0.6, system: 0.5)
        #expect(askedFirst == 0.6)
    }

    @Test("A muted output does not leave the player silent")
    func muted() {
        var volume = SwipeVolume()
        volume.useThePlayer(wanted: 0.5, system: 0)
        #expect(volume.gain == 1)
        #expect(volume.heard(system: 0) == 0)
    }
}
