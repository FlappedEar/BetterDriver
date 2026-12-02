import Foundation

/// The UI tests' evidence for a busy main thread (FBBD-528): XCTest fails a test with "Timed out while
/// evaluating UI query" when the app does not answer its accessibility snapshot, which the app answers
/// on the main thread. On GitHub's runners this happened right after a session's Summary opened
/// (CoachFlagTests, DataVideoTests), with nothing in the test's log to say why. In debug builds
/// started by a UI test (BD_UI_TEST, set by XCUIApplication.quiet()), a background thread asks the main thread to answer every half second and
/// logs each time it took longer than [slowSeconds]: "Hang main thread busy 4.2 s", with the app's
/// lines around it in the log (ios.yml prints them when a test fails). Release builds never run it.
enum MainThreadWatch {
    /// A wait longer than this is logged.
    static let slowSeconds = 2.0
    private static let lock = NSLock()
    private static var started = false

    static func startForUITests(log: LogWriter) {
        #if DEBUG
        guard ProcessInfo.processInfo.environment["BD_UI_TEST"] == "1" else { return }
        let first = lock.withLock { () -> Bool in
            defer { started = true }
            return !started
        }
        guard first else { return }
        let thread = Thread { run(log: log) }
        thread.name = "main-watch"
        thread.qualityOfService = .utility
        thread.start()
        #endif
    }

    private static func run(log: LogWriter) {
        while true {
            let answered = DispatchSemaphore(value: 0)
            let asked = Date()
            DispatchQueue.main.async { answered.signal() }
            if answered.wait(timeout: .now() + slowSeconds) == .timedOut {
                answered.wait()
                let busy = Date().timeIntervalSince(asked)
                log.write("W", "Hang", "main thread busy \(String(format: "%.1f", busy)) s")
            }
            Thread.sleep(forTimeInterval: 0.5)
        }
    }
}
