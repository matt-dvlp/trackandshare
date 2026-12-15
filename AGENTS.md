A GPX recorder and manager for Android written in Kotlin and Compose with one optional network feature (location sharing to the user's own server; INTERNET is the only network permission). Vector based `.map` files are imported manually by the user. Try to avoid unnecessary app permissions and large (1MB+) libraries. Keep code comments concise. When an emulator is available specify it every time to avoid touching physical devices. The emulator's app state does not matter.

See README.md for the source layout and the build, test, coverage and style commands.

## Constraints

- `CheckNoNetworkPermissions` in `app/build.gradle.kts` fails the build if
  ACCESS_NETWORK_STATE or ACCESS_WIFI_STATE reaches the merged manifest (INTERNET is the app's
  own, for sharing; only `data/share/HttpPositionTransport` uses the network). A dependency that
  declares one is dropped, or has it stripped with `tools:node="remove"` and a comment saying
  why it works without it. Stripping can't leak, since the OS then refuses sockets, but a
  library that does use the network will fail. Any new permission must map to a feature a
  user can name.
- Location is platform `LocationManager` on `GPS_PROVIDER`. Not the fused provider: that
  needs Play services. Its altitude is converted to sea level by `core-location-altitude`,
  whose geoid map is bundled.
- VTM is on JitPack only; `settings.gradle.kts` lets JitPack serve that group and nothing
  else. Its SVG decoder is excluded since the theme draws no symbols.
- A track is a `.gpx` file in app-private storage, `filesDir/tracks/<row id>.gpx`; Room holds
  one row per track with its stats and bounding box, and no geometry. Parsed points are
  cached in binary under `cacheDir`, which is regenerable and never backed up or shared. A
  saved track's name, category and colour come from its row only, and go into a file only on
  its way out: export and share stream it through `GpxRelabeller`, writing the colour as the
  slot's Garmin `DisplayColor` name. An import takes its file's `<name>`, else the file's name,
  its `<type>` as category, and a Garmin colour as its slot; after that, recordings and imports are alike. An unnamed track is titled by its start;
  an untimed one has none and must keep a name. A file with only `<rte>`s is rewritten by
  `GpxWriter` as a track on import, so nothing past the parser handles routes; routes beside
  a track are ignored. Files opened or shared from other apps join the library, a `.map`
  known by its first bytes; only another app's `content://` is read, and never `*/*` shares,
  which would list the app for every photo. MainActivity is singleTask so they reach the one instance.
- Trim rewrites a file with `GpxWriter`, which writes only what the app reads, as for a
  recording: a trim often hides where a track began, so nothing unseen may outlive it. The original
  waits under `noBackupFilesDir/edits` for the undo, and is purged at the next launch.
  A recording appends to a line-per-fix WAL and becomes GPX on stop, so a crash leaves a
  recoverable log rather than truncated XML.
- The render theme is generated at runtime in the mapsforge theme dialect, from the app's
  colours; it expects the tags of the v5 files at download.mapsforge.org. VTM widens lines
  1.4x per zoom above z12 and the theme divides that back out.
- Data colours (charts, the six route colours) are fixed, checked for contrast against the
  map and separation under simulated colour blindness, one route colour per Garmin hue. Users
  may override each route slot per theme in Track colors; a slot keeps its Garmin name in files
  whatever its colour. A recording is drawn in the slot it will be saved with. Chrome follows
  Material You, light or dark per the Theme setting, applied as the platform's per-app night mode.
- Analysis invariants: a `<trkseg>` break is lost signal, so distance, the speed window and
  drawn lines never span it. Speed is differentiated over ~10 s, ascent uses a 3 m
  hysteresis on smoothed elevation, average speed is over moving time, and long series are
  reduced per pixel column keeping extremes.
- Releases are tagged, so persisted formats keep compatibility: the Room schema (bump its
  version, add a migration, keep the exported schema in `app/schemas` and extend
  `MigrationTest`), files under `filesDir`, settings keys, persisted enum names such as
  `RouteColor`'s, the WAL format and GPX output.
- The launcher icon draws the basemap's water, vegetation and road colours and the blue route
  slot; when those change, update its drawables and re-render
  `fastlane/metadata/android/en-US/images/icon.png` from them.
- Scope: a track recorder and viewer over an offline basemap, not a maps app. No routing,
  tile fetching, search or turn-by-turn. Never intercept back at the root.

## Tests

`GpxParser` takes an `XmlPullParser` factory in its constructor so tests can use kxml2;
android.jar's xmlpull classes are stubs.
`connectedDebugAndroidTest` runs on every attached device, so prefix it with
`ANDROID_SERIAL=<emulator>`.

## Shell

Quote globs meant for the command, such as `grep --include='*.kt'` and `--tests '*Wal*'`:
unquoted, the shell may expand them or, in zsh, fail on no match.
