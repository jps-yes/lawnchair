# Pixel features matrix — Min Launcher

Base: Lawnchair 16-dev (Launcher3 from Android 16, compileSdk 37.2,
targetSdk 37, minSdk 26), forked at github.com/jps-yes/lawnchair.
Min Launcher is a minimal rebrand + JSON layout config on top; all
launcher behaviour is Lawnchair/Launcher3 (Apache-2.0). No proprietary
decompiled Google code is copied into this fork; reverse-engineered
projects below were used as behavioural reference only.

| Feature | Pixel Launcher | In this build | Needs root/QuickSwitch | Notes |
|---|---|---|---|---|
| At a Glance / Smartspace | Yes | Yes | No | Lawnchair At a Glance + Smartspacer integration |
| Material You / M3 Expressive theming | Yes | Yes | No | Wallpaper/system colours |
| Themed icons, icon packs | Themed only | Yes, more | No | Icon packs + custom icons beyond Pixel |
| Dense grid (cols/rows) | Limited | Yes | No | Configurable; JSON import clamps 4–8 cols, 4–10 rows |
| Folders, dock, drawer search | Yes | Yes | No | Global search apps/contacts/web |
| Widgets | Yes | Yes | No | Standard AppWidget host |
| App shortcuts (long-press) | Yes | Yes | No | Launcher3 shortcuts |
| Notification dots | Yes | Yes | No | Needs notification-access permission |
| Google Discover feed (swipe left) | Yes | Via feed bridge | No | Depends on Google app/bridge availability |
| Recents / gesture-nav integration (Quickstep) | Native, privileged | Partial | **Yes, for full Recents** | As a normal default-home app, gestures work but Recents overview stays Pixel Launcher's unless QuickSwitch (root, Magisk) replaces the recents provider. Android 15–16 supported by upstream QuickSwitch |
| Predictive app suggestions | Yes (on-device ML) | Partial | No | Launcher3 prediction surfaces; ranking quality differs from Pixel's proprietary model |
| AI app grouping / category synthesis (beta teardowns) | In development | No | — | Not in AOSP; our JSON config + folders cover organisation deterministically |
| Double-tap to sleep | Pixel/Android 17 native | Gesture setting | No | Lawnchair gestures |
| Work profile | Yes | Yes | No | Launcher3 user/profile support |

## Reverse-engineered references evaluated (reference only)
- Lawnchair itself: historically ported Pixel Launcher features onto
  AOSP Launcher3; current 16-dev is the maintained, buildable base.
- amirzaidi/Launcher3 "Rootless Pixel Launcher": decompiled Pixel code
  into Launcher3, Pixel-2 era — too old as a base.
- RPDev Launcher: Android 16 NexusLauncherRelease decompiled parity
  analysis (JADX) — useful feature checklist, not adopted as base.
- PixelLauncherEvolved / PE-Revived: Android 17 hooks / Magisk module
  patching the real Pixel Launcher — requires root, not a standalone
  launcher; not adopted.
- fugueti/launcher: Lawnchair 16 fork with gestures, Google feed,
  Nova import. Evaluated; plain Lawnchair + our JSON config keeps the
  diff smaller and upstream merges easier. Revisit if gesture/feed
  gaps matter in daily use.

## Update path
- `upstream` = LawnchairLauncher/lawnchair, `fork` = jps-yes/lawnchair.
- Our changes live on branch `min-launcher` (based on 16-dev).
- Merge upstream periodically: `git fetch upstream && git merge upstream/16-dev`
  on `min-launcher`, resolve conflicts (expected files:
  BackupAndRestorePreference.kt, strings.xml, build.gradle rebrand).
- CI: `.github/workflows/min-launcher.yml` builds
  `assembleLawnWithQuickstepGithubDebug` on push to `min-launcher`/`16-dev`
  and uploads the APK artifact. This is the reliable build path;
  local VM builds are RAM-constrained.
