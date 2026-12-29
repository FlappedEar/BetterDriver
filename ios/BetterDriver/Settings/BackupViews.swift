import BetterDriverCore
import SwiftUI
import UniformTypeIdentifiers

extension UTType {
    /// A backup of the app's data (FBBD-156, FBBD-372), the file Android's Back up writes.
    static let bdbackup = UTType(exportedAs: "com.flappedear.betterdriver.backup")
    /// One track with its lines (FBBD-80, FBBD-372), the file Android's track Share writes.
    static let bdtrack = UTType(exportedAs: "com.flappedear.betterdriver.track")
}

/// The shared core's backup and track files (FBBD-372): the iPhone writes and reads the files the
/// Android app writes and reads, with the same checks and merge rules.
enum BackupBridge {
    static let backups = IosBackups(base: AppFolders.base.path)
    static let tracks = IosTrackShare(tracksRoot: AppFolders.tracks.path)
    static let tag = "Backups"

    /// Where files to hand to the share sheet or the file mover are written.
    static var outbox: URL { FileManager.default.temporaryDirectory.appendingPathComponent("backup", isDirectory: true) }

    /// Before anything reads the data: finishes a restore the app was stopped in, as Android. Returns
    /// whether the data may be used; false while a committed restore stays unfinished (FBBD-476).
    @discardableResult
    static func finishOrClear() -> Bool {
        let usable = backups.finishOrClear { AppLog.e(tag, $0) }
        if !usable { AppLog.e(tag, "restore unfinished: the app stays closed until it is finished") }
        return usable
    }

    /// BetterDriver-backup-2026-10-31.bdbackup, with today's local date, as Android names it.
    static func fileName(_ now: Date = Date()) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return BackupTexts.shared.fileName(isoDate: f.string(from: now))
    }

    /// When the backup was made and with which version, as Android shows it.
    static func made(_ s: BackupSummary) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_GB")
        f.dateFormat = "d MMM yyyy, HH:mm"
        let at = f.string(from: Date(timeIntervalSince1970: Double(s.createdUtcMillis) / 1000))
        return BackupTexts.shared.made(at: at, appVersion: s.appVersion)
    }
}

/// Back up and Restore in Settings › App (FBBD-372), as Android's Backups: the work runs off the
/// main thread; the last result stays as a line under the rows.
@MainActor
final class BackupModel: ObservableObject {
    static let shared = BackupModel()

    struct Line: Equatable {
        var text: String
        var fraction: Double?
        var running = false
        var failed = false
    }

    struct Offer: Identifiable {
        let id = UUID()
        let backup: StagedBackup
    }

    @Published var line: Line?
    @Published var asking = false
    @Published var sessions: (count: Int, bytes: Int64)?
    /// A written backup waiting for the user to pick where it goes.
    @Published var written: URL?
    /// A checked backup waiting for Merge or Replace.
    @Published var offer: Offer?
    var running: Bool { line?.running == true }

    func askBackUp() {
        sessions = nil
        asking = true
        Task.detached {
            let size = BackupBridge.backups.sessionsSize()
            await MainActor.run { self.sessions = (Int(size.count), size.bytes) }
        }
    }

    func backUp(includeSessions: Bool) {
        asking = false
        line = Line(text: "Backing up…", fraction: 0, running: true)
        let name = BackupBridge.fileName()
        Task.detached {
            do {
                let path = try BackupBridge.backups.write(
                    outRoot: BackupBridge.outbox.path, fileName: name, includeSessions: includeSessions,
                    appVersion: AppInfo.version
                ) { done, total in
                    let f = total.int64Value > 0 ? Double(done.int64Value) / Double(total.int64Value) : 0
                    Task { @MainActor in self.line = Line(text: "Backing up…", fraction: f, running: true) }
                }
                AppLog.i(BackupBridge.tag, "backup written: \(name), sessions \(includeSessions)")
                await MainActor.run {
                    self.line = Line(text: "Choose where to keep it…", running: true)
                    self.written = URL(fileURLWithPath: path)
                }
            } catch {
                AppLog.w(BackupBridge.tag, "backup failed: \(error.localizedDescription)")
                await MainActor.run { self.line = Line(text: "Backup failed: \(error.localizedDescription)", failed: true) }
            }
        }
    }

