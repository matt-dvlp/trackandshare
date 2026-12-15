# Track & Share: notes

Fork of Samq64/OfflineGPX (GPL-3.0). Goal: offline GPX recorder + map track-following (upstream) plus, optional and off by default:
live location sharing to an endpoint, end-of-workout upload of the whole GPX to a second endpoint, and a quick activity chip
that can be changed during the recording. Name **Track & Share**; repo/folder/id all `trackandshare` (renamed 2026-12-15 before any install).
Index: `~/apps/README.md`. General lessons: `~/apps/LESSONS-ANDROID.md`.

## Where / how
- Clone: `~/apps/trackandshare`, branch `master`. `origin` = matt-dvlp/trackandshare, `upstream` = Samq64/OfflineGPX, **reference only: we do not merge it any more (decided 2026-12-15, too many edits)**. If an upstream fix is wanted, port it by hand (`git fetch upstream`, read the diff).
- applicationId `app.trackandshare` (installs next to upstream `dev.samuelq.gpx`). Code namespace still `dev.samuelq.gpx` (kept only for the diff size; no upstream merges any more, so renaming it is optional and purely cosmetic). All `packageName` uses in code are consistent with that.
- CI: `.github/workflows/build-apk.yml` runs unit tests, then signed minified release APK, publishes release `trackandshare-latest`:
  https://github.com/matt-dvlp/trackandshare/releases/download/trackandshare-latest/trackandshare.apk
- versionCode = 100 + GITHUB_RUN_NUMBER; versionName 0.4.0-wm.
- Signing: own PKCS12 key (alias `trackandshare`, regenerated at the rename). Secrets on the repo: TS_KEYSTORE_B64, TS_STORE_PASS, TS_KEY_ALIAS.
  Local copy in `.signing/` (gitignored; back it up off-server, losing it means uninstall to update). Cert SHA-256 31:ED:5D:C5:F3:08:10:FE:5B:8B:C9:60:3D:C8:E7:C6:25:4C:A7:CC:22:AF:26:F6:F4:D7:AF:A6:E6:2E:0C:73.
- No Gradle here: compile only in CI.

## Plan (agreed 2026-12-15)
1. Fork + CI build (this step).
2. Activity chip on the map/recording screen: icon top-left, tap = quick menu, changeable any time during the recording, one category per track (last value wins), stored in the recording log (WAL) so a crash keeps it; save dialog pre-filled. Preset list editable in settings; names should match the server's `activity_kinds.php` (Personal gym).
3. Live sharing (optional, own URL + token + interval 1/2 min), send from RecordingService.onFix via a retry queue. Needs INTERNET (remove CheckNoNetworkPermissions then; do NOT add ACCESS_NETWORK_STATE, just retry with backoff). Include the activity in each position. Write own sender, do not copy Ping code (GPL-2.0-only vs GPL-3.0).
4. End-of-workout upload of the whole GPX (body = GPX; track id, name, activity, start time as fields) to a second URL + token, retry queue, per-track state (pending/uploaded/failed). Same track id as the live stream so the final upload REPLACES the partial one (heals gaps). Server dedups by track id.
5. Server: two public token-checked endpoints under `open/<project>/`, reuse the existing GPX importer (cron_gpx.php → gym cardio); partial tracks marked in progress, stale after some hours.
- The local GPX file is always kept on the phone. Only the server-side file sync (FolderSync) becomes unnecessary; keep GPX export as a fallback.
- No offline-only flavor: it would equal upstream. One build.

## Decisions still open
- Final name + applicationId. GPX body vs JSON (recommended GPX). One URL/token or two. Whether partial workouts show in gym cardio or only on the Posizione map.

