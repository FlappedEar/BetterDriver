import BetterDriverCore
import Foundation
import Observation
import UIKit

/// The session list and the imports into it (FBBD-331, UI-292 A).
@MainActor
@Observable
final class SessionsModel {
    /// A running import, as Android's import card shows it (UI-192 B).
    struct ImportProgress: Equatable {
        let name: String
        var read: Int64
        var total: Int64
        let started: Date
    }

    /// A session already here with the same id as one being imported: keep or replace.
    struct Duplicate: Identifiable {
        let received: ReceivedImport
        let name: String
        var id: String { received.sessionId }
    }

    /// A session being added whose track differs from the saved track of its id: keep or replace.
    struct TrackChange: Identifiable {
        let received: ReceivedImport
        let replace: Bool
        let track: String
        var id: String { received.sessionId }
    }

    private(set) var sessions: [SessionRow] = []
    private(set) var importing: ImportProgress?
    /// Goes up with every session or track added, so an open review reads its session again.
    private(set) var revision = 0
    var duplicate: Duplicate?
    var trackChange: TrackChange?
    var message: String?
    var partialShare: SessionRow?
    private var queue: [URL] = []
    var busyForRestore: Bool {
        importing != nil || duplicate != nil || trackChange != nil || !queue.isEmpty ||
            goProWork != nil || goProDownload != nil
    }

    /// Files of a camera started by hand being copied into a session and lined up (UI-32, FBBD-343).
    struct GoProWork: Equatable {
        let sessionId: String
        let name: String
        let files: Int
        var copied: Int64
        let total: Int64
    }

    private(set) var goProWork: GoProWork?

    /// An Open GoPro camera's files of a session coming over its Wi-Fi (UI-31, FBBD-343).
    struct CameraDownload: Equatable {
        let sessionId: String
        let sourceId: String
        var index: Int32
        var bytes: Int64
        var total: Int64
    }

    private(set) var goProDownload: CameraDownload?
    /// Each session's Open GoPro cameras that still hold its files: each offers Download, as on Android.
    private(set) var onCamera: [String: [CameraOnCamera]] = [:]
    /// The running download's camera links, kept until it ends.
    private var downloadLinks: (IosGoProLink, IosGoProWifi)?
    /// Each session's lined-up camera clips, one line per camera, as Android's session card shows them.
    private(set) var cameraLines: [String: [SessionCameraLine]] = [:]
    /// Each session's detail line and best lap, as Android's row (UI-139 C); read after the list.
    private(set) var rowFacts: [String: SessionRowFacts] = [:]
    /// What the last adding of camera files to a session could not add, per session.
    private(set) var goProProblems: [String: [String]] = [:]

    /// The app's one session list: RootView takes it, so the start work below and the list's
    /// observers exist once. A model made per RootView ran reload() each time SwiftUI made the view
    /// again, 4 times a second while recording (FBBD-390).
    static let shared = SessionsModel()