    /// The file mover's answer for [written].
    func moved(_ result: Result<URL, Error>) {
        written = nil
        switch result {
        case .success:
            line = Line(text: "Backed up.")
        case .failure(let error):
            line = Line(text: "Backup failed: \(error.localizedDescription)", failed: true)
        }
        try? FileManager.default.removeItem(at: BackupBridge.outbox)
    }

    /// The file mover was closed without a place: nothing was kept.
    func notMoved() {
        guard written != nil else { return }
        written = nil
        line = Line(text: "Backup not saved.", failed: true)
        try? FileManager.default.removeItem(at: BackupBridge.outbox)
    }

    /// Checks the backup at [url], then offers Merge or Replace.
    func open(_ url: URL) {
        guard !running, offer == nil, RestoreGate.shared.canWrite else { return }
        line = Line(text: "Checking the backup…", fraction: 0, running: true)
        Task.detached {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            do {
                let staged = try BackupBridge.backups.open(path: url.path) { done, total in
                    let f = total.int64Value > 0 ? Double(done.int64Value) / Double(total.int64Value) : 0
                    Task { @MainActor in self.line = Line(text: "Checking the backup…", fraction: f, running: true) }
                }
                AppLog.i(BackupBridge.tag, "backup checked: \(url.lastPathComponent)")
                await MainActor.run {
                    self.line = nil
                    self.offer = Offer(backup: staged)
                }
            } catch {
                AppLog.w(BackupBridge.tag, "restore failed: \(error.localizedDescription)")
                // Failed after its commit and not finished on the spot: nothing may use the data now.
                let blocked = BackupBridge.backups.blocked
                await MainActor.run {
                    self.line = Line(text: "Restore failed: \(error.localizedDescription)", failed: true)
                    if blocked { RestoreGate.shared.block() }
                }
            }
        }
    }

    func restore(replace: Bool) {
        guard let o = offer else { return }
        let gate = RestoreGate.shared
        guard !RecordingController.shared.isRecording, !SessionsModel.shared.busyForRestore,
              TrackImportModel.shared.differs == nil, gate.beginRestore() else {
            cancel()
            line = Line(text: "Finish recording, importing or editing before restoring. Try again.", failed: true)
            return
        }
        offer = nil
        line = Line(text: "Restoring…", running: true)
        Task.detached {
            let resultLine: Line
            do {
                let result = try BackupBridge.backups.restore(backup: o.backup, replace: replace)
                let text = BackupTexts.shared.result(r: result)
                AppLog.i(BackupBridge.tag, "restored (\(replace ? "replace" : "merge")): \(text)")
                resultLine = Line(text: text)
            } catch {
                AppLog.w(BackupBridge.tag, "restore interrupted: \(error.localizedDescription)")
                if BackupBridge.backups.blocked {
                    resultLine = Line(text: "Restore is unfinished. Try again to finish restoring.")
                } else {
                    resultLine = Line(text: "Restore failed before any data changed. \(error.localizedDescription)", failed: true)
                }
            }
            let blocked = BackupBridge.backups.blocked
            await MainActor.run {
                self.line = resultLine
                gate.finishRestore(blocked: blocked) {
                    SettingsModel.shared.reload()
                    NotificationCenter.default.post(name: .tracksChanged, object: nil)
                    SessionsModel.shared.reload()
                }
            }
        }
    }

    /// The restore sheet was closed: the checked backup is dropped, nothing changes.
    func cancel() {
        guard let o = offer else { return }
        offer = nil
        Task.detached { BackupBridge.backups.discard(backup: o.backup) }
    }
}

/// Back up and Restore, two rows of Settings › App as on Android, then the progress or result line.
/// Both are off while a session records.
struct BackupRows: View {
    @ObservedObject private var model = BackupModel.shared
    @EnvironmentObject private var recorder: RecordingController
    @State private var picking = false

