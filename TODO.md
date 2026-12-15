# Track & Share: to do

- Live partial workout during a continued track's second leg (asked about 2026-12-15, left out on purpose): the server skips a uuid whose final GPX is in the inbox, so `ts_partial_run` (gym) would have to merge the final plus the newer pings, and the app (`RecordingService`, `partialSender.onPoint`, `RecordingViewModel.partialStatus`) would stop passing a null id / hiding the partial line when continuing. Also: the recording sheet's elapsed time includes the gap between legs.
- Adaptive live interval (faster when moving, slower when still). First version = a fixed choice of 1/2/5/15/30/60 min. (decided 2026-12-15)
- Off-route warning when following an imported track (small add-on; upstream has no routing on purpose).
- F-Droid wording: README, FAQ and fastlane descriptions updated in step 4 ("can send data to your own server if you choose"). F-Droid may also want an anti-feature note for the optional network use.
- Settings → source link (`REPO_URL` in SettingsScreen.kt) still points to upstream OfflineGPX; point it to this repo. Theme name `Theme.OfflineGPX` and the `dev.samuelq.gpx` namespace can be renamed any time (cosmetic, no upstream merges any more).
- Activity presets: editable/reorderable list in settings (first build has a fixed list + library categories + Custom…). Vector icons instead of emoji. Maybe Rowing preset.
