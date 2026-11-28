# droidtop-plugin-retroarch — design and source citations

This plugin integrates an installed RetroArch into droidtop (SPEC.md
§12a) as a `native_bundle` plugin. Every claim below is checked against
RetroArch's own source (github.com/libretro/RetroArch) or its own build
files, not guessed and not taken from third-party wikis. Commit hashes
are the ones actually fetched during this research
(`e84ba6b2f97ef94a86d510f0549227e9a624ea96` unless noted, `master` at
research time, 2026-09-27).

## 1. Package identities

RetroArch's Android Gradle module (`pkg/android/phoenix/build.gradle`)
declares `namespace "com.retroarch"` and three real product flavors in
the `variant` dimension:

- `normal` — application id **`com.retroarch`**, no suffix. This is both
  the buildbot's un-suffixed universal build (prefers 64-bit, falls back
  to 32-bit) and, separately, `playStoreNormal` (same id, Play Store
  channel, cores delivered by Play Feature Delivery — see §4).
- `aarch64` — `applicationIdSuffix '.aarch64'` → **`com.retroarch.aarch64`**,
  arm64-v8a + x86_64 only (`ndk { abiFilters 'arm64-v8a', 'x86_64' }`).
- `ra32` — `applicationIdSuffix '.ra32'` → **`com.retroarch.ra32`**,
  armeabi-v7a + x86 only.

The plugin's `app_status` capability checks all three ids in that order
(first installed wins) via `PluginContext.isAppInstalled`.

buildbot.libretro.com mirrors this: `nightly/android/` (and each
`stable/<version>/android/`) offers `RetroArch.apk` (`normal`),
`RetroArch_aarch64.apk`, `RetroArch_ra32.apk`, all dated
`YYYY-MM-DD-RetroArch[_ABI].apk`.

## 2. Intent launch surface (`RetroActivityFuture`)

RetroArch's own launcher activity
(`pkg/android/phoenix/src/com/retroarch/browser/retroactivity/RetroActivityFuture.java`,
extending `RetroActivityCamera` → `RetroActivityCommon` → the NDK
`NativeActivity`) and its native counterpart
(`frontend/drivers/platform_unix.c`, `frontend_unix_get_env`) read these
`Intent` extras (all `String`, confirmed by `getStringExtra` call sites):

