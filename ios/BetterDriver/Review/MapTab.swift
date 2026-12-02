import BetterDriverCore
import SwiftUI

/// The Map tab's two views, as Android's MapView: the laps on the map first (FBBD-149), and where
/// to find time (FBBD-306), which the Summary's link opens (UI-167 B).
enum MapTabView: String, CaseIterable, Identifiable {
    case laps = "Laps"
    case line = "Where to find time"

    var id: String { rawValue }
}

/// The Map tab, as on Android: Laps (the compared lap coloured by speed or by time against the
/// best lap, with its G-G diagram, LapsMapView.swift) and "Where to find time" (FBBD-306): the whole
/// lap with a badge per corner with time to find, and the corners ranked by it (UI-164 A). Tapping
/// a corner zooms the map to it and the list becomes what to do there (UI-166 A). Your best lap is
/// coloured by the pedals and the target is a thin green line (UI-165 C).
struct MapTab: View {
    let line: WhereToFindTime?
    let laps: MapUi?
    @Binding var view: MapTabView
    @State private var picked: String?
    @State private var driving = false

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                ForEach(MapTabView.allCases) { option in
                    Button { view = option } label: {
                        Text(option.rawValue)
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .foregroundStyle(view == option ? Palette.onAccent : Palette.onBackground)
                            .background(view == option ? Palette.accent : Palette.surfaceVariant, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("mapView\(option == .laps ? "Laps" : "Line")")
                }
                Spacer()
                // The perfect lap in 3D starts from the view's header (UI-184 A).
                if view == .line, line?.scene != nil {
                    Button("▶ Perfect lap in 3D") { driving = true }
                        .buttonStyle(.borderedProminent)
                        .tint(Palette.accent)
                        .accessibilityIdentifier("perfectLapButton")
                }
            }
            .padding([.horizontal, .top], 16)
            switch view {
            case .laps: LapsMapView(ui: laps)
            case .line: lineView
            }
        }
        .fullScreenCover(isPresented: $driving) {
            if let scene = line?.scene, let line {
                // From the corner tapped on the view, or the start of the lap.
                let start = line.corners.firstIndex { $0.tag == picked } ?? 0
                PerfectLapPlayer(scene: scene, startCorner: start) { driving = false }
            }
        }
    }

    @ViewBuilder private var lineView: some View {
        if let line {
            map(line, corner: line.corners.first { $0.tag == picked })
        } else {
            Text("No line analysis for this session: it needs a lap through the track's corners with GPS all the way round.")
                .foregroundStyle(Palette.onSurfaceVariant)
                .multilineTextAlignment(.center)
                .padding(40)
            Spacer()
        }
    }

    private func map(_ line: WhereToFindTime, corner: LineCorner?) -> some View {
        GeometryReader { geo in
            let wide = geo.size.width > geo.size.height
            let layout = wide ? AnyLayout(HStackLayout(spacing: 0)) : AnyLayout(VStackLayout(spacing: 0))
            layout {
                VStack(alignment: .leading, spacing: 6) {
                    LineMap(line: line, corner: corner) { picked = $0 }
                    Legend(corner: corner, line: line)
                }
                .padding(16)
                Group {
                    if let corner {
                        CornerCard(corner: corner) { picked = nil }
                    } else {
                        RankedList(line: line) { picked = $0 }
                    }
                }
                .frame(width: wide ? min(400, geo.size.width * 0.4) : nil)
                .frame(maxHeight: wide ? .infinity : geo.size.height * 0.45)
            }
        }
    }
}

enum LineColors {
    static let gain = Color(hex: 0x22D37A)
    static let loss = Color(hex: 0xFF6863)
    static let dim = Color(hex: 0x96A5B0)
    static let road = Color(hex: 0x232B31)

    static func pedal(_ p: Pedal?) -> Color {
        switch p {
        case .braking: loss
        case .accelerating: gain
        case .coasting, nil: dim
        }
    }
}

private struct RankedList: View {
    let line: WhereToFindTime
    let pick: (String) -> Void

