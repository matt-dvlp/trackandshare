# Waymark Track: notes

Fork of Samq64/OfflineGPX (GPL-3.0). Goal: offline GPX recorder + map track-following (upstream) plus, optional and off by default:
live location sharing to an endpoint, end-of-workout upload of the whole GPX to a second endpoint, and a quick activity chip
that can be changed during the recording. Working name "Waymark Track" (placeholder, may change; applicationId too before any public release).
Index: `~/apps/README.md`. General lessons: `~/apps/LESSONS-ANDROID.md`.

## Where / how
- Clone: `~/apps/waymark-track`, branch `master`. `origin` = matt-dvlp/waymark-track, `upstream` = Samq64/OfflineGPX (pull upstream changes with `git fetch upstream && git merge upstream/master`).
- applicationId `app.waymark.track` (installs next to upstream `dev.samuelq.gpx`). Code namespace stays `dev.samuelq.gpx` on purpose (easier upstream merges). All `packageName` uses in code are consistent with that.
- CI: `.github/workflows/build-apk.yml` runs unit tests, then signed minified release APK, publishes release `waymark-track-latest`:
  https://github.com/matt-dvlp/waymark-track/releases/download/waymark-track-latest/waymark-track.apk
- versionCode = 100 + GITHUB_RUN_NUMBER; versionName 0.4.0-wm.
- Signing: own PKCS12 key (alias `waymark`). Secrets on the repo: WM_KEYSTORE_B64, WM_STORE_PASS, WM_KEY_ALIAS.
  Local copy in `.signing/` (gitignored; back it up off-server, losing it means uninstall to update). Cert SHA-256 D7:F9:EF:7A:CA:81:48:3A:95:15:F1:B4:1C:96:A3:63:7E:A9:A5:7B:6F:3B:29:8B:44:F1:36:88:56:6B:BB:AD.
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
- Name: **Track & Share** (repo/applicationId still `waymark-track` / `app.waymark.track` until renamed; renaming = reinstall, `&` must be `&amp;` in strings.xml). Check for name clashes before publishing.
- Upload body = GPX (local GPX file is always kept on the phone; only the server-side file sync becomes unnecessary).
- Two independent settings sections: **Live** (URL, token, on/off, interval 1 or 2 min fixed, partial switch) and **Workout upload** (URL, token, on/off). Same URL in both is allowed; every request carries `kind=live|workout` + track id. Token as `Authorization: Bearer`. Live payload = fixed JSON (position, time, accuracy, altitude, speed, bearing, battery, activity, track id). The server's format/tokens are the user's business; document the request format in this file when built. Open: keep live format compatible with what Posizione accepts from Ping/OsmAnd, or new JSON (check Ping's sender first).
- **Partial switch** ("Also build a partial workout online", default off, greyed unless Workout upload is on): off = pings are position-only (no track id); on = pings carry the track id and the final upload replaces the partial.
- **Sharing model**: shares only during a workout by default. Settings: "Share automatically with every workout" (default off), "Keep sharing N min after the workout ends" (default 10, only with auto-share), default duration for the on-demand button.
- **Map-screen icon**, always visible once a live URL is set: grey = not sharing → tap = popup Start (during this workout, 10 min, 30 min, 1 h, 2 h, until I stop; default from settings); green + time left = sharing → Stop / add time; amber = last send failed (tap shows "last sent hh:mm"). Hidden (or setup shortcut) if no live URL.
- Sharing is its own session separate from recording (own GPS request at the chosen interval, stop time persisted on the phone, survives kill/reboot, never runs forever), with a persistent notification "Sharing until hh:mm" + Stop button. Started only by the user or by a recording they start, app in foreground, so no background-location permission expected (verify). After the workout ends pings continue without track id.
- Activity chip: changeable any time during the recording (see plan #2).
- Smallest on-demand duration 10 min.
- Two kinds of stop (confirmed 2026-12-15): **Stop sharing** (icon/notification button) ends sharing immediately, also during the post-workout tail. **Stop recording** ends the workout and starts the tail (sharing continues N min, default 10, countdown shown) when "keep sharing after the workout" is set; without it sharing ends with the workout.
