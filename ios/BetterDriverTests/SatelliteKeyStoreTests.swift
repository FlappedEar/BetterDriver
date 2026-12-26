import XCTest
@testable import BetterDriver

final class SatelliteKeyStoreTests: XCTestCase {
    func testMigrationReplacementAndRemovalAreIsolatedBySource() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let service = "test." + UUID().uuidString
        let store = SatelliteKeyStore(directory: dir, service: service)
        let name = "google-maps.key"
        let other = "maptiler.key"
        let file = dir.appendingPathComponent(name)
        defer {
            try? store.write("", name: name)
            try? store.write("", name: other)
            try? FileManager.default.removeItem(at: dir)
        }
        let old = "fake-old-" + UUID().uuidString
        let changed = "fake-new-" + UUID().uuidString
        try old.write(to: file, atomically: true, encoding: .utf8)
        XCTAssertEqual(try store.read(name), old)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        try store.write("fake-other", name: other)
        try store.write(" \(changed) ", name: name)
        let reopened = SatelliteKeyStore(directory: dir, service: service)
        XCTAssertEqual(try reopened.read(name), changed)
        try old.write(to: file, atomically: true, encoding: .utf8)
        XCTAssertEqual(try reopened.read(name), changed)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        try reopened.write("   ", name: name)
        XCTAssertNil(try store.read(name))
        XCTAssertEqual(try store.read(other), "fake-other")
        try store.write("", name: other)
        XCTAssertNil(try reopened.read(other))
    }

    func testFailedCleanupIsReportedAndNeverRemovesADirectory() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let path = dir.appendingPathComponent("maptiler.key")
        try FileManager.default.createDirectory(at: path, withIntermediateDirectories: true)
        let store = SatelliteKeyStore(directory: dir, service: "test." + UUID().uuidString)
        defer {
            try? FileManager.default.removeItem(at: dir)
            try? store.write("", name: "maptiler.key")
        }
        XCTAssertThrowsError(try store.write("fake-only", name: "maptiler.key"))
        XCTAssertThrowsError(try store.write("", name: "maptiler.key"))
        XCTAssertTrue(FileManager.default.fileExists(atPath: path.path))
    }
}