    private init() {
        ReviewBridge.clearStaging()
        ReviewBridge.prepareForUITests()
        // A session cut off by a kill or crash gets its recovery record and duration (audit BD-05).
        DispatchQueue.global(qos: .utility).async {
            let lines = ReviewBridge.recoverInterrupted()
            for line in lines { AppLog.i("Recovery", line) }
            guard !lines.isEmpty else { return }
            DispatchQueue.main.async { NotificationCenter.default.post(name: .sessionsChanged, object: nil) }
        }
        #if DEBUG
        // A GoPro started by hand in the equipment list, for adding its files (FBBD-343).
        if ProcessInfo.processInfo.arguments.contains("-demoGoPro"),
           !SettingsModel.shared.setup.equipment.contains(where: { $0.modelName == ModelName.goProFiles }) {
            SettingsModel.shared.update { SettingsCore.shared.addGoProFiles(setup: $0, goPro: .hero8Black, id: "demo-gopro") }
        }
        #endif
        reload()
        #if DEBUG
        prepareDemoDownload()
        #endif
        // A track edited on the Tracks screen (FBBD-336): an open review reads its session again.
        NotificationCenter.default.addObserver(forName: .tracksChanged, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.revision += 1
                self?.reload()
            }
        }
        // A recording ended: it is the newest session.
        NotificationCenter.default.addObserver(forName: .sessionsChanged, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.reload() }
        }
    }

    func reload() {
        sessions = ReviewBridge.sessions()
        // Which sessions the coach spoke in, for their Coach review (FBBD-99).
        CoachReviewCounts.shared.refresh()
        let setup = SettingsModel.shared.setup
        let root = ReviewBridge.library.sessionsRoot
        cameraLines = Dictionary(uniqueKeysWithValues: sessions.map { s in
            (s.id, GoProCore.shared.lines(setup: setup, sessionsRoot: root, sessionId: s.id))
        })
        onCamera = Dictionary(uniqueKeysWithValues: sessions.map { s in
            (s.id, GoProDownloads.companion.onCamera(setup: setup, sessionsRoot: root, sessionId: s.id))
        })
        Task {
            rowFacts = await Task.detached(priority: .utility) { ReviewBridge.sessionRows() }.value
        }
    }

    /// The listed cameras started by hand without video in [session] yet: each offers Add, as on Android.
    func addableCameras(_ session: SessionRow) -> [ListedCamera] {
        guard goProWork == nil, goProDownload == nil else { return [] }
        return GoProCore.shared.addable(
            setup: SettingsModel.shared.setup, sessionsRoot: ReviewBridge.library.sessionsRoot, sessionId: session.id
        )
    }

    /// Copies [urls], the files picked for [camera], into [sessionId] and lines them up (UI-32). Files of
    /// one recording go in together, in chapter order; a file that cannot be placed is reported.
    func addCameraFiles(sessionId: String, camera: ListedCamera, urls: [URL]) {
        guard goProWork == nil, !urls.isEmpty else { return }
        let scoped = urls.map { $0.startAccessingSecurityScopedResource() }
        let sizes = urls.map { (try? $0.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0 }
        let total = Int64(sizes.reduce(0, +))
        goProWork = GoProWork(sessionId: sessionId, name: camera.name, files: urls.count, copied: 0, total: total)
        goProProblems[sessionId] = nil
        let kind = GoProCore.shared.kindFor(setup: SettingsModel.shared.setup, sourceId: camera.sourceId)
        let picked = urls.map { PickedCameraFile(path: $0.path, name: $0.lastPathComponent) }
        let root = ReviewBridge.library.sessionsRoot
        let sourceId = camera.sourceId
        Task {
            let problems = await Task.detached(priority: .userInitiated) {
                GoProImport(sessionsRoot: root).run(sessionId: sessionId, sourceId: sourceId, kind: kind, picked: picked) { copied in
                    let bytes = copied.int64Value
                    Task { @MainActor in self.goProWork?.copied = bytes }
                }
            }.value
            for (url, started) in zip(urls, scoped) where started { url.stopAccessingSecurityScopedResource() }
            goProWork = nil
            if !problems.isEmpty { goProProblems[sessionId] = problems }
            revision += 1
            reload()
        }
    }

    /// False while a session records or camera files are being copied or downloaded: nothing else
    /// starts then, as on Android.
    var canDownload: Bool {
        goProWork == nil && goProDownload == nil && !RecordingController.shared.isRecording
    }

    /// Downloads the files [camera] recorded with [sessionId] over its Wi-Fi and lines them up (UI-31):
    /// the shared Kotlin download over the camera's Bluetooth and Wi-Fi. The screen stays on meanwhile.
    func downloadCameraFiles(sessionId: String, camera: CameraOnCamera) {
        guard canDownload, let address = camera.address else { return }
        let links: (IosGoProLink, IosGoProWifi)
        if let demo = demoCamera(sessionId: sessionId) {
            links = demo
        } else {
            links = (GoProBleLink(address: address), GoProWifi())
        }
        downloadLinks = links
        goProDownload = CameraDownload(sessionId: sessionId, sourceId: camera.sourceId, index: 1, bytes: 0, total: 0)
        goProProblems[sessionId] = nil
        UIApplication.shared.isIdleTimerDisabled = true
        AppLog.i("GoPro", "download \(camera.sourceId) of \(sessionId)")
        GoProDownloads(sessionsRoot: ReviewBridge.library.sessionsRoot).download(
            sessionId: sessionId, sourceId: camera.sourceId, link: links.0, wifi: links.1,
            onProgress: { [weak self] p in
                self?.goProDownload = CameraDownload(
                    sessionId: sessionId, sourceId: p.sourceId, index: p.index, bytes: p.bytes, total: p.total
                )
            },
            done: { [weak self] problems in
                guard let self else { return }
                UIApplication.shared.isIdleTimerDisabled = RecordingController.shared.isRecording
                self.downloadLinks = nil
                self.goProDownload = nil
                if !problems.isEmpty { self.goProProblems[sessionId] = problems }
                self.revision += 1
                self.reload()
            }
        )
    }

    /// The UI tests' camera (FBBD-343), in debug builds only: with -demoGoProDownload a made-up Open
    /// GoPro whose card holds a file riding along [sessionId]; nil when not testing.
    private func demoCamera(sessionId: String) -> (IosGoProLink, IosGoProWifi)? {
        #if DEBUG
        guard ProcessInfo.processInfo.arguments.contains("-demoGoProDownload") else { return nil }
        let demo = DemoOpenGoPro(cardFolder: Self.demoCard(sessionId))
        return (demo.link, demo.wifi)
        #else
        return nil
        #endif
    }

    #if DEBUG
    private static func demoCard(_ sessionId: String) -> String {
        FileManager.default.temporaryDirectory.appendingPathComponent("demo-gopro-card-\(sessionId)").path
    }

    /// With -demoGoProDownload: an Open GoPro camera in the equipment list, and the newest session's
    /// files left on it as a camera turned on for that session would have (FBBD-343).
    private func prepareDemoDownload() {
        guard ProcessInfo.processInfo.arguments.contains("-demoGoProDownload"), let newest = sessions.first,
              onCamera[newest.id]?.isEmpty ?? true else { return }
        let id = "demo-open-gopro"
        if !SettingsModel.shared.setup.equipment.contains(where: { $0.id == id }) {
            SettingsModel.shared.update {
                SettingsCore.shared.addOpenGoPro(
                    setup: $0, name: "GoPro Demo", address: "00000000-0000-0000-0000-000000000042",
                    goPro: .hero11Black, id: id
                )
            }
        }
        let root = ReviewBridge.library.sessionsRoot
        let sessionId = newest.id
        let card = Self.demoCard(sessionId)
        Task {
            let failure = await Task.detached(priority: .userInitiated) {
                DemoOpenGoPro.companion.prepare(
                    sessionsRoot: root, sessionId: sessionId, sourceId: "gopro-\(id)", cardFolder: card
                )
            }.value
            if let failure { goProProblems[sessionId] = ["The test GoPro could not be made: \(failure)"] }
            reload()
        }
    }
    #endif

    /// The UI tests' stand-in for Files (FBBD-343), in debug builds only: a made-up GoPro file riding
    /// along a minute of [sessionId] from 30 s, added as if picked. False when not testing.
    func addDemoCameraFile(sessionId: String, camera: ListedCamera) -> Bool {
        #if DEBUG
        guard ProcessInfo.processInfo.arguments.contains("-demoGoPro") else { return false }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("GX010042.MP4")
        let root = ReviewBridge.library.sessionsRoot
        // Reading a long session takes a while in a debug build: off the main thread, as the import itself.
        Task {
            let failure = await Task.detached(priority: .userInitiated) {
                DemoGoPro.shared.write(
                    sessionsRoot: root, id: sessionId, path: url.path, fromMicros: 30_000_000, seconds: 60, utcShiftMillis: 0
                )
            }.value
            if let failure {
                goProProblems[sessionId] = ["The test GoPro file could not be written: \(failure)"]
            } else {
                addCameraFiles(sessionId: sessionId, camera: camera, urls: [url])
            }
        }
        return true
        #else
        return false
        #endif
    }

    func row(_ id: String) -> SessionRow? { sessions.first { $0.id == id } }

    /// The session being written to share, while it is, with its progress (Android's "Preparing…").
    private(set) var sharing: ImportProgress?

    /// Writes [session] as a .bdsession, then opens the share sheet (AirDrop, Files, Quick Share to
    /// Android), as Android's Share; a failure is said in [message]. The bundle holds the video, so
    /// writing it takes a while: the list shows its progress meanwhile (FBBD-393).
    func share(_ session: SessionRow, allowMissingVideo: Bool = false) {
        guard sharing == nil else { return }
        let id = session.id
        sharing = ImportProgress(name: id, read: 0, total: 0, started: Date())
        AppLog.i(Self.shareTag, "\(id): preparing to share")
        let started = Date()
        Task {
            // The phone video's last file may still be getting its index after STOP (review v1.34.1 F8):
            // the bundle waits for it, else it would carry an MP4 that passes its byte checks but never plays.
            if PhoneVideoFinishing.shared.busy(sessionId: id) {
                AppLog.i(Self.shareTag, "\(id): waiting for the phone video to finish")
                guard await PhoneVideoFinishing.shared.finished(sessionId: id, timeout: Self.videoWait) else {
                    sharing = nil
                    AppLog.w(Self.shareTag, "\(id): phone video still finishing after \(Int(Self.videoWait)) s, not shared")
                    message = "The phone video is still being finished. Try Share again in a moment."
                    return
                }
            }
            if !allowMissingVideo {
                let missing = await Task.detached { Exports.make().missingVideo(id: id) }.value
                if !missing.isEmpty {
                    sharing = nil
                    partialShare = session
                    return
                }
            }
            let result: Result<URL, Error> = await Task.detached {
                // One step per percent reaches the list, not one per 64 KB piece.
                var shown = -1
                return Result {
                    try ReviewBridge.share(id) { written, total in
                        let percent = total > 0 ? Int(written * 100 / total) : 0
                        guard percent != shown else { return }
                        shown = percent
                        Task { @MainActor in self.sharing?.read = written; self.sharing?.total = total }
                    }
                }
            }.value
            sharing = nil
            switch result {
            case .success(let url):
                let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize).flatMap { $0 } ?? 0
                AppLog.i(Self.shareTag, "\(id): \(url.lastPathComponent), \(size) bytes, ready in \(String(format: "%.1f", Date().timeIntervalSince(started))) s, opening the share sheet")
                // The bundle is a second full copy of the session and its video: gone once sent (FBBD-467).
                LogShare.share(url) { LeftoverCopies.discard([url]) }
            case .failure(let error):
                AppLog.w(Self.shareTag, "\(id): could not share: \(error.localizedDescription)")
                message = "Could not share the session: \(error.localizedDescription)"
            }
        }
    }

    private static let shareTag = "Share"
    /// How long Share waits for a phone video file still being finished (FBBD-477).
    static let videoWait: TimeInterval = 60

    /// Deletes [session] and its video (FBBD-90); a failure is said in [message].
    func delete(_ session: SessionRow) {
        let id = session.id
        RestoreGate.shared.writeTask { [self] in
            let failure = await Task.detached { ReviewBridge.delete(id) }.value
            // As Android's "delete <id>: <result>", so a log shows each delete (FBBD-427).
            AppLog.i("Sessions", "delete \(id): \(failure ?? "deleted")")
            if let failure { message = failure }
            revision += 1
            reload()
        }
    }

    /// One day of the list, as the shared core groups it (analysis SessionsList, FBBD-360): its
    /// [title] ("Today · Silesia Ring"), its sessions newest first, its tracks, and whether each card
    /// names its track ([trackOnRows], only when the day had more than one).
    struct Day: Identifiable {
        let localDay: Int64
        let title: String
        let sessions: [SessionRow]
        let tracks: [String]
        let trackOnRows: Bool
        /// Each track driven twice that day, as the shared core links them (FBBD-315, FBBD-453).
        let trackDays: [TrackDayLink]
        var id: Int64 { localDay }
    }

    /// Sessions by the day they were driven, newest day first, grouped and titled by the shared core
    /// as on Android; only the date ("Sun 19 Oct") is formatted here, in the device's language.
    var days: [Day] {
        let sorted = sessions.sorted { $0.start > $1.start }
        let byId = Dictionary(sorted.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        // Each session goes by the saved track its laps are timed at once read (FBBD-453); a listed
        // session is not recording (the recorder adds it once it ends).
        let entries = sorted.map {
            SessionsListKt.sessionListEntry(
                id: $0.id,
                localDay: Self.localDay($0.start),
                recordedTrack: $0.track,
                facts: rowFacts[$0.id]?.facts,
                startUtcMillis: Int64(($0.start.timeIntervalSince1970 * 1000).rounded()),
                recording: false
            )
        }
        let listed = SessionsListKt.sessionListDays(entries: entries, today: Self.localDay(Date())) { day in
            Self.dateText(day.int64Value)
        }
        return listed.map { day in
            Day(
                localDay: day.localDay,
                title: day.title,
                sessions: day.ids.compactMap { byId[$0] },
                tracks: day.tracks,
                trackOnRows: day.trackOnRows,
                trackDays: day.trackDays.map { TrackDayLink(track: $0.track, ids: $0.ids) }
            )
        }
    }

    /// Days since 1970-01-01 in the device's time zone, as Android's LocalDate.toEpochDay().
    static func localDay(_ date: Date) -> Int64 {
        let local = date.timeIntervalSince1970 + Double(TimeZone.current.secondsFromGMT(for: date))
        return Int64((local / 86_400).rounded(.down))
    }

    /// "Sun 19 Oct" for a local day.
    private static func dateText(_ day: Int64) -> String {
        let noon = Date(timeIntervalSince1970: Double(day) * 86_400 + 43_200)
        var style = Date.FormatStyle.dateTime.weekday(.abbreviated).day().month(.abbreviated)
        style.timeZone = TimeZone(identifier: "UTC")!
        return noon.formatted(style)
    }

    /// Imports [urls] one after the other, in file-name order (the recorder names files by time, UI-193 A).
    func importFiles(_ urls: [URL]) {
        guard RestoreGate.shared.canWrite else {
            message = "Restore in progress. Try importing again when it finishes."
            return
        }
        queue += urls.sorted { $0.lastPathComponent < $1.lastPathComponent }
        if importing == nil && duplicate == nil && trackChange == nil { next() }
    }

    private func next() {
        guard !queue.isEmpty else { return }
        let url = queue.removeFirst()
        let name = url.lastPathComponent
        importing = ImportProgress(name: name, read: 0, total: 0, started: Date())
        Task.detached(priority: .userInitiated) {
            let scoped = url.startAccessingSecurityScopedResource()
            defer {
                if scoped { url.stopAccessingSecurityScopedResource() }
                // iOS's copy of an AirDropped file in Documents/Inbox: the session is unpacked from it by now (FBBD-467).
                LeftoverCopies.discardReceived(url)
            }
            let started = Date()
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize).flatMap { $0 } ?? -1
            AppLog.i("Imports", "received \(name): type \(url.pathExtension.lowercased()), \(size) bytes, scoped \(scoped)")
            do {
                if ReviewBridge.isForeign(url) {
                    // A VBO or RaceChrono CSV becomes a new session with a new id; a drive already here is refused (FBBD-427).
                    let id = try ReviewBridge.importForeign(url) { read, total in
                        Task { @MainActor in self.importing?.read = read; self.importing?.total = total }
                    }
                    AppLog.i("Imports", "imported \(name) as \(id)")
                    await self.imported()
                } else {
                    let received = try ReviewBridge.receive(url) { read, total in
                        Task { @MainActor in self.importing?.read = read; self.importing?.total = total }
                    }
                    let seconds = String(format: "%.1f", Date().timeIntervalSince(started))
                    AppLog.i("Imports", "\(name) unpacked and checked in \(seconds) s: \(ReviewBridge.describe(received))")
                    await self.received(received, name: name)
                }
            } catch {
                await self.failed(name, error)
            }
        }
    }

    private func imported() {
        importing = nil
        revision += 1
        reload()
        next()
    }

    private func received(_ received: ReceivedImport, name: String) {
        importing = nil
        if ReviewBridge.exists(received) {
            AppLog.i("Imports", "\(received.sessionId) is already here: asking to replace or keep")
            duplicate = Duplicate(received: received, name: name)
        } else {
            add(received, replace: false)
        }
    }

    /// The answer to [duplicate]: replace the session here, or keep it and drop the import.
    func resolveDuplicate(replace: Bool) {
        guard let d = duplicate else { return }
        duplicate = nil
        add(d.received, replace: replace)
    }

    /// The answer to [trackChange]: use the file's track, or keep the one here.
    func resolveTrack(replace: Bool) {
        guard let t = trackChange else { return }
        trackChange = nil
        store(t.received, replace: t.replace, replaceTrack: replace)
    }

    private func add(_ received: ReceivedImport, replace: Bool) {
        let adds = replace || !ReviewBridge.exists(received)
        if adds && ReviewBridge.trackDiffers(received) {
            AppLog.i("Imports", "\(received.sessionId): the file's track differs from the one here: asking which to keep")
            trackChange = TrackChange(received: received, replace: replace, track: ReviewBridge.trackName(received))
        } else {
            store(received, replace: replace, replaceTrack: false)
        }
    }

    private func store(_ received: ReceivedImport, replace: Bool, replaceTrack: Bool) {
        do {
            let added = try ReviewBridge.accept(received, replace: replace, replaceTrack: replaceTrack)
            if added { revision += 1 }
            AppLog.i(
                "Imports",
                "\(received.sessionId): \(added ? "added" : "kept the one here"), replace \(replace), track from the file \(replaceTrack)"
            )
        } catch {
            AppLog.w("Imports", "\(received.sessionId) not added: \(error.localizedDescription)")
            message = "Could not add the session: \(error.localizedDescription)"
        }
        reload()
        next()
    }

    private func failed(_ name: String, _ error: Error) {
        importing = nil
        AppLog.w("Imports", "\(name) not imported: \(error.localizedDescription)")
        message = "\(name) was not imported: \(error.localizedDescription)"
        next()
    }
}