    var body: some View {
        List {
            Section {
                ForEach(line.ranked) { c in
                    Button { pick(c.tag) } label: {
                        HStack(alignment: .top, spacing: 12) {
                            Text(c.tag).font(.headline).frame(width: 52, alignment: .leading)
                            VStack(alignment: .leading, spacing: 2) {
                                ForEach(c.todo, id: \.self) { Text($0).font(.subheadline) }
                            }
                            Spacer(minLength: 8)
                            Text(c.gain)
                                .font(.headline.monospacedDigit())
                                .foregroundStyle(c.gainSeconds > 0 ? Palette.accent : Palette.onSurfaceVariant)
                        }
                        .foregroundStyle(Palette.onBackground)
                    }
                    .listRowBackground(Palette.background)
                    .accessibilityIdentifier("corner\(c.tag)")
                }
            } header: {
                HStack {
                    Text("Time to find").font(.caption.weight(.semibold))
                    Spacer()
                    Text("≈ \(line.total) s").font(.title3.weight(.bold).monospacedDigit()).foregroundStyle(Palette.accent)
                }
                .foregroundStyle(Palette.onSurfaceVariant)
            } footer: {
                Text("Your best lap \(line.bestLap) (lap \(line.bestLapNumber)) against your fastest passes through each corner: \(line.laps) laps in \(line.sessions) sessions here. Tap a corner.")
                    .foregroundStyle(Palette.onSurfaceVariant)
            }
        }
        .scrollContentBackground(.hidden)
        .accessibilityIdentifier("whereToFindTime")
    }
}

private struct CornerCard: View {
    let corner: LineCorner
    let back: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                Button("‹ All corners", action: back)
                    .foregroundStyle(Palette.accent)
                    .accessibilityIdentifier("allCorners")
                HStack(alignment: .firstTextBaseline) {
                    Text(corner.tag).font(.title.weight(.bold))
                    Spacer()
                    Text("\(corner.gain) s").font(.title.weight(.bold).monospacedDigit()).foregroundStyle(Palette.accent)
                }
                Text("to find, against your best lap. Target: \(corner.targetFrom).")
                    .font(.footnote)
                    .foregroundStyle(Palette.onSurfaceVariant)
                ForEach(corner.todo, id: \.self) { t in
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text("›").foregroundStyle(Palette.accent)
                        Text(t)
                    }
                    .font(.body)
                }
                if let chain = corner.chain { ChainCard(chain: chain).padding(.top, 8) }
                Text("Lines closer than 1.5 m are treated as the same line: the RaceBox repeats a line to about that.")
                    .font(.caption)
                    .foregroundStyle(Palette.onSurfaceVariant)
                    .padding(.top, 8)
            }
            .foregroundStyle(Palette.onBackground)
            .padding(20)
        }
    }
}

/// Why the exit was slow (FBBD-518), as Android's ChainCard: the typical lap's steps top to bottom
/// (UI-331 A), orange where the time starts to go and red what follows, both speeds (UI-332 B), the
/// time per stretch.
private struct ChainCard: View {
    let chain: LineChain

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(chain.title.uppercased())
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Palette.onSurfaceVariant)
                Spacer()
                Text("\(chain.gain) s per lap").font(.body.weight(.bold).monospacedDigit()).foregroundStyle(Palette.warning)
            }
            dim(chain.subtitle)
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(chain.steps.enumerated()), id: \.offset) { i, step in
                    ChainStepRow(step: step, last: i == chain.steps.count - 1)
                }
            }
            if let note = chain.note { dim(note) }
            dim(chain.key)
            ChainSpeedChart(chain: chain).frame(height: 110)
            ZStack(alignment: .topLeading) {
                Color.clear.frame(height: 14)
                GeometryReader { g in
                    ForEach(chain.marks, id: \.self) { m in
                        Text(m.letter)
                            .font(.caption2)
                            .foregroundStyle(Palette.onSurfaceVariant)
                            .position(x: min(max(6, g.size.width * m.meters / chain.meters), g.size.width - 6), y: 7)
                    }
                }
            }
            .frame(height: 14)
            dim(chain.chartKey)
            if !chain.stretches.isEmpty {
                HStack(spacing: 4) {
                    ForEach(chain.stretches, id: \.self) { st in
                        VStack(alignment: .leading, spacing: 2) {
                            dim(st.title)
                            Text((st.seconds < 0 ? "−" : "+") + String(format: "%.2f s", abs(st.seconds)))
                                .font(.body.weight(.bold).monospacedDigit())
                                .foregroundStyle(st.seconds < 0 ? Palette.gain : Palette.onBackground)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 5)
                        .background(Palette.surfaceVariant, in: RoundedRectangle(cornerRadius: 8))
                    }
                }
            }
        }
        .accessibilityIdentifier("lineChain")
    }

    private func dim(_ text: String) -> some View {
        Text(text).font(.footnote).foregroundStyle(Palette.onSurfaceVariant)
    }
}

private func chainColor(_ role: ChainStepRole) -> Color {
    switch role {
    case .origin: return Palette.warning
    case .follows: return Palette.loss
    case .same: return Palette.onSurfaceVariant
    }
}

