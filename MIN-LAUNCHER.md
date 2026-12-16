# Min Launcher

Fork of [Lawnchair](https://github.com/LawnchairLauncher/lawnchair)
(16-dev, Launcher3 from Android 16, Apache-2.0 — see LICENSE.txt).
Fork: https://github.com/jps-yes/lawnchair, branch `min-launcher`.
Attribution: Lawnchair team and AOSP Launcher3 contributors; Min
Launcher changes are the rebrand (github flavour:
`pt.jsilva.minlauncher`, "Min Launcher") and the JSON layout config.

## Why
Pixel look + dense grid + a layout config file the agent can edit and
João imports, so the home screen can be organised for him. No ads
added; no new permissions added by Min changes.

## Install
1. Install `MinLauncher.apk` (allow install from the source app).
   It installs alongside Pixel Launcher/Lawnchair (own applicationId).
2. Set as default home: Settings → Apps → Default apps → Home app →
   Min Launcher. (Or long-press home screen → Home settings.)
3. Import layout: Min settings → Backup and restore →
   "Import Min layout (JSON)" → pick `joao-layout.json`.
   The launcher restarts with the new grid/dock/pages/folders.
   A toast lists any apps not found by package or label.
4. Export anytime: same screen → "Export Min layout (JSON)".
   Send that file back to the agent to edit.

Before each import, the previous layout DB is copied to the app's
files dir as `min-layout-backup-<timestamp>.db`.

## JSON schema v1
See header comment in
`lawnchair/src/app/lawnchair/backup/MinLayoutConfig.kt`.
Resolution order per app: exact package → exact label
(case-insensitive) → label-contains. Unresolved apps are inserted
with their guessed package and reported, never silently dropped.
Grid clamped to 4–8 columns, 4–10 rows. Widgets are not in v1 schema
(add them manually; they survive in Lawnchair's own backup).

## Build
JDK 21, Android SDK platform 37.2 + build-tools 37.0.0.
`./gradlew assembleLawnWithQuickstepGithubDebug`
CI: `.github/workflows/min-launcher.yml` (artifact: MinLauncher-apk).
Debug builds use the standard debug signing key; release signing
needs a keystore secret in the fork's GitHub Actions settings.

## Limits
- Sideload-safe build (MIN-LAUNCHER, 2026-12-16): Play Protect blocked
  install ("dados confidenciais") over sensitive components, so the
  build-type overlay (`min/AndroidManifest.xml`, wired in build.gradle sourceSets; flavour overlay was outranked by lawn flavour,
  `tools:node="remove"`) strips the accessibility service,
  notification listener, device-admin receiver, all-files access and
  contacts/call/media/SMS permissions. Lost: notification dots,
  accessibility gestures (double-tap-to-sleep via a11y, lock/recents
  gestures), device-admin sleep, contact/media search suggestions.
  Layout JSON import via system file picker still works. Upstream
  manifests untouched; remove the overlay lines to restore features
  if distribution ever goes through Play.
- Full Recents/gesture integration needs QuickSwitch + root
  (see PIXEL-FEATURES.md). Without root it is a normal default-home
  launcher and Pixel Launcher keeps Recents.
- Push to jps-yes/lawnchair needs João's GitHub auth (fine-grained
  PAT via secure entry or device login) — never a password in chat.

## Staying mergeable with upstream (priority)
Design rule: Min changes live in NEW files wherever possible; edits to
upstream files are few, small, and tagged `MIN-LAUNCHER` (grep for it).
New files: `MinLayoutConfig.kt`, `backup/ui/MinLayoutPreference.kt`,
`res/values/min_strings.xml`, `.github/workflows/min-*.yml`,
`MIN-LAUNCHER.md`, `PIXEL-FEATURES.md`.
Upstream files touched (conflict hotspots, in order):
1. `build.gradle` — 4 one-line rebrand edits (app name, applicationId,
   APK filename). Conflict only if upstream renames flavours/build types.
2. `lawnchair/.../BackupAndRestorePreference.kt` — 2 lines (import +
   `MinLayoutPreferenceGroup()` call). Conflict only if upstream
   restructures Backup & restore settings.
3. `settings.gradle` — 1 line (`mavenCentral()` in pluginManagement;
   drop it if upstream adds it themselves).
Everything else is upstream code untouched. When adding Min features,
prefer a new file + one tagged call site over editing upstream logic.

### Merge procedure (manual)
```
git remote add upstream https://github.com/LawnchairLauncher/lawnchair.git # once
git fetch upstream 16-dev
git checkout min-launcher
git merge upstream/16-dev   # resolve hotspots above, keep MIN-LAUNCHER lines
git push fork min-launcher  # CI (min-launcher.yml) must pass
```
Automated: `.github/workflows/min-upstream-sync.yml` runs Mondays
06:17 UTC (and manually via workflow_dispatch): if upstream moved it
merges into `sync/upstream-YYYYMMDD` and opens a PR into
`min-launcher`; on conflict it opens an issue instead. Review the PR,
wait for Min Launcher build CI, then merge. Note: scheduled workflows
only run from the repository's DEFAULT branch — if `min-launcher` is
not default, set it as default in GitHub Settings → Branches, or run
the workflow manually. Also GitHub disables schedules in forks until
enabled in the Actions tab.

## Config round-trip
Export writes grid (columns/rows from prefs), dock (ordered), pages
(empty pages preserved), folders with ordered children, and per app
`package` + exact `component` + `label` + cell. Import resolves
component → package → exact label → label-contains. Widgets/shortcuts
are not in schema v1: export counts them in
`_skippedWidgetsOrShortcuts` instead of dropping silently; re-add
widgets manually after import (Lawnchair's own backup preserves them).
`showLabels`/`iconScale` are applied (v2).

## Schema v2: all settings + installed apps
`settings` in the JSON controls every Lawnchair definition, not just
disposition: friendly aliases (homeIconSizeFactor, drawerColumns,
folderColumns/Rows, dockLabels, themedIcons, gestureSwipeUp, ...) plus
raw `settings.datastore` / `settings.sharedPrefs` maps covering all
119 DataStore keys (PreferenceManager2) and 79 SharedPrefs keys
(PreferenceManager) known at fork time. Blocked for safety:
pref_autoLaunchRoot, pref_enableDebugMenu, enable_nightly_auto_updater
and internal migration keys. Unknown/wrong-type keys are reported in
the import toast. Export writes every currently-set known key, so
export -> edit -> import round-trips the full configuration. On
upstream merge, regenerate the registries in MinLayoutConfig.kt from
the two PreferenceManager files if prefs were added.
Backup & restore also has "Export installed apps (JSON)": every
launchable app as label/package/component, for agent categorisation
before writing a layout.

## Stable signing (2026-12-16)
CI builds sign with a stable keystore from Actions secrets
(MIN_KEYSTORE_BASE64 / MIN_KEYSTORE_PASSWORD / MIN_KEY_ALIAS),
restored to gitignored min-launcher.jks + keystore.properties;
upstream build.gradle already prefers that over the debug key.
Signer cert SHA-256:
44:47:8E:0C:26:01:A2:D4:19:ED:91:02:23:07:50:33:C0:28:8F:3C:D0:46:93:8A:12:33:92:25:53:6F:76:67
(CN=Min Launcher, valid to 2056). versionCode = upstream base +
CI run number, monotonic. Builds before this used each runner's
ephemeral Android Debug key, so the first stable-signed build
cannot update over them: uninstall once, install, reimport layout.
After that, updates install in place. Never commit the keystore
or password; losing the key means another uninstall cycle.
