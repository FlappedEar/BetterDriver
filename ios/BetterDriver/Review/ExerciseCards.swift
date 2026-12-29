import SwiftUI
import BetterDriverCore

/// Android's learning coach cards (ExerciseCards.kt, FBBD-418, FBBD-419), pinned first on the Summary:
/// what came of this session's exercise (UI-325 A) with the optional question's answers in the card
/// (UI-326 A), then the exercises for the next session, one line each (UI-323 B, UI-324 B). Never on
/// Drive. Worded by the shared core; a pick or an answer is kept off the main thread.
struct ExerciseCardsSection: View {
    let summary: SessionSummary
    @State private var cards: ExerciseCardsUi?

    var body: some View {
        Group {
            if let cards {
                if let result = cards.result { ExerciseResultCard(result: result, answer: answer) }
                if let pick = cards.pick { ExercisePickCard(pick: pick, choose: choose) }
            }
        }
        .task(id: summary.id) {
            let read = summary
            cards = await Task.detached(priority: .utility) { ReviewBridge.exerciseCards(read) }.value
        }
    }

    private func choose(_ pick: ExercisePickUi, _ exerciseId: String?) {
        let id = summary.id
        RestoreGate.shared.writeTask {
            cards = await Task.detached(priority: .userInitiated) {
                ReviewBridge.pickExercise(pick, exerciseId: exerciseId, sessionId: id)
            }.value
        }
    }

    private func answer(_ result: ExerciseResultUi, _ given: String?) {
        let id = summary.id
        RestoreGate.shared.writeTask {
            cards = await Task.detached(priority: .userInitiated) {
                ReviewBridge.answerExercise(result, answer: given, sessionId: id)
            }.value
        }
    }
}

private struct ExerciseResultCard: View {
    let result: ExerciseResultUi
    let answer: (ExerciseResultUi, String?) -> Void

    var body: some View {
        let color = result.faster ? Palette.gain : (result.notDone ? Palette.warning : Palette.onSurfaceVariant)
        Card {
            Text(result.heading.uppercased())
                .font(.caption2.weight(.semibold))
                .tracking(0.8)
                .foregroundStyle(color)
            Text(result.text).font(.subheadline).foregroundStyle(Palette.onBackground)
            if let question = result.question {
                HStack(spacing: 6) {
                    Text(question).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.onBackground)
                    Dim("optional")
                }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 6, alignment: .leading)], alignment: .leading, spacing: 6) {
                    ForEach(result.answers, id: \.id) { a in
                        let on = a.id == result.answer
                        // Tapping the given answer again takes it back: unanswered counts as unknown.
                        Button { answer(result, on ? nil : a.id) } label: {
                            Text(a.words)
                                .font(.subheadline)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 6)
                                .foregroundStyle(on ? Palette.onAccent : Palette.onBackground)
                                .background(on ? Palette.accent : Color.clear, in: Capsule())
                                .overlay(Capsule().stroke(on ? Palette.accent : Palette.outline, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("exerciseAnswer_\(a.id)")
                        .accessibilityAddTraits(on ? .isSelected : [])
                    }
                }
            }
        }
        .accessibilityIdentifier("exerciseResult")
    }
}

private struct ExercisePickCard: View {
    let pick: ExercisePickUi
    let choose: (ExercisePickUi, String?) -> Void

    var body: some View {
        Card {
            Text(ExerciseUiKt.ExercisePickTitle.uppercased())
                .font(.caption2.weight(.semibold))
                .tracking(0.8)
                .foregroundStyle(Palette.warning)
            Dim(ExerciseUiKt.ExercisePickHint)
            ForEach(pick.options, id: \.id) { o in
                let on = o.id == pick.pickedId
                Button { choose(pick, o.id) } label: {
                    HStack(spacing: 12) {
                        Image(systemName: on ? "largecircle.fill.circle" : "circle")
                            .font(.title3)
                            .foregroundStyle(on ? Palette.accent : Palette.onSurfaceVariant)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(o.title).font(.body.weight(.semibold)).foregroundStyle(Palette.onBackground)
                            Dim(o.line)
                        }
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("exerciseOption_\(o.id)")
                .accessibilityAddTraits(on ? .isSelected : [])
            }
            HStack {
                Button(ExerciseUiKt.ExerciseSkipWords) { choose(pick, nil) }
                    .foregroundStyle(Palette.accent)
                    .fontWeight(.semibold)
                    .accessibilityIdentifier("exerciseSkip")
                Spacer()
                Dim(pick.skipped ? ExerciseUiKt.ExerciseSkippedHint : ExerciseUiKt.ExerciseSkipHint)
            }
        }
        .accessibilityIdentifier("exercisePick")
    }
}
