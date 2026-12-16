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
- Full Recents/gesture integration needs QuickSwitch + root
  (see PIXEL-FEATURES.md). Without root it is a normal default-home
  launcher and Pixel Launcher keeps Recents.
- Push to jps-yes/lawnchair needs João's GitHub auth (fine-grained
  PAT via secure entry or device login) — never a password in chat.
