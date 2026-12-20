// Sample the display independently of WebKit. A display link would itself
// request a cadence and could change the behavior under test.
#import <AppKit/AppKit.h>

int main(void) {
    @autoreleasepool {
        if (NSScreen.screens.count != 1) {
            fprintf(stderr, "Use a single display for --display.\n");
            return 1;
        }
        NSScreen *screen = NSScreen.screens.firstObject;
        double last = screen.lastDisplayUpdateTimestamp;
        setlinebuf(stdout);
        while (getppid() != 1) {
            @autoreleasepool {
                double current = screen.lastDisplayUpdateTimestamp;
                // The same update can be reported with sub-millisecond jitter.
                if (current - last > 0.001) {
                    printf("%.3f %.3f\n", NSDate.date.timeIntervalSince1970 * 1000,
                           (current - last) * 1000);
                    last = current;
                }
                [NSRunLoop.mainRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.002]];
            }
        }
    }
}