    var body: some View {
        let idle = !recorder.isRecording && !model.running
        let detail = recorder.isRecording ? "Not while recording" : nil
        ListRow("Back up", value: detail ?? "To a file", action: idle ? { model.askBackUp() } : nil)
            .accessibilityIdentifier("backUp")
        ListRow("Restore", value: detail ?? "From a file", action: idle ? { picking = true } : nil)
            .accessibilityIdentifier("restore")
            // Here, not with the other prompts: one view holds one file importer.
            .fileImporter(isPresented: $picking, allowedContentTypes: [.bdbackup, .data]) { result in
                if case .success(let url) = result { model.open(url) }
            }
        if let line = model.line {
            VStack(alignment: .leading, spacing: 4) {
                if line.running {
                    if let f = line.fraction { ProgressView(value: f) } else { ProgressView().frame(maxWidth: .infinity) }
                }
                DimText(line.text, color: line.failed ? TrackColors.loss : Palette.onSurfaceVariant)
                    .accessibilityIdentifier("backupLine")
            }
            .padding(.vertical, 8)
        }
    }
}

/// The sheets and pickers of Back up and Restore, at the app's top so a backup opened from Files
/// or AirDrop gets its restore sheet too.
struct BackupPrompts: ViewModifier {
    @ObservedObject private var model = BackupModel.shared

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $model.asking) {
                BackupDialog(sessions: model.sessions, onBackUp: { model.backUp(includeSessions: $0) }) {
                    model.asking = false
                }
                    .presentationDetents([.medium])
            }
            .sheet(item: $model.offer, onDismiss: { model.cancel() }) { offer in
                RestoreSheet(summary: offer.backup.summary, onMerge: { model.restore(replace: false) }) {
                    model.restore(replace: true)
                }
            }
            .fileMover(
                isPresented: Binding(get: { model.written != nil }, set: { if !$0 { model.notMoved() } }),
                file: model.written
            ) { model.moved($0) }
    }
}

/// Before the file is written: what goes in, and "Include sessions" with their count and size.
private struct BackupDialog: View {
    let sessions: (count: Int, bytes: Int64)?
    let onBackUp: (Bool) -> Void
    let onCancel: () -> Void
    @State private var include = false

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 16) {
                Text(BackupTexts.shared.WhatGoesIn).foregroundStyle(Palette.onBackground)
                Toggle(isOn: $include) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Include sessions (without video)").foregroundStyle(Palette.onBackground)
                        DimText(BackupTexts.shared.sessionsOption(
                            count: sessions.map { KotlinInt(int: Int32($0.count)) }, bytes: sessions?.bytes ?? 0
                        ))
                    }
                }
                .tint(Palette.accent)
                .accessibilityIdentifier("includeSessions")
                Spacer()
            }
            .padding(16)
            .background(Palette.background)
            .navigationTitle("Back up")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: onCancel) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Choose file") { onBackUp(include) }.accessibilityIdentifier("chooseFile")
                }
            }
        }
    }
}

/// The restore sheet, as Android's: when the checked backup was made and what it holds, then Merge
/// (recommended) or Replace, which asks once more. Closing it changes nothing.
private struct RestoreSheet: View {
    let summary: BackupSummary
    let onMerge: () -> Void
    let onReplace: () -> Void
    @State private var confirming = false

    var body: some View {
        let labels = BackupTexts.shared.contentLabels(s: summary)
        let values = BackupTexts.shared.contentValues(s: summary)
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text("Restore backup").font(.title2.weight(.semibold)).foregroundStyle(Palette.onBackground)
                DimText(BackupBridge.made(summary))
                ShellCard {
                    ForEach(Array(labels.enumerated()), id: \.offset) { i, label in
                        ListRow(label, value: values[i], divider: i > 0)
                    }
                }
                DimText(BackupTexts.shared.MergeOrReplace)
                HStack(spacing: 12) {
                    Button { confirming = true } label: { Text("Replace…").frame(maxWidth: .infinity) }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("restoreReplace")
                    Button(action: onMerge) { Text("Merge").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("restoreMerge")
                }
                .tint(Palette.accent)
            }
            .padding(16)
        }
        .background(Palette.background)
        .alert("Replace with the backup?", isPresented: $confirming) {
            Button("Replace", role: .destructive, action: onReplace)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(BackupTexts.shared.ReplaceWarning)
        }
    }
}

