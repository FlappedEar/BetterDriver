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
