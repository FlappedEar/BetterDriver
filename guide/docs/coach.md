# The spoken coach

The coach speaks short cues on the straights, timed to end before the next braking zone. It
learns from your own driving: every target is something you have already driven, at least twice.

Set it up in **Settings › Spoken coach**.

## How much it says

| Setting | What you hear |
| --- | --- |
| **Off** | Nothing. |
| **Lap times only** | Each timed lap: a new best as its time, any other as the gap to the best ("plus 3 tenths"). |
| **Lap times and the 3 corners losing most** | Lap times, and cues for three corners: those you picked first, then those losing most time. This is the setting for the plan. |
| **Lap times and every corner** | Lap times and cues for any corner. |

**Picked corners**: in a session's lap analysis, tap **Coach this next time** on a corner. At
"3 corners losing most", picked corners are coached first. **Clear** removes a track's picks.

**Learning laps**: at a new track the coach says only lap times until it has learned this many
laps. Back out on the same day, it needs only one.

## What the cues sound like

Corners are named by the lap analysis's numbers ("Turn 3"), counted from the start/finish line,
the same on every lap and every session. A corner you gave a name in the track editor is said by
that name instead ("Remus, brake 10 metres later"); a named corner's cue is spoken by live
text-to-speech, as names have no pre-rendered clips. A cue says the change from your last pass,
every number with its unit, with up to two things per cue. The braking point itself is said only
when it is counted to the corner's start, a place you can see; where a corner has no start, you
hear the change alone ("Turn 3, brake 10 metres later").

| Cue | Example |
| --- | --- |
| Braking point | "Turn 3, brake 10 metres later, 100 before the turn" (the brake point in metres before the corner's start) |
| Apex speed | "Turn 3, 5 kilometres an hour faster at the apex" (the apex speed to reach is on the coach line) |
| Line | "Turn 1, tighter at the apex" |
| Throttle | "Turn 1, throttle 5 metres after the apex" (needs OBD-II throttle) |
| Steering (FR-S with CAN) | "front slid, slower in", "ran wide, turn in more", "one smooth turn", "rear stepped out, gentler throttle" |
| Praise | "Turn 3, that worked" when you made the change and the corner got faster; "Turn 3, best yet" when it beat its fastest pass by 0.05 s or more. At most one per lap; "best yet" at most once per corner until you stop in the pits. |
| Lap time | A new best lap: "Best lap, 1 32 point 4". Any other lap: how far off the best and, after the learning laps, the corner that lost most against the best lap: "plus 3 tenths, losing in Turn 8" (Polish: "plus 3 dziesiąte, tracisz w Ósemce"). A corner is named only when it explains at least half of the gap; when the time went in a spin, a near stop or a corner driven off the pace, only the gap is said. |
| Today's plan | On the out-lap, once: "Today, turns 9, 1 and 4". |

When the straight is too short for the whole cue, you hear the change alone ("Turn 3, brake 10
metres later"). An apex speed cue then says what your faster pass did differently: a lower gear
("Turn 3, third"), the throttle back on earlier ("Turn 3, throttle 10 metres before the apex") or
straightening earlier; with none of them in the data, "Turn 3, brake less". Numbers from 100 to 999 are said the way track people say them ("1 50", "1 oh 5").

For a car with OBD-II engine speed, the coach can add a gear to the cue: "Turn 7, brake 10 metres
later, second", where a lower gear pulls clearly harder at that apex speed and still has room to rev.
Gears are found from your own sessions in that car.

Where your best lap already matches its target, the coach can ask for a braking point later
than you have driven, in steps, as an ordinary brake cue.

### No precise advice from weak evidence

Every corner pass gets a confidence level. Low confidence never becomes a cue. At medium
confidence the coach speaks without numbers ("Turn 3, brake a little later"). It goes quiet on a
cool-down lap, in the pit lane and on the in-lap, and comes back as soon as two corners in a row
are again near your pace.

**Wet track**: when the weather the recording fetched says the track is damp or wet (rain in the
last two hours), the coach stops its braking and speed cues, which come from your dry laps, and
says lap times only; the track screen's coach line shows "Wet track · lap times only". It comes
back when the weather says dry again.

## After a cue: did it work?

The coach line on the track screen shows what came of a cue: green "Apex 1.8 m tighter ✓ ·
−0.09 s", or grey "not yet". When you beat the target without doing what the cue asked, and the
problem it named is gone, the line says "your way ✓" and the coach "Turn 5, faster your way". It then
leaves that advice out while you keep driving the corner like that. If the problem comes back, it is
judged on the new pass and said again; other advice for the corner is not held back. When the pass
lacks the reading the cue is about (the throttle, the wheel, the gear), the line says "no data".

After the session, **Coach review** (from the session's ⋮ menu in Sessions) lists every cue with
what came of it on the next pass:

- **Done**, **Not done** or **No data**: whether you did what the cue asked, with what changed, for
  example "Braked at 95 m, 10 m later than before". It has no colour, because it is not about time.
  A gear cue shows the gear you were in ("In second gear, third before"); when the engine speed was not
  read, it says "no data".
- **Brake to throttle** is judged by the time between letting the brake off and pressing the accelerator
  again on that very pass: "0.12 s between the pedals, 1.10 s before". Under 0.3 s it is **Done**. It is
  worked out from the recorded pedals when you open the review, so with such a cue the review takes a
  little longer to open. It needs both pedals recorded without a break, a lap that counts, and no doubt
  about which pass it was. Otherwise the card reads **No data**, says only how far the return to throttle moved ("Back on
  throttle 11 m earlier than before"), and is not counted.
- The corner's time, twice: against the pass before the cue ("Corner 0.60 s faster than before the
  cue") and against the coach's target ("Corner 0.09 s faster than the target"). Green is faster, red is
  slower, whether the cue was done or not. Within 0.05 s it counts as no change.
- **Problem gone** or **Problem still there**: whether you still need the advice. Drives recorded
  before this was logged do not show it.

The line at the top counts the same things apart: "12 cues · 4 of 7 done · 5 of 8 corners faster · 2 of
8 beat the target". A pass without the reading a cue is about is not counted as not done, and praise
and lap times are not counted as cues to carry out.

## Voice and language

- **Language**: English or Polski. In Polish every cue is said in Polish ("Trójka, hamuj 10 metrów
  później, 100 przed zakrętem", "Trójka, szybciej w apeksie o 5 kilometrów na godzinę"), and the coach line and Coach review follow; the rest of the app stays in English.
- **Speech engine**: any text-to-speech engine on the phone, for example SherpaTTS with Piper
  neural voices.
- **Voice**: lists the chosen engine's offline voices of the chosen language, grouped by accent.
  ▶ plays a sample. **More voices in Android settings** opens Android's text-to-speech settings
  to download more.
- **Speed** (0.8× to 1.5×) and **Pitch** (0.7× to 1.3×).
- **Test voice** says a sample cue on the current audio output.
- **Advanced › Voice playback**: **Pre-rendered** says each word and number from clips made at
  the start of a coached session, so a cue starts sooner but sounds more clipped; **Live** speaks
  each cue whole.

## Headset delay

Nothing to do but connect the headset. At the start of every coached session, and whenever the
audio output changes, the coach measures how long the sound takes to reach the headset and says
each cue that much earlier. **Settings › Spoken coach** shows the delay measured now and on which
device. **If it can't be measured** sets the delay used when Android gives no audio clock.
