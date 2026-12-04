// Post a trackpad-like vertical flick at a screen point: a 0.3 s gesture
// followed by momentum events, with the phases WebKit and Chromium expect.
import CoreGraphics
import Foundation

guard CommandLine.arguments.count == 4,
      let x = Double(CommandLine.arguments[2]),
      let y = Double(CommandLine.arguments[3]) else { exit(2) }
guard CGPreflightPostEventAccess() else {
    print("unavailable: event posting permission")
    exit(0)
}
let direction: Int32
switch CommandLine.arguments[1] {
case "flick-down": direction = -1
case "flick-up": direction = 1
default: exit(2)
}
let point = CGPoint(x: x, y: y)
let source = CGEventSource(stateID: .hidSystemState)
CGEvent(mouseEventSource: source, mouseType: .mouseMoved, mouseCursorPosition: point, mouseButton: .left)?.post(tap: .cghidEventTap)
Thread.sleep(forTimeInterval: 0.15)

// CGEventField raw values: 88 continuous, 99 scroll phase, 123 momentum phase.
func wheel(_ delta: Int32, phase: Int64, momentum: Int64) {
    guard let event = CGEvent(scrollWheelEvent2Source: source, units: .pixel, wheelCount: 1, wheel1: delta * direction, wheel2: 0, wheel3: 0) else { return }
    event.location = point
    event.setIntegerValueField(CGEventField(rawValue: 88)!, value: 1)
    event.setIntegerValueField(CGEventField(rawValue: 99)!, value: phase)
    event.setIntegerValueField(CGEventField(rawValue: 123)!, value: momentum)
    event.post(tap: .cghidEventTap)
}
let interval = 1.0 / 120.0
// Finger on the trackpad: began, changed (accelerating), ended.
wheel(0, phase: 1, momentum: 0)
for step in 0..<36 {
    Thread.sleep(forTimeInterval: interval)
    wheel(Int32(6 + min(step, 18) * 2), phase: 2, momentum: 0)
}
Thread.sleep(forTimeInterval: interval)
wheel(0, phase: 4, momentum: 0)
// Momentum: begin, continue (decaying), end.
var velocity = 42.0
wheel(Int32(velocity), phase: 0, momentum: 1)
while velocity >= 1 {
    Thread.sleep(forTimeInterval: interval)
    velocity *= 0.965
    wheel(Int32(velocity.rounded()), phase: 0, momentum: 2)
}
wheel(0, phase: 0, momentum: 3)
print("posted")
