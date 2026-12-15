# Track & Share: to do

- Adaptive live interval (faster when moving, slower when still). First version = fixed 1 or 2 min. (decided 2026-12-15)
- Off-route warning when following an imported track (small add-on; upstream has no routing on purpose).
- Offline-vs-online F-Droid wording: README/description must say "can send data to your own server if you choose"; remove CheckNoNetworkPermissions only when INTERNET is added (step 3).
- Settings → source link (`REPO_URL` in SettingsScreen.kt) still points to upstream OfflineGPX; point it to this repo. Theme name `Theme.OfflineGPX` and the `dev.samuelq.gpx` namespace can be renamed any time (cosmetic, no upstream merges any more).
- Activity presets: editable/reorderable list in settings (first build has a fixed list + library categories + Custom…). Vector icons instead of emoji. Maybe Rowing preset.