## Decisions 2026-12-15 (discussion, nothing built yet beyond step 1)
- Name: **Track & Share** (`&` is `&amp;` in strings.xml). Check for name clashes before publishing.
- Upload body = GPX (local GPX file is always kept on the phone; only the server-side file sync becomes unnecessary).
- Two independent settings sections: **Live** (URL, token, on/off, interval 1 or 2 min fixed, partial switch) and **Workout upload** (URL, token, on/off). Same URL in both is allowed; every request carries `kind=live|workout` + track id. Token as `Authorization: Bearer`. Live payload = fixed JSON (position, time, accuracy, altitude, speed, bearing, battery, activity, track id). The server's format/tokens are the user's business; document the request format in this file when built. Open: keep live format compatible with what Posizione accepts from Ping/OsmAnd, or new JSON (check Ping's sender first).
- **Partial switch** ("Also build a partial workout online", default off, greyed unless Workout upload is on): off = pings are position-only (no track id); on = pings carry the track id and the final upload replaces the partial.
- **Sharing model**: shares only during a workout by default. Settings: "Share automatically with every workout" (default off), "Keep sharing N min after the workout ends" (default 10, only with auto-share), default duration for the on-demand button.
- **Map-screen icon**, always visible once a live URL is set: grey = not sharing → tap = popup Start (during this workout, 10 min, 30 min, 1 h, 2 h, until I stop; default from settings); green + time left = sharing → Stop / add time; amber = last send failed (tap shows "last sent hh:mm"). Hidden (or setup shortcut) if no live URL.
- Sharing is its own session separate from recording (own GPS request at the chosen interval, stop time persisted on the phone, survives kill/reboot, never runs forever), with a persistent notification "Sharing until hh:mm" + Stop button. Started only by the user or by a recording they start, app in foreground, so no background-location permission expected (verify). After the workout ends pings continue without track id.
- Activity chip: changeable any time during the recording (see plan #2).
- Smallest on-demand duration 10 min.
- Two kinds of stop (confirmed 2026-12-15): **Stop sharing** (icon/notification button) ends sharing immediately, also during the post-workout tail. **Stop recording** ends the workout and starts the tail (sharing continues N min, default 10, countdown shown) when "keep sharing after the workout" is set; without it sharing ends with the workout.

## Progress
- 2026-12-15 step 2 (activity chip) built, CI pending, phone test pending. Chip = `ui/record/ActivityChip.kt`, top-left on the map while recording (menu: presets Walking/Hiking/Running/Cycling/Swimming/Other, then categories already in the library, then Custom…). The activity is the track's category (GPX `<type>`). Plumbing mirrors the colour: `RecordingSession.activity`, `ACTION_ACTIVITY`, `RecordingController.setActivity`, `RecordingState.Active.activity`, WAL line `A,<base64>` (format VERSION NOT bumped on purpose: old logs stay recoverable; last A line wins; blank clears). Starts as the last saved recording's category, else Walking; a resumed recording restores its own. Save/Stop dialog pre-fills with the chip's activity (recovered recording: the log's). Preset names are fixed English strings in `ActivityPresets` because the server (`gym/gpx.php` GPX_ACTIVITIES) classifies by keyword in `<trk><type>`: walk, run/jog, hik/trek, cycl/bik/ride, swim, row; "Other" matches nothing (= generic). Emoji used as icons for now.
- 2026-12-15 step 2 confirmed on the phone (incl. force-stop recovery).
- 2026-12-15 step 3 (sharing session) built, CI pending, phone test pending. **Sends nothing yet; no INTERNET permission yet** (step 4). Code in `data/share/`:
  - `SharingSession` = pure state machine (injectable clock, epoch-ms stop time, unit-tested in `SharingSessionTest`). Modes: timed, with-workout (+ tail), indefinite. The later end always wins (a timer that outlasts the workout is not cut short; a tail never shortens a timer). `addTime` is a floor under the tail. A follow-the-workout session whose recording never starts (location off/refused) gives up after 45 s without a tail; a missed end is caught by `tick()`.
  - `SharingController` (in `AppContainer`, process-wide) owns the session, persists it (prefs `sharing_state`), starts the service, watches `RecordingController.state` (only a real Active→Idle change starts the tail), exposes `SharingState` (phase, last fix, location off). `SharingService` only samples GPS (own request at the chosen interval via `LocationSource.locations(intervalMillis)`, raw `Location`, keeps speed/bearing for step 4), shows the notification (channel `sharing`, id 3, Stop button) and ticks every 15 s. `START_NOT_STICKY`.
  - **Restart rule**: nothing resumes sharing (a background restart can't get location). At launch `SharingSession.wasInterrupted(stored)` is true for anything that was active and still had time (indefinite, with-workout, or time left) and a "Sharing stopped" notification (id 4) is posted; stored state is cleared. A recording recovered after a crash is therefore never waited for.
  - **Start rule**: the service is only started from the UI call (icon dialog, or `startWithRecordingIfAuto()` in the same tap as `recorder.start()` / resume). The tail and expiry never start a service, they only move times, so stopping a workout from the notification while in the background still works.
  - Starting is refused with a message if notifications are off (`canShowSharing()`); location permission goes through the same `rememberLocationRequest` as recording.
  - Settings (`SharingSettingsRepository`, prefs `sharing_settings`; token in `sharing_secrets`, kept out of transfers and out of `SharingSettings` state so it can't be logged): live on/off, URL (http/https), token, interval 1/2 min, share with every workout, tail minutes (0/5/10/20/30/60, default 10), default duration for the button. UI: `ui/settings/SharingSection.kt`; map button + dialog: `ui/share/` and `ShareButton` in `MapScreen.kt` (top bar, visible when live is on and a URL is set; grey/green + time left; amber for failed sends comes in step 4).
  - Phone-test observable: notification shows "Until hh:mm · last fix hh:mm", so fixes at 1/2 min intervals can be seen with no server. Test with any dummy URL (the button is hidden until live is on with a URL).