private struct ChainStepRow: View {
    let step: LineChainStep
    let last: Bool

    var body: some View {
        let color = chainColor(step.role)
        HStack(alignment: .top, spacing: 10) {
            VStack(spacing: 0) {
                Circle()
                    .strokeBorder(color, lineWidth: 2)
                    .background(Circle().fill(step.role == .same ? Color.clear : color))
                    .frame(width: 12, height: 12)
                    .padding(.top, 4)
                if !last { Rectangle().fill(Palette.outline).frame(width: 2, height: 26) }
            }
            .frame(width: 16)
            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 6) {
                    Text(step.title)
                        .font(step.role == .origin ? .body.weight(.bold) : .body.weight(.medium))
                        .foregroundStyle(step.role == .same ? Palette.onSurfaceVariant : Palette.onBackground)
                    if step.role != .same {
                        Text("· " + (step.role == .origin ? "STARTS HERE" : "FOLLOWS"))
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(color)
                    }
                }
                Text(step.value).font(.footnote).foregroundStyle(Palette.onSurfaceVariant)
            }
            .padding(.bottom, 4)
        }
    }
}

/// Both speeds through the corner (UI-332 B): yours solid in the accent colour, the target dashed.
private struct ChainSpeedChart: View {
    let chain: LineChain

    var body: some View {
        Canvas { ctx, size in
            let all = chain.yours + chain.target
            guard all.count >= 2, let low = all.map(\.kmh).min(), let high = all.map(\.kmh).max() else { return }
            let lo = low - 3, hi = high + 3
            func x(_ m: Double) -> CGFloat { CGFloat(m / chain.meters) * size.width }
            func y(_ v: Double) -> CGFloat { size.height - CGFloat((v - lo) / (hi - lo)) * size.height }
            for m in chain.marks {
                var p = Path()
                p.move(to: CGPoint(x: x(m.meters), y: 0))
                p.addLine(to: CGPoint(x: x(m.meters), y: size.height))
                ctx.stroke(p, with: .color(Palette.outline), style: StrokeStyle(lineWidth: 1, dash: [3, 4]))
            }
            if let b = chain.behind {
                var p = Path()
                p.move(to: CGPoint(x: x(b), y: 0))
                p.addLine(to: CGPoint(x: x(b), y: size.height))
                ctx.stroke(p, with: .color(Palette.warning), lineWidth: 2)
            }
            func line(_ dots: [LineChainSpeed]) -> Path {
                var p = Path()
                for (i, d) in dots.enumerated() {
                    let pt = CGPoint(x: x(d.meters), y: y(d.kmh))
                    if i == 0 { p.move(to: pt) } else { p.addLine(to: pt) }
                }
                return p
            }
            ctx.stroke(line(chain.target), with: .color(Palette.onSurfaceVariant), style: StrokeStyle(lineWidth: 2.2, dash: [5, 4]))
            ctx.stroke(line(chain.yours), with: .color(Palette.accent), style: StrokeStyle(lineWidth: 2.2, lineJoin: .round))
        }
        .accessibilityIdentifier("lineChainChart")
    }
}

private struct Legend: View {
    let corner: LineCorner?
    let line: WhereToFindTime

    var body: some View {
        HStack(spacing: 14) {
            key(LineColors.loss, "Braking")
            key(LineColors.dim, "Coasting")
            key(LineColors.gain, "Throttle")
            key(LineColors.gain, "Target", thin: true)
        }
        .font(.caption)
        .foregroundStyle(Palette.onSurfaceVariant)
    }

    private func key(_ color: Color, _ name: String, thin: Bool = false) -> some View {
        HStack(spacing: 4) {
            RoundedRectangle(cornerRadius: 1).fill(color).frame(width: 12, height: thin ? 1.5 : 3)
            Text(name)
        }
    }
}

/// The map: the whole lap with corner badges, or one corner zoomed with the road the laps used.
private struct LineMap: View {
    let line: WhereToFindTime
    let corner: LineCorner?
    let pick: (String?) -> Void

    private let padding: CGFloat = 36
    private let badgeOffset: CGFloat = 26

