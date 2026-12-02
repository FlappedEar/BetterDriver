# What's new

The full notes of every release are on
[GitHub Releases](https://github.com/FlappedEar/BetterDriver/releases) and in
[docs/release-notes](https://github.com/FlappedEar/BetterDriver/tree/main/docs/release-notes).

## iPhone and iPad (TestFlight)

- 30 Oct: Progression at a track, Coach review, Every pass, the Map tab's Laps view, Compare laps
  from any sessions, driving-state strips, corner corrections and **Make a track from this
  session**; coach corner flags in Where time goes; a smooth track screen through long
  recordings; Share with video no longer runs out of memory; phone video always landscape and a
  **Video** tab in a session; the iPad laid out as an Android tablet, without **Drive**.
  See [iPhone and iPad](ios.md).

## 1.39.1

- Coach: after a slower lap, the coach names the corner where the time went only when it explains at least half the gap, measured against the best lap; a lap that lost time in a spin or a slow corner says the gap alone.

## 1.39.0

- Map tab: a card under a corner's to-do shows why its exit was slow, step by step, and where the loss starts.
- Coach: a lap out of the pit lane gets no lap time, no "losing in Turn 1" and no cue result for its first slow corners; it starts a new stint for "best yet".

## 1.38.0

- Learning coach: pick the next session's exercises on a session's **Summary** and see the result of a driven exercise there, with an optional question.
- Coach: every number with its unit; the brake point only counted to the corner's start; on a short straight, what the faster pass did differently instead of "more speed".
- Coach: corners you named in the track editor are said by their names.
- Coach: new targets when a corner stops improving, and a quieter coach ("best yet" once per corner per stint, other laps as their gap to the best and where time was lost).

## 1.37.0

- Coach: a corner cue asks for what your usual pass at that corner needs, not what one odd lap did, and does not ask again for a change you already made on the last lap.
- Learning coach (first steps, no screen yet): the app measures the brake-to-throttle gap at every corner and can propose exercises and measure their result; nothing changes in what the coach says until an exercise can be picked.

## 1.36.0

- Coach: a corner after a straight too short for any cue now gets its cue one straight earlier, in its shortest form, when the corner before it has nothing to say.
- Coach: it coaches every track corner and aims at the same corners and target lap as the line plan on the **Map** tab.
- iPad: **Share log** in **Settings › Diagnostics** is no longer covered by the navigation bar.

## 1.35.0

- Phone video: a new file every 5 minutes, so a crash or a dead phone loses at most the last few minutes of video.
- Recording: a STOP that could not write the end of the session says so instead of "saved".
- iPhone: **Share** right after **STOP** waits for the phone video to finish.
- Coach: no corner cue when the time lost there is within the corner's usual lap-to-lap spread; the line plan's target lap is matched by its start, and the coach aims only at a pass you have driven at least twice.
- Analysis: a lap through the pit lane is an in lap and the lap after it an out lap, as in live timing; neither is ranked as best lap or used as the coach's reference.
- Android: the phone camera keeps retrying after an error for the whole session, and a **Phone video stopped** alert shows on the track screen.
- Android: a failed GoPro download leaves no partial file.
- iPhone and iPad: a restore that could not finish closes the app to a **Restore unfinished** screen with **Try again**, as on Android.
- iPhone and iPad: after **Clear log**, the next shared log holds nothing from before the clear.
- iPhone: a session lists every source it recorded; the VBO leaves out a cached fix from before the session start.
- Import: VBO speed in knots and each acceleration axis in its own unit are read correctly.
- About: all four bundled fonts are credited.

## 1.34.1

- iPhone and iPad: every tab shows its title at the top again; on iOS 27 the top was empty and **Sessions** was drawn over the first session card. On the **Car** tab, **Edit** sits beside the car's name.

## 1.34.0

- Video: choose what the overlay shows. Switch widgets on or off, move them, and add up to five value plates from any recorded channel (Video tab or **Settings › Video**).
- Video: a weather plate in the Tech HUD (sky, temperature, track surface, wind, humidity).
- iPhone: the GNSS-lost banner is logged as on Android.
- Android: the lap review keeps playing when the sessions list refreshes.
- Android: a split phone video file has sound from its first frame.

## 1.33.7

- iPhone: phone video keeps its sound after the coach speaks. With the coach on and the phone camera recording away from a saved track, the coach says a short voice check 30 s after **START** and then every 2 minutes, logged so a road drive shows the sound going on.
- iPhone: after **STOP** the coach says nothing more from that session.
- iPhone: the **START** sheet says how long the chosen video mode fits in the free space; the track screen warns with minutes of video left under 10 minutes.
- iPhone and iPad: a session shared by AirDrop, an export or a video with data no longer leaves a full copy behind; the iPad removes the received file after import.
- iPhone: an error opening a phone video file is retried instead of ending the session's video, and the track screen says **Phone video stopped** while it is stopped; a video's finish goes on for a moment when the app leaves the screen.
- iPhone: the first session at a new track feeds the coach for the track made from it.

## 1.33.6

- iPhone: the drive log records each GPS receiver and sensor pick on **START**, so a pick that comes undone shows in the log.

## 1.33.5

- Android: the chosen GPS receiver, OBD adapter, heart-rate strap and tyre bridge stay connected from the moment they are chosen until the app closes; **Equipment** and **START** show them as **Connected**.

## 1.33.4

- iPhone: the chosen GPS receiver, OBD adapter, heart-rate strap and tyre bridge stay connected from the moment they are chosen until the app closes.
- iPhone **START** sheet: a picked GPS receiver no longer deselects itself a few seconds later.
- iPhone: the app log records whether a share (AirDrop, Files) completed, was cancelled or failed.

## 1.33.3

- iPhone: phone video is written without movie fragments again, as before the failed video files of 3 Nov.
- iPhone: **Video with data** keeps saving with the screen locked or another app in front.
- The VBO export is always written, without the G columns if their analysis fails, and never with a value that is not a number.

## 1.33.2

- **Watch video** and **Video with data** show the heart rate of imported RaceChrono sessions.
- Android **Watch video** with the phone sideways: the picture takes all the height but one row of controls.
- The TRACK map's trail starts at the start/finish line: nothing on the out lap.

## 1.33.1

- **Watch video** and **Video with data**: the TRACK map's trail is green where the lap is ahead of the best lap before it and orange where it is behind; amber with no lap to compare.
- The **Composite lap video** sheet under the lap times has **Watch** next to **Export**.
- The out lap is no longer lap 1: video, lap review, the lap picker, the track screen and coach cue cards number laps as the analysis does (out lap = **OUT**).
- Track editor: a start/finish line fitted on a lap leaves out a pit lane next to the straight.

## 1.33.0

- Choose every device at **START**: GPS, cameras, car data, heart-rate strap and tyres; the choice is kept for the next session.
- A heart-rate strap added in **Settings › Equipment** is the one that records.
- iPhone: a recording keeps running with the phone locked or another app in front.
- The vLinker OBD adapter reconnects within seconds when it stalls.
- The track screen's status strip is icons only, with a tyre icon while the tyre bridge sends values.
- **Watch video** and **Video with data** compare each lap with the best lap set so far.
- iPad and Mac: **Lap review** plays both videos in step.
- The **Track day** card counts every session at the saved track.

## 1.32.0

- iPhone: phone video keeps recording after a failed file instead of stopping after three.
- Every page in **Settings › Equipment** shows live data without a session (Android and iPhone).
- A tyre whose value has not changed keeps recording its last reading.
- Session export (VBO, VBO with video, CSV, GPX) opens the share sheet, as **Share log** does (Android and iPhone).
- VBO exports never go back in time (the iPhone's cached first GPS fix and repeated fixes are left out).
- iPhone and iPad: deleting a track also deletes its coach files, as on Android.

## 1.31.0

- iPhone: records from a Wi-Fi GPS (NMEA or RaceChrono DIY), a Bluetooth LE GPS and a RaceChrono
  DIY Bluetooth GPS, added in **Settings › Equipment** as on Android.

## 1.30.1

- **Watch video**, the **Video** tab and **Realistic optimal video** are left out for a session
  without video, instead of showing greyed out or opening an empty player (iPhone and iPad session
  menu too).

## 1.30.0

- iPhone and iPad: Android's look, with dark cards, amber headings and Android's tab icons; Drive's
  Pinned cards, Sessions by day with a Track day card, and the Summary's Pinned and Highlights.
- The same drive is no longer listed twice: importing it again is refused, and extra copies are
  removed at start.
- Lap review plays two videos smoothly on iPad and Mac. On the iPhone, a video with data plays on
  after a seek.
- Track editor: lines fit the track's real width, with **Width −/+** to change it.
- Saved perfect-lap videos keep MapTiler's satellite photo when a MapTiler key is entered.
- Google's satellite photos stop at 2,500 tiles a day per device, inside Google's free tier.
- iPhone: the Car tab shows the whole drive for a session without laps, and tyre pressures no
  longer mix into car channels such as coolant and RPM.

## 1.29.0

- Android: Google's satellite photo in the track editor and under the perfect lap in 3D, with
  your own Google Map Tiles API key (**Map › Add Google key…**). See [Drive](drive.md#satellite-map).
- The OBD page and Settings name the Bluetooth LE OBD-II adapter in use, not the Wi-Fi adapter
  listed before it. On the iPhone, the Wi-Fi adapter's page shows its address.
- iPhone and iPad: a video with data has its own seek bar, as on Android, so scrubbing works
  on a Mac, and Close no longer covers AirPlay.
- iPhone: the coach keeps each session's next focus for the next coached session at that track,
  and accounts for how old each GPS fix is, as on Android.

## 1.28.0

- Android: a new look outside the car (dark cards, amber headings, Inter font). A session's
  Summary opens with **Pinned** and **Highlights**, then the lap times. The track screen is unchanged.
- Video tab: the realistic optimal and the raw theoretical best can be watched, not only saved,
  on Android, iPhone and iPad. See [Lap analysis](analysis.md).
- Tablets (Android and iPad) only review sessions: the tabs are **Sessions** and **Settings**.
  Recording, equipment, the track screen, video and spoken-coach settings are on the phone.
- Tyre pressures and temperatures from the FlappedEar TPMS bridge: add **Tyre pressure bridge**
  under Equipment, and every session records each tyre, on Android and the iPhone. See
  [Equipment](equipment.md).
- Each session keeps the weather at the track (Open-Meteo): a **Weather** card in the Summary
  with "last time here"; on a damp or wet track the coach says lap times only. See
  [Spoken coach](coach.md).
- Spoken coach: on a first visit to a track it asks only for what was already driven, a cue cut
  off before its end earns no praise, and cue timing follows the speech rate setting.
- Android video: the last file's sound now runs to the moment you stop recording.
- iPhone and iPad: sharper satellite photos under the track editor and the 3D lap (Google or
  MapTiler when a key is entered, else Apple), with the photo's credit on the map.
- iPhone: sensors and GPS no longer wait for the disk while recording, and phone video is
  written in 2 s pieces, so a file cut off by a killed app still plays.

## 1.27.0

- iPhone: only the OBD-II adapters and the heart-rate strap listed in **Settings › Equipment**
  record. One removed there is not used again. The Wi-Fi OBD-II adapter is added under
  **Add without Bluetooth**, as on Android.
- iPhone: a GoPro's clips download over its Wi-Fi after the drive and line up by its GPS, as
  on Android. See [Equipment](equipment.md).
- iPhone and iPad: **Realistic optimal video** under the lap times in the Summary, as on
  Android.
- iPhone: the coach can speak its cues from clips made at the start of a coached session
  (**Settings › Spoken coach › Voice playback: Pre-rendered**), as on Android.

## 1.26.0

- iPhone and iPad: **Back up** and **Restore** in **Settings › App**, **Import** in Tracks and
  **Share** in the track editor. The files open on the Android app too, and Android's backups
  open on the iPhone.
- iPhone: the first-run setup checklist with Android's four steps (permissions, GNSS receiver,
  cameras, car) and **Settings › App › Run setup again**. The iPad opens on **Sessions**.

## 1.25.0

- On a tablet (Android and iPad) a list button at the left of the session's bar hides the
  session list so the analysis takes the whole width, and shows it again. See
  [Lap analysis](analysis.md).
- The **Gear** tile and the video's gear stay on the gear through the torque converter's slip
  and change where the RPM steps, so they no longer show a dash for seconds under braking and
  back on the throttle. See [Track screen](track-screen.md).
- iPhone and iPad: the realistic optimal and the raw theoretical best can be saved as video from
  the **Video** tab, as on Android.
- iPhone and iPad: the track editor opens on Apple Maps satellite imagery (Satellite/Map switch)
  and the perfect lap in 3D shows the satellite photo under the road.
- iPhone: RaceBox diagnostics and the camera test in **Settings › Diagnostics**, as on Android,
  and the log has the once-a-minute load line while recording.

## 1.24.0

- An Android session with video gets a **Video** tab after **Car**, as on the iPhone and iPad:
  pick the whole session, a composite lap or a lap, then **Watch** or **Save video**. See
  [the Video tab](analysis.md#the-video-tab).
- iPhone: **Demo track** and the built-in replay drives, the same laps as Android. See
  [Try it without a track](demo.md).
- iPhone and iPad: **Last focus · what came of it** and the **Data quality** card on the Summary,
  as on Android. See [Getting faster](getting-faster.md) and [Lap analysis](analysis.md#summary).
- A heart-rate strap and a RaceBox reconnect on the iPhone as on Android.

## 1.23.0

- **Gear** can be picked as a track screen tile (Settings › Track screen), worked out from RPM and
  speed; a dash while it cannot be read. See [Track screen](track-screen.md).
- The video's RPM gauge shows the gear large, with the speed small under it and no RPM number,
  on Android and the iPhone. See [Export](export.md).

## 1.22.1

- A session recorded at 1 Hz (phone GPS) no longer shows a raw theoretical best or realistic
  optimal slower than its best lap; when the segments cannot add up to one, they are not shown.
- **Settings › Diagnostics › Share log** is checked by the app's tests on every build, on Android
  and on the iPhone and iPad. See [Settings](settings.md).

## 1.22.0

- A session with no laps, such as a road drive, keeps the six analysis tabs: Summary has the drive,
  G-forces, acceleration runs and data quality, Car the whole drive's car values, and the tabs that
  need laps say so. The bar shows the session's start time and track, and its menu opens the
  track's progression and the coach review.
- An Android tablet is for analysis only: it has no **Drive** and opens on **Sessions**, as the
  iPad. See [Getting started](getting-started.md).

## 1.21.0

- A Bluetooth LE OBD-II adapter with a name the app does not know is offered in **Add equipment**
  when it advertises an ELM327 serial service. See [Equipment](equipment.md#obd-ii-adapters).
- A recording whose start fails part-way stops cleanly; a failed video write is reported at once;
  a bundle or backup holding the same file twice is refused.
- The iPhone and iPad catch up with Android's session review (above).

## 1.20.2

- OBD temperatures keep updating for the whole session: a request the car stops answering is tried
  again after 30 s, then less often.

## 1.20.1

- A smoother track screen in the first seconds of a session.

## 1.20.0

- **Live laps at a new track**: with no saved start/finish, the app places a provisional line once
  you have driven the loop about one and a half times, then times laps, sectors and delta live.
  See [Drive and tracks](drive.md).

## 1.19.0

- Car data comes back within seconds after the OBD-II adapter drops mid-drive, and the session's
  **Data quality** card has an OBD-II part.

## 1.18.0

- **Video with data** and **Watch video** draw FlappedEar Overlays' Tech HUD layout. See
  [Export and sharing](export.md#video-with-data).

## 1.17.0

- The **Car** tab is the car's own page, with **Scan car** and your own OBD-II and CAN parameters.
  See [Car](car.md).
- A lap's video with data starts and ends a few seconds around the lap.

## 1.16.0

- The track screen's tiles are set in **Settings › Track screen**, one layout per car. See
  [The track screen](track-screen.md#choosing-what-a-tile-shows).

## 1.15.0

- **Watch video**: a session's sheet plays its video with the data band over it (speed, G, the
  map with the car, lap and delta where there are laps), also for a drive away from any track.
  See [Watch a session's video](sessions.md#watch-a-sessions-video).
- **G with Phone GPS**: the G radar and G tile now work with the phone's own accelerometer, in
  any mount position. See [The track screen](track-screen.md).
- **Drive without laps**: a session with no laps shows its route coloured by speed, the speed
  along the drive, distance, time, and average and top speed.
  See [Lap analysis](analysis.md#a-session-without-laps).

## 1.14.0

- **Beyond your best**: where your best lap already matches its target, *Where to find time* lists
  the braking points you can move beyond your own best ("Brake up to 18 m later · start with
  10"), they fill free focus places, and the coach asks for the step.
  See [Getting faster](getting-faster.md#where-to-find-time).
- **Gear in the corner**: from engine speed, the app works out the car's gears from its own
  sessions. Where a lower gear pulls clearly harder at the apex speed, the Map tab says "2nd at
  the apex" with the reason, and the coach adds the gear to the brake cue ("Turn 7, brake at 80,
  second"). See [The spoken coach](coach.md#what-the-cues-sound-like).

## 1.13.0

- On the FR-S the coach says what the steering wheel did and why it cost time ("front slid,
  slower in", "ran wide, turn in more"), and the Map tab shows the wheel advice with your wheel
  trace against the target's.
- The analysis **Car** tab adds a **Steering · FR-S** card, and the pedal card adds brake
  pressure in bar.
- The perfect lap in 3D fills the picture, and pinch moves the camera nearer or farther.
- The CSV export's time column follows the receiver's GNSS clock, so it lines up with RaceChrono.

## 1.12.0

- A **G radar** on the track screen's second screen.
- On a gen-1 FR-S, car data comes from the car's own CAN bus at 20 to 100 times a second.
- Lap analysis on the tablet keeps its place when the tablet turns.

## 1.11.0

- **Track day**: a whole day at one track read as one.
- The perfect lap in 3D follows the car, over a satellite photo with a MapTiler key.
- Import shows its progress and takes several files at once.

## 1.10.0

- The getting-faster loop: **Where to find time**, the coach aiming at the line plan with line
  and throttle cues, the next session showing what was won back, and the perfect lap in 3D.
- A third track screen with the map of the next corner.
