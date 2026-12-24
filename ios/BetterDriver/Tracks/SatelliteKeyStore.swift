import Foundation
import Security

/// One non-synchronizing, device-only Keychain item per source. Only successful writes retire a legacy file.
final class SatelliteKeyStore {
    private let directory: URL
    private let service: String
    private let lock = NSLock()

    init(directory: URL, service: String) {
        self.directory = directory
        self.service = service
    }

    private enum Failure: Error { case keychain, invalidData }

    private func query(_ name: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: name,
        ]
    }

    func read(_ name: String) throws -> String? {
        lock.lock()
        defer { lock.unlock() }
        var request = query(name)
        request[kSecReturnData as String] = true
        var item: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &item)
        switch status {
        case errSecSuccess:
            guard let data = item as? Data, let key = String(data: data, encoding: .utf8) else {
                throw Failure.invalidData
            }
            try retireLegacy(name)
            return key
        case errSecItemNotFound:
            let file = directory.appendingPathComponent(name)
            guard FileManager.default.fileExists(atPath: file.path) else { return nil }
            let value = try String(contentsOf: file, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines)
            try replace(value, name: name)
            return value.isEmpty ? nil : value
        default:
            throw Failure.keychain
        }
    }

    func write(_ value: String, name: String) throws {
        lock.lock()
        defer { lock.unlock() }
        try replace(value.trimmingCharacters(in: .whitespacesAndNewlines), name: name)
    }

    private func replace(_ value: String, name: String) throws {
        let request = query(name)
        if value.isEmpty {
            // A leftover file must never restore a deleted key on the next launch.
            try retireLegacy(name)
            let status = SecItemDelete(request as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw Failure.keychain }
            return
        }
        let attributes: [String: Any] = [
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]
        var status = SecItemUpdate(request as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(request.merging(attributes) { _, value in value } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw Failure.keychain }
        try retireLegacy(name)
    }

    private func retireLegacy(_ name: String) throws {
        let file = directory.appendingPathComponent(name)
        var directoryFlag: ObjCBool = false
        if FileManager.default.fileExists(atPath: file.path, isDirectory: &directoryFlag) {
            guard !directoryFlag.boolValue else { throw Failure.invalidData }
            try FileManager.default.removeItem(at: file)
        }
    }
}