| Extra | Read by | Effect |
|---|---|---|
| `ROM` | `platform_unix.c:2586` | content path to auto-start (`args->content_path`) |
| `LIBRETRO` | `platform_unix.c:2566` | path to the core `.so` to load (`args->libretro_path`) |
| `CONFIGFILE` | `platform_unix.c:2518` | path to `retroarch.cfg` to use |
| `IME` | `platform_unix.c:2536` | current IME package, restored on exit |
| `DATADIR` | `platform_unix.c:2720` | app-private data dir (`app_dir`, drives §3's app-private paths) |
| `APK` | `platform_unix.c:2653` | path to the installed APK, used as the bundled-assets source |
| `EXTERNAL` | `platform_unix.c:2699` | app-external files dir (`internal_storage_app_path`) |
| `SDCARD` | `platform_unix.c:2610` | shared-storage root (`internal_storage_path`) |
| `AUDIO_RATE` / `AUDIO_FRAMES` | `platform_unix.c:2633,2679` | device-optimal audio defaults |
| `VERSIONCODE` | `platform_unix.c` (bundle-asset section) | gates first-run asset extraction |
| `QUITFOCUS` | `RetroActivityFuture.java` `onCreate` (`getIntent().hasExtra("QUITFOCUS")`) | exit RetroArch when it loses focus |
| `REFRESH` | `RetroActivityFuture.java` `onResume` | preferred display refresh rate |

Every one of these is optional: `platform_unix.c`'s own comment block
(line ~950, "Derivation of launch parameters from the application
context") says a launch with no extras derives the same values by
calling back into the `Activity`/`ApplicationInfo`/`Environment` APIs
directly ("Extras always win; these run only for values still unset
after the intent has been read"). So a plain `launchApp()` and a launch
with `LIBRETRO`/`ROM`/`CONFIGFILE` set both work; the extras are how an
external caller aims a specific core/content/config at a launch that
would otherwise fall back to RetroArch's own last-used state.

`onNewIntent` (`RetroActivityFuture.java`) detects a *different*
`ROM`/`LIBRETRO` pair on an already-running instance, restarts with
`FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK`, and calls
`System.exit(0)` on the old instance — so re-launching with a new core
selection is a normal, supported path, not something that needs the
running instance killed first.

**droidtop's plugin API gap found and closed (local, unpushed — see
§7):** `PluginContext.launchApp(packageName)` (`plugin-host/src/main/kotlin/dev/droidtop/pluginhost/PluginApi.kt`)
only calls `PackageManager.getLaunchIntentForPackage` and starts it with
no way to add extras (`PluginRuntimeService.kt` `launchApp` impl). None
of the extras above can be attached through the existing API. Since
`launchApp`'s own doc comment explains this was deliberate ("without the
plugin holding a Context of its own"), this needed a real, generic
addition rather than a plugin-side workaround.

**Merged 2026-09-27** into `mytop-project/droidtop` main, commit `87fccc4c` (rebased forward to `87fccc4c` after that repo's own history rewrite). `RetroArchPlugin.launchWithExtras` calls `PluginContext.launchAppWithExtras` directly now; the earlier reflection bridge (used while the commit was prepared but unmerged, so this repo's own CI -- which always compiles against droidtop's real, current `:plugin-host` -- stayed green) is gone.

## 3. Where RetroArch's files actually live

Both from `frontend/drivers/platform_unix.c`'s own default-path
derivation (same paths the Java launcher's absent-extras case falls
back to), lines ~2784–2884:

**App-private (`app_dir` = `DATADIR` extra, defaults to
`getApplicationInfo().dataDir`; not writable by another app's UID
without root):**

- `cores` — `DEFAULT_DIR_CORE` (`fill_pathname_join(..., app_dir, "cores", ...)`, `platform_unix.c:2805`)
- `info` — `DEFAULT_DIR_CORE_INFO`, the core `.info` metadata files
- `assets`, `shaders`, `overlays`, `overlays/keyboards`, `autoconfig`,
  `filters/audio`, `filters/video`
- `database/rdb` — `DEFAULT_DIR_DATABASE`

**Shared/external storage (`parent_path`: classic devices get
`SDCARD-extra-root/RetroArch`, i.e. `/storage/emulated/0/RetroArch`;
scoped-storage devices without All Files Access instead get the app's
own `getExternalMediaDirs()[0]`, i.e. under
`/storage/emulated/0/Android/media/<package>/`; both writable by any app
holding the matching storage permission, no root needed):**

- `saves`, `states`, `system` (BIOS/firmware), `screenshots`,
  `downloads` (`DEFAULT_DIR_CORE_ASSETS` — the Online Updater's misc
  content-database/overlay/thumbnail-pack downloads land here), `logs`,
  `config` (+ nested `config/remaps`), `thumbnails`, `playlists`,
  **`cheats`**, `temp`.

This directly contradicts the "assets/database/core-info live in shared
storage" framing in this plugin's own brief: they don't — only
**cheats**, saves/states, system/BIOS, and the Online Updater's misc
downloads folder do. Cores, core-info files and the RDB game database
are app-private, full stop, on every buildbot/F-Droid/sideloaded build.
This plugin's feature set (§5) follows the real split, not the assumed
one.

## 4. Play Store build: cores are Play Feature Delivery, not files

`pkg/android/play-core-impl/com/retroarch/playcore/PlayCoreManager.java`
downloads/deletes cores through Google's
`SplitInstallManager`/`SplitInstallRequest` (Play Feature Delivery) —
`manager.startInstall(...)`/`manager.deferredUninstall(...)`, called
only from inside RetroArch's own process against its own installed
modules. There is no public Android API, intent, or binder surface for
another app to drive this on someone else's behalf; Play delivers each
requested "module" (one per core) as an on-demand APK split tied to
RetroArch's own package. **On a Play Store install, no other app —
droidtop's plugin included — can install or list cores.** The plugin's
core listing/update-check features therefore only apply to a
buildbot/F-Droid/sideloaded RetroArch (the `aarch64`/`ra32`/`normal`
buildbot ids), and the plugin's `app_status` reports which kind is
installed so the UI can say why core management is unavailable on a
Play Store copy.

## 5. RetroArch's own network command interface

`command.c` implements a plaintext UDP command socket
(`command_network_new`, bound with `recvfrom`/`sendto`,
`DEFAULT_NETWORK_CMD_PORT` = **55355**, `command.h:38` /
`config.def.h:1703`), gated by the `network_cmd_enable` setting (off by
default; the user must enable "Network Commands" in RetroArch's own
Network settings and the plugin's own settings row says so explicitly).
Once enabled, the commands relevant here (all confirmed in `command.c`
by their handler function and doc comment):

- **`LOAD_CORE <core path>`** (`command_load_core`) — loads a core
  already present on disk, "mirrors selecting a core in the menu's core
  list". This is the mechanism the plugin uses to make droidtop's chosen
  default core the one RetroArch actually loads next, *without* needing
  to relaunch the activity, when RetroArch is already running.
- **`LOAD_CONTENT <core path>|<content path>`** (`command_load_content`)
  — the network-command equivalent of the `ROM`+`LIBRETRO` intent extras
  for an already-running instance.
- `START_CORE`, `UNLOAD_CORE`, `CLOSE_CONTENT`, plus save/load-state and
  other runtime controls — not this plugin's concern.

**Grepped and confirmed absent:** no `UPDATE_CORE`, no
`CORE_UPDATER`/`ONLINE_UPDATER` command exists anywhere in `command.c`.
The network command interface can select and load a core that is
*already installed*; it cannot trigger a core download, and it cannot
drive the cheats/assets/database updater either. Those still need
either root/Shizuku (write straight into the app-private dirs in §3), or
the user opening RetroArch's own Main Menu → Online Updater by hand —
there is no third path. This plugin is honest about that split in both
its UI copy and this document, per the owner's "accuracy over deference"
standard: it does not pretend a network command exists that doesn't.

The socket is plain UDP with no auth beyond "whoever can reach
`127.0.0.1:55355`" (`command.c`'s own comment at line ~282: "Anyone on
that network can then send LOAD_CORE or ..."), so the plugin only ever
talks to `localhost`, matching RetroArch's own security assumption.

**Not used since 1.3.0.** The plugin runs contained in droidtop (an isolated
process with no sockets; droidtop's docs/plugin-api.md 5.3), and droidtop
offers plugins no UDP, so the `load_core` app_status action that sent
`LOAD_CORE` here is gone. Nothing in droidtop offered it to the person (the
plugin's status never listed it). The facts above stay as the record of
what RetroArch offers.

**In-game commands since 1.4.0, sent by droidtop.** droidtop's
`retroarch.send_command` (droidtop docs/plugin-api.md 3 B8) sends one of
RetroArch's own hotkey command names (command.h `map[]`: `SAVE_STATE`,
`LOAD_STATE`, `STATE_SLOT_PLUS`, `STATE_SLOT_MINUS`, `FAST_FORWARD`,
`SHADER_TOGGLE`, `SHADER_NEXT`, `SHADER_PREV`, `FPS_TOGGLE` here) to
`127.0.0.1:55355` for the plugin, then `GET_STATUS` (command.c
`command_get_status`: `GET_STATUS PLAYING <system>,<content>`, or
`CONTENTLESS`), so a row can say whether RetroArch answered. RetroArch
has no command that reports the state slot (`command_get_config_param`
knows `video_fullscreen`, the directories, `netplay_nickname`,
`active_replay`, `menu_active` and `cheevos_enable`, not `state_slot`), so
the plugin counts the slot from the changes it made, from RetroArch's
default of 0 for each new content. The rows show only while RetroArch runs
the game (`gamePackages`) and answers.

## 6. Core setup

RetroArch downloads and installs its own cores through Online Updater > Core Downloader.
The plugin lists configured cores and opens RetroArch for setup.

## 8. Licence

This plugin is original Kotlin against droidtop's own `plugin-host` API; it contains **no RetroArch
source**, links against no RetroArch code, and downloads only RetroArch's own published binary
artifacts (cores, cheats/database/info archives) at runtime, the same way RetroArch's own Online
Updater does; it does not redistribute them. RetroArch is GPL-3.0 (`github.com/libretro/RetroArch`).
Owner rule (2026-10-14): our own code is GPL-3.0, and any codebase that can be GPL-3.0 must be.
Nothing here forbids it, so this repository is **GPL-3.0** (it was MIT before that rule).