/// Tracks › Import and a track file opened from Files or AirDrop (FBBD-80, FBBD-372), as Android's:
/// a new track is added, the same one says so, and one with other lines asks Keep or Replace.
@MainActor
final class TrackImportModel: ObservableObject {
    static let shared = TrackImportModel()

    struct Differs: Identifiable {
        let id = UUID()
        let track: Track
    }

    @Published var message: String?
    @Published var differs: Differs?

    func importFile(_ url: URL) {
        guard RestoreGate.shared.canWrite else {
            message = "Restore in progress. Try importing again when it finishes."
            return
        }
        RestoreGate.shared.write {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            do {
                let track = try BackupBridge.tracks.read(path: url.path)
                let match = BackupBridge.tracks.match(track: track)
                if match == TrackMatch.same {
                    await self.done("Track \(track.displayName) is already here.")
                } else if match == TrackMatch.different {
                    await MainActor.run { self.differs = Differs(track: track) }
                } else {
                    await self.store(track, "Added track \(track.displayName).")
                }
            } catch {
                AppLog.w("Imports", "track import failed: \(error.localizedDescription)")
                await self.done("Import failed: \(error.localizedDescription)")
            }
        }
    }

    /// The answer to [differs]: replace the track here, or keep it.
    func resolve(replace: Bool) {
        guard let d = differs else { return }
        differs = nil
        if replace {
            RestoreGate.shared.write { await self.store(d.track, "Replaced track \(d.track.displayName).") }
        } else {
            message = "Kept track \(d.track.displayName)."
        }
    }

    private func store(_ track: Track, _ text: String) async {
        do {
            try BackupBridge.tracks.save(track: track)
            AppLog.i("Imports", "track \(track.id) stored")
            await MainActor.run { NotificationCenter.default.post(name: .tracksChanged, object: nil) }
            await done(text)
        } catch {
            await done("Import failed: could not store track \(track.displayName)")
        }
    }

    private func done(_ text: String) async {
        await MainActor.run { self.message = text }
    }

    /// Writes saved track [id] as a track file and opens the share sheet, as Android's editor Share.
    static func share(_ id: String) -> String? {
        do {
            let path = try BackupBridge.tracks.write(id: id, outRoot: BackupBridge.outbox.path)
            AppLog.i("Transfers", "track \(id) shared")
            LogShare.share(URL(fileURLWithPath: path))
            return nil
        } catch {
            return "Share failed: \(error.localizedDescription)"
        }
    }
}

/// The track import's questions and result, at the app's top.
struct TrackImportPrompts: ViewModifier {
    @ObservedObject private var model = TrackImportModel.shared

    func body(content: Content) -> some View {
        content
            .confirmationDialog(
                "Track differs",
                isPresented: Binding(get: { model.differs != nil }, set: { if !$0 { model.resolve(replace: false) } }),
                titleVisibility: .visible
            ) {
                Button("Replace it") { model.resolve(replace: true) }
                Button("Keep the one here", role: .cancel) { model.resolve(replace: false) }
            } message: {
                Text(model.differs.map {
                    "\($0.track.displayName) on this device has other lines or corners. Keep the one here, or replace it with the one received?"
                } ?? "")
            }
            .alert(
                model.message ?? "",
                isPresented: Binding(get: { model.message != nil }, set: { if !$0 { model.message = nil } })
            ) {
                Button("OK", role: .cancel) {}
            }
    }
}

