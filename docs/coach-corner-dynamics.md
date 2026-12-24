# Corner dynamics observations (FBBD-571)

Baseline [FBBD-570](https://kozucharkadiusz.atlassian.net/browse/FBBD-570) at bcdda8e208. This extends [FBBD-321](https://kozucharkadiusz.atlassian.net/browse/FBBD-321) under [FBBD-545](https://kozucharkadiusz.atlassian.net/browse/FBBD-545). No new spoken instructions. A steering manoeuvre alone cannot establish tyre slip.

## What the baseline sees

* Steering.kt signs wheel and curvature into the turn. It stops looking for countersteer at the last near-peak sample and accepts one opposite sample of 5 degrees. A steering correction, a change of bend and a slide can all meet that test. SteeringModel.kt already requires matching verified geometry to compare excess wheel.
* PassMeter in Passes.kt uses fresh fixes in each corner window. The original observation loses timestamps and pedal context before steeringPass. LineSteering.kt computes curvature on the driven path and samples every 2 m on the reference axis. Interpolated stations can repeat one sensor reading. Preserve source times across both paths.
* LineAdvice.kt and SpeedCause.kt translate opposite lock into a throttle instruction. RecentPasses.kt uses median timing but keeps the last wheel trace. CueConfidence.kt grades position gaps, speed, identity and time spread. None of these grades establishes the cause of a slide. Record observations before testing lap rank or time loss.
* Keep the time between pedals and the outcome UI with FBBD-556 and #667–#669. Keep the vehicle and layout filters from FBBD-547. Legacy cue codes must remain readable.

## Source boundaries

| Input | Clock and units | Constraints |
| --- | --- | --- |
| Phone GPS | Session microseconds, km/h, geographic positions | Heading, curvature and differentiated speed share a source. Phone IMU axes include gravity. Raw phone axes cannot confirm slip. |
| RaceBox Micro | RaceBoxDecoder at up to 25 Hz, g and deg/s with position | A still calibration levels tilt and subtracts bias but cannot establish mounting yaw. Do not silently interpret device axes as vehicle axes. |
| OBD | Polled asynchronously, often 7–20 Hz | Use the original sample time. No fresh brake channel means brake state unknown. A delayed GNSS fix cannot be aligned to another clock by simply reusing the latest pedal. |
| FR-S CAN | Wheel positive left in degrees at about 50 Hz. Accelerator percent and RPM at about 100 Hz | Brake pressure in bar and percent position come from the same byte. Count once. The existing map has no four-wheel speeds. |
| iRacing | IracingSample carries radians, m/s, m/s², pedal fractions, gear and RPM. IbtImport defaults to 20 Hz from 60 Hz | SimSession.fix forwards km/h, percent throttle, degrees and RPM. It drops brake, body yaw, acceleration and gear. Some positions are reconstructed using yaw. |
| Assetto Corsa | AcSamples reverses the steering sign and scales by half lock before converting to radians. Game acceleration in g becomes m/s² | Default 450° half lock is only a scale assumption. Neither half lock nor simulator identity establishes ratio or wheelbase. |
| VBD import | LiveVbo uses deg, %, rad yaw and clockwise heading. IbtImport can derive course from positions | Yaw is an angle, not a rate. Course and yaw may derive from the same sample. Missing exported fields can be zero-filled. No independent confirmation from those pairs. |

VBD inspected at 194283d5. It pins BetterDriver 6573ef9a. Updating that dependency and explicitly declaring aligned, independent channels is separate work. The F4 geometry remains unknown. No simulator files with independently labelled tyre slip were found in either repository. The embedded T5 cue log contains aggregates only.

## Observation contract

Live passes emit `coach_dynamics` records via CoachSession, separate from cue and result events. Each JSON record holds the lap, the coach corner number and a DynamicsEvent. Its outer timestamp is when the window closed. Use the event's `startUs` and `durationUs` for alignment on the recording clock. The position in metres is on the reference path. During replay from LapTrace the clock is relative to that lap. The line analysis stores session-relative events per eligible lap and segment in LineAnalysis and LinePlan. A segment ID and a spoken turn number are different identifiers. A comparison should match the window and time, including wraps at the line.

These thresholds are provisional. They control observation and conservative suppression. They have not been calibrated against labelled grip loss.

* Countersteer requires opposite lock of at least 5° over three distinct packets and 80 ms. A confirmed change of bend trims the preceding 12 m to cover the steering lead. The detector also checks for separation from the previous bend. Untimed legacy tests can establish a hand movement over distance but cannot create a timed diagnostic.
* Use the measured minimum-speed station as an apex proxy. The middle covers 8 m on either side. An event belongs to the phase of its onset. A long event or a large steering change raises intensity independently of evidence quality.
* An increase of at least 12° of excess wheel relative to sustained earlier readings in the same bend with verified geometry is a front-grip hypothesis. An independently measured left acceleration compatible with the path can raise support. Excess alone cannot establish the cause. The geometry is never transferred to F4.
* Opposite lock with sustained excess rotation (12°/s above the path rate) or a comparable body/course angle difference of at least 4° can raise a rear-grip hypothesis. The comparison needs an independent motion source. Three packets from a single method must span 80 ms. A body/course comparison needs fresh, distinct packets for both. The reported rotation interval covers only the supported portion of the opposite lock. A heading or an angular rate labelled as GPS cannot become an inertial measurement. A device Z gyro first needs scale and polarity agreement on ordinary preceding samples. Misalignment, banking, out-of-plane motion and GNSS delay remain limitations. Raw VBD yaw is not accepted as a yaw rate.
* A possible brake, lift or power context also needs fresh pedal and longitudinal evidence. Require two consistent brake packets. A throttle transition must hold across both ends of the interval. Unknown brake state prevents guessing a lift or power cause. Contradictions or missing independent evidence leave the context unknown. Per-wheel speed differences, RPM and gear remain context only. No axle, torque or tyre model is inferred.
* The recorder and line adapters bind named channels with explicit units. Maximum age is 150 ms, tightened to 80 ms for corroboration. A gap above 200 ms splits episodes. The actual preceding sample is used at the line's 2 m stations. LiveFixAge shifts live diagnostic queries to the measured fix time using a per-channel buffer of up to 2 s or 512 packets. Corrected recordings need no further shift. Receiver age is treated as zero until measured. Stamp freshness does not compensate an unknown physical transport delay.
* Multiple steering corrections use distinct releases and reapplications. A late unwind is a comparison with another actual opening, timed within the last 20 m of continuous readings. No duration is invented across missing fixes.
* Low or moderate support is a qualitative assessment. Proposals are Polish review text with a single priority per pass. The event logger has no voice output. Existing escalation and the independent model voice are held while stability is unresolved. A clean usable pass at pace with wheel coverage at the same corner releases the hold. A later incident also blocks a plan based on an earlier fastest lap, including the beyond-best braking estimate.

## Validation boundary

Keep synthetic cases, augmented real paths and untouched sessions separate. DynamicsDetectorTest, OppositeLockTest and DynamicsCoachTest exercise constructed signals. SteeringRealTest adds synthetic steering to measured paths. DynamicsCorpusTest reads the original six Jastrząb and three Silesia recordings. CueTakeawaysTest uses the real VBD Hungaroring F4 T5 summary. Its times survive independently of the unverified steering estimate. The summary cannot establish onset, duration, tyre slip or cause.

Before enabling new speech, collect synchronized raw packets, a verified vehicle profile, source clock offsets, mount orientation and independently annotated episodes and clean turns. Include direction changes, braking, lift, acceleration, recovery and grip transitions. Split by session and vehicle before fitting thresholds. On held-out drives match one prediction to one annotation in the same corner and phase with overlapping time. Report coverage, precision, recall and false alerts per 100 labelled clean corners by source and context, with abstentions visible. Review contradictory advice and latency separately.