    var body: some View {
        GeometryReader { geo in
            let frame = MapFrame(dots: extentDots, size: geo.size, padding: padding, margin: corner == nil ? 0 : 10)
            ZStack {
                Canvas { ctx, _ in
                    if let corner {
                        drawCorner(corner, frame, &ctx)
                    } else {
                        drawOverview(frame, &ctx)
                    }
                }
                if corner == nil {
                    ForEach(line.corners.filter { $0.gainSeconds > 0 && $0.anchor != nil }) { c in
                        Button { pick(c.tag) } label: {
                            Text("\(c.tag) \(c.gain)")
                                .font(.caption.weight(.bold).monospacedDigit())
                                .padding(.horizontal, 6)
                                .padding(.vertical, 3)
                                .background(Palette.accent, in: Capsule())
                                .foregroundStyle(Palette.onAccent)
                        }
                        .buttonStyle(.plain)
                        .position(badge(frame, c.anchor!))
                    }
                }
            }
        }
        .accessibilityIdentifier("lineMap")
    }

    private var all: [MapDot] { line.corners.flatMap(\.reference) }

    private var extentDots: [MapDot] {
        guard let corner else { return all }
        return corner.roadLeft + corner.roadRight + corner.reference + corner.target
    }

    private var middle: CGPoint {
        CGPoint(x: all.map(\.east).reduce(0, +) / Double(max(1, all.count)),
                y: all.map(\.north).reduce(0, +) / Double(max(1, all.count)))
    }

    private func badge(_ frame: MapFrame, _ anchor: MapDot) -> CGPoint {
        let p = frame.point(anchor)
        let m = frame.point(MapDot(east: middle.x, north: middle.y, pedal: nil))
        let dx = p.x - m.x, dy = p.y - m.y
        let n = max(1, hypot(dx, dy))
        return CGPoint(x: p.x + dx / n * badgeOffset, y: p.y + dy / n * badgeOffset)
    }

    private func path(_ frame: MapFrame, _ dots: [MapDot]) -> Path {
        var p = Path()
        for (i, d) in dots.enumerated() {
            if i == 0 { p.move(to: frame.point(d)) } else { p.addLine(to: frame.point(d)) }
        }
        return p
    }

    private func drawByPedal(_ dots: [MapDot], _ frame: MapFrame, _ width: CGFloat, _ ctx: inout GraphicsContext) {
        for i in dots.indices.dropFirst() {
            var p = Path()
            p.move(to: frame.point(dots[i - 1]))
            p.addLine(to: frame.point(dots[i]))
            ctx.stroke(p, with: .color(LineColors.pedal(dots[i - 1].pedal)), style: StrokeStyle(lineWidth: width, lineCap: .round))
        }
    }

    private func drawOverview(_ frame: MapFrame, _ ctx: inout GraphicsContext) {
        ctx.stroke(path(frame, all), with: .color(LineColors.road), style: StrokeStyle(lineWidth: 12, lineCap: .round, lineJoin: .round))
        for c in line.corners { drawByPedal(c.reference, frame, 4, &ctx) }
        for c in line.corners {
            ctx.stroke(path(frame, c.target), with: .color(LineColors.gain), style: StrokeStyle(lineWidth: 1.5, lineJoin: .round))
        }
    }

    private func drawCorner(_ c: LineCorner, _ frame: MapFrame, _ ctx: inout GraphicsContext) {
        if c.roadLeft.count > 1 {
            var road = path(frame, c.roadLeft)
            for d in c.roadRight.reversed() { road.addLine(to: frame.point(d)) }
            road.closeSubpath()
            ctx.fill(road, with: .color(LineColors.road))
        }
        drawByPedal(c.reference, frame, 5, &ctx)
        ctx.stroke(path(frame, c.target), with: .color(LineColors.gain), style: StrokeStyle(lineWidth: 2, lineJoin: .round))
    }
}

/// Fits metres east and north into the view, north up, one scale on both axes, centred.
struct MapFrame {
    let minEast: Double
    let minNorth: Double
    let scale: Double
    let offset: CGPoint
    let height: CGFloat

    init(dots: [MapDot], size: CGSize, padding: CGFloat, margin: Double) {
        let east = dots.map(\.east), north = dots.map(\.north)
        minEast = (east.min() ?? 0) - margin
        minNorth = (north.min() ?? 0) - margin
        let w = max(1, (east.max() ?? 1) + margin - minEast)
        let h = max(1, (north.max() ?? 1) + margin - minNorth)
        let room = CGSize(width: max(1, size.width - 2 * padding), height: max(1, size.height - 2 * padding))
        scale = min(room.width / w, room.height / h)
        offset = CGPoint(x: padding + (room.width - w * scale) / 2, y: padding + (room.height - h * scale) / 2)
        height = size.height
    }

    func point(_ d: MapDot) -> CGPoint {
        CGPoint(x: offset.x + (d.east - minEast) * scale, y: height - offset.y - (d.north - minNorth) * scale)
    }
}