enum IncomingRoute {
    /// Track files and backups have their own flows; anything else is a session (.bdsession, VBO, CSV).
    /// Returns whether [url] was taken.
    @MainActor
    static func take(_ url: URL) -> Bool {
        switch url.pathExtension.lowercased() {
        case TrackShareKt.TrackFileExtension:
            TrackImportModel.shared.importFile(url)
            return true
        case BackupFormatKt.BackupExtension:
            BackupModel.shared.open(url)
            return true
        default:
            return false
        }
    }
}

/// Review v1.34.1 F2 (FBBD-476), as Android's RestoreUnfinished: a restore that failed after its
/// commit leaves the data part old, part restored. Until it is finished the app shows only this
/// screen: no recording, no edits, no other restore, so finishing it later cannot delete a track
/// saved in the meantime. Checked at launch before anything reads the data, and after a failed
/// restore in this run.
@MainActor
final class RestoreGate: ObservableObject {
    static let shared = RestoreGate()

    @Published private(set) var blocked = false
    @Published private(set) var trying = false
    @Published private(set) var restoring = false
    private var writers = 0
    var canWrite: Bool { !blocked && !restoring }

    // Register before dispatch, on the same actor that accepts Merge and Replace (FBBD-551).
    func beginWrite() -> Bool {
        guard canWrite else { return false }
        writers += 1
        return true
    }

    func endWrite() { writers -= 1 }

    func write(_ work: @escaping @Sendable () async -> Void) {
        writeTask { await Task.detached(operation: work).value }
    }

    func writeTask(_ work: @escaping @MainActor () async -> Void) {
        guard beginWrite() else { return }
        Task {
            defer { endWrite() }
            await work()
        }
    }

    func beginRestore() -> Bool {
        guard canWrite, writers == 0 else { return false }
        restoring = true
        return true
    }

    func finishRestore(blocked: Bool, reload: () -> Void) {
        guard restoring else { return }
        if blocked { block() } else { reload() }
        restoring = false
    }

    /// What starts once the data may be used (the launch's data steps), run once.
    private var whenUsable: (() -> Void)?

    /// At launch: finishes a pending restore; [start] runs now if the data is usable, else after Try again.
    func check(then start: @escaping () -> Void) {
        if BackupBridge.finishOrClear() {
            start()
        } else {
            whenUsable = start
            blocked = true
        }
    }

    /// A restore in this run failed after its commit and could not be finished.
    func block() {
        blocked = true
    }

    /// Try again: finishes the restore off the main thread, then reloads what the app holds.
    func retry() {
        guard blocked, !trying else { return }
        trying = true
        Task.detached {
            let usable = BackupBridge.finishOrClear()
            await MainActor.run {
                self.finishRetry(usable: usable) {
                    BackupModel.shared.line = .init(text: "Restore finished after retry.")
                    SettingsModel.shared.reload()
                    NotificationCenter.default.post(name: .tracksChanged, object: nil)
                    SessionsModel.shared.reload()
                }
            }
        }
    }

    /// Resume launch if needed, then refresh once after the commit is complete.
    func finishRetry(usable: Bool, reload: () -> Void) {
        trying = false
        guard blocked, usable else { return }
        AppLog.i(BackupBridge.tag, "finished the unfinished restore")
        if let start = whenUsable {
            whenUsable = nil
            start()
        }
        reload()
        blocked = false
    }
}

/// The only screen while a restore is unfinished (FBBD-476), with Android's words.
struct RestoreUnfinishedView: View {
    @ObservedObject var gate: RestoreGate

    var body: some View {
        VStack(spacing: 16) {
            Text("The restore could not be finished")
                .font(.title2.weight(.semibold))
                .multilineTextAlignment(.center)
            Text(
                "BetterDriver stopped while restoring a backup, and finishing it failed, often because the "
                    + "phone is out of space. The app stays closed until it is finished, so old and restored "
                    + "data never mix. Free some space, then try again."
            )
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            Button(gate.trying ? "Trying…" : "Try again") { gate.retry() }
                .buttonStyle(.borderedProminent)
                .disabled(gate.trying)
                .accessibilityIdentifier("restoreTryAgain")
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityIdentifier("restoreUnfinished")
    }
}
