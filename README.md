<p align="center">
  <img src="docs/app-icon.png" width="128" height="128" alt="NexPlayer icon">
</p>

# NexPlayer

A personal VLC-based video player for Android, made for playing movies
and series from an SMB share, a USB drive, or an internet stream link.
Other apps such as Lampa can also choose NexPlayer as their player.

It finds the server on your Wi-Fi, signs in once, remembers the login
encrypted, and plays everything with real VLC codecs — 1080p series,
4K HDR movies — through a clean, Facebook/Messenger-inspired UI with
White, Dark, Dimm and System themes. It copies fast too: 63–66 MB/s stable both ways
on a Wi-Fi 5 link, with transfers that keep going in the background
even with the screen off.

Package: `neel.nex.player` · Current version: **8.2.30** (Jan 2027,
versionCode 230) · Latest release: [v8.2.23](https://github.com/OverhaulxNeel/NexPlayer/releases/tag/v8.2.23).

The Google TV version lives in the separate [NexPlayerTV](https://github.com/OverhaulxNeel/NexPlayerTV) repo.

[Join Our Community](https://t.me/NexPlayer_App)

## Introducing the Live Sleep Timer

![NexRemote live sleep timer widgets](docs/assets/nexremote-sleep-timer-widgets-horizontal.gif)

Set a sleep timer in NexRemote and watch it count down
live on your home screen. The timer pill appears smoothly
on the widget in a colour matched to its design, counts
down in real time, and fades away when the TV turns off.
All eight frosted widget designs — Warm Arcs, Warm Dots,
Warm Blob, Coral, Sage, Ocean, Lavender and Charcoal —
share the same design language: soft frosted surfaces,
rounded forms, calm matched accents, and small live
details that stay quiet until they matter.

![NexRemote widgets](docs/assets/nexremote-widget-banner-horizontal.png)

## What's new in 8.2.30

- **USB OTG detection**: a mounted drive is trusted from
  Android's storage list even when scoped storage blocks
  checking the root folder, detection runs as soon as Home
  opens, and a USB device Android has not mounted yet is
  shown honestly instead of "not connected".

## What's new in 8.2.29

- **Power wake reverted to the working send**: explicit
  Power on a live session sends `KEY_POWER` immediately
  with wake stimulus in parallel; a second click while
  waking re-kicks the same wake instead of flipping it
  off. Wake-on-LAN MAC is manual entry again.

## What's new in 8.2.28

- **Power first click, MAC detection and reconnect**:
  Power uses target-state intent (proven-on instant off;
  known-off/unknown wakes once, never blind double or
  stale relock), Wake-on-LAN MAC detection also tries
  the TV's HTTPS Cast setup endpoint and fills itself,
  and returning to the Remote revalidates a suspect
  session quietly without waking the TV.

## What's new in 8.2.27

- **Power instant like every other Remote button** on a
  live session (unknown/known-off included, wake stimulus
  in parallel, fresh verification); **Wake-on-LAN page**
  re-reads and shows detecting/found/couldn't-detect while
  the MAC auto-fills with no user task.

## What's new in 8.2.26

- **Wake-on-LAN MAC learned automatically** and filled in with
  no user task; **screen-off Remote/notification control** back
  to the old fresh-connect press path inside Instant Media
  Control (ping-fresh session kept, suspect/screen-off press
  queues, wakes, reconnects and replays on ready; Power
  verified on fresh report, never blind double).

- **Module Library**: Modules now has Installed and Library
  tabs. Browse the official modules, search, install and
  update them in the app — the list syncs from the official
  module repo, so new modules appear without an app update.
  Installs still show the usual consent screen first.
- **TV sleep timer** in NexRemote: slide to 1–480 minutes
  and the TV turns off when the time is up, only if it is
  still on and reachable then — even with the phone locked.
  The live countdown shows on the pad and on the widget.
- Fixed: Remote keyboard Space registers, stale
  previous-app text cleared, cursor/delete edits safe
  (no DPAD walks / excess DEL); suggestion/autocorrect
  replacements full-resync the TV text exactly (no
  extra undeletable letters). Sleep widget pill is
  back to its original live Chronometer countdown,
  fading at 00:00 on the home screen. Pairing/key handling taken fresh from Pocket Remote (MIT), with a fresh "NexPlayer <device> <random code>" identity every attempt.
  Notification and lock-screen controls stay fast
  and instant; a screen-off TV wakes and answers the first
  press, with no second tap and no instant re-lock. Merely
  opening the Remote no longer turns the TV on by itself,
  and the widget no longer shows "Problem loading widget"
  on Android 11 and lower. The Remote notification now
  stays present on Android 12 and newer too while armed,
  shows again on Android 13 and newer, and its taps
  answer faster; keyboard Space inserts a real space
  in TV search fields.
- **Instant Media Control** (Settings, off by default):
  open the remote to arm it, then lock-screen Power /
  Play-Pause / Mute work instantly even minimised.
  Back or sliding the notification away stops it.
  Fast and double taps each register exactly once.
  Compact buttons are spread full-width with wide gaps,
  and it stays on for hours until you stop it — if
  Android kills it, it revives itself. Opening the
  remote from the widget keeps NexPlayer in Recents
  like the app icon, so minimising it and opening
  other apps no longer kills it, and tapping the
  widget reopens the loaded remote instantly with no
  redirect page.
- The paired-TV list row opens the remote; there is
  no separate list Power button.
- Removing a USB/OTG drive no longer risks crashing the
  app, even during a mode switch or mid-playback; your
  position is saved with a clear error instead.
- Existing modules keep working; no module update needed.
  See `CHANGELOG.md`.

## What's new in 8.0.5

- **Nine languages**: English, Русский, Bahasa Indonesia,
  বাংলা, हिन्दी, Español, Português (Brasil), Türkçe and
  العربية, with a language switcher in Settings (System
  default follows your phone). New 8.0.4 features are
  translated too.
- Russian localization and the language switcher by
  **[NotDev (EikeiDev)](https://github.com/EikeiDev)** —
  full credit for the Russian translation, including its
  natural-phrasing polish.
- Indonesian, Bangla, Hindi, Spanish, Portuguese (Brasil),
  Turkish and Arabic localizations by Ricca.
- Existing modules keep working; no module update needed.
  See `CHANGELOG.md`.

## What's new in 8.0.4

- **Network Stream** on Home: paste any internet stream link
  and play it, like in VLC or Next Player.
- **Lampa support**: Lampa and similar apps now list
  NexPlayer in their player selection, and the stream
  plays here with its title and position.
- Optional "Remember last stream link" setting, off by
  default. The link is never auto-pasted from clipboard.
- USB OTG moved to a big Streams card showing drive size,
  free space and a live filled bar. Home cards show live info.
- Cast control is fullscreen; a "Keep Screen Lit" toggle
  stops it going black. Player top icons are bigger and
  match the bottom icons.
- Fixed: inserting or removing a USB drive could crash
  the app; Cast bars could show until a tap.
- Existing modules keep working; no module update needed.
  See `CHANGELOG.md`.

## What's new in 7.9.5

- NexRemote home-screen widgets in eight frosted designs:
  Warm Arcs, Warm Dots, Warm Blob, Coral, Sage, Ocean,
  Lavender and Charcoal, shown exactly in the widget picker.
- One saved TV per widget, chosen when adding it; tapping
  opens NexRemote for that TV directly. Works in Regular
  mode and Remote Mode, on Android 11 and below as well as
  Android 12 and above, at one fixed compact size.
- Existing modules keep working; no module update needed.
  See `CHANGELOG.md`.

## What's new in 7.8.12

- Privacy module: Kids, Guest or your own profiles, locked
  with a PIN. Backup module: everything in one file, with an
  optional password. Watch Stats module: hours watched, top
  shows and streaks, all kept on the phone.
- Remote Mode: a remote-only layout with its own coral icon
  and the name NexRemote; paired TVs carry over both ways.
- NexRemote notification with Power, Play/Pause and Mute that
  works in any TV app, a NexRemote icon on every regular-mode
  page, pairing for more than one phone per TV, and a Power
  button on each paired-TV row.
- Any NexRemote press wakes the TV, reconnects and does what
  you pressed, first try. The Apps panel is flat and
  seamless edge-to-edge, with no flicker.
- On Android 11 and below, the NexRemote notification stays
  visible in the shade and on the lock screen, silently.
- NexRemote notification keys register faster and reliably
  from outside the app and the lock screen, no missed taps.
- NexRemote keyboard typing fixed for Crunchyroll, YouTube and
  similar apps: no multiplied letters, and cursor and
  backspace work where you put them.
- Existing modules keep working; no module update needed.
  See `CHANGELOG.md`.

## What's new in 7.5.3

- TV Remote keeps working through brief disconnects: presses
  made while the TV is waking or reconnecting are queued and
  replayed in order, the session stays alive for a short
  grace window after leaving the pad, and a Quick Settings
  tile opens the remote. Pairing is more robust.
- Cast fixes: waking, loading and error reporting are more
  reliable, with clearer thick Cast icons.
- USB/OTG drives are detected generically across devices,
  with an honest access prompt when Android blocks reading.
- Local Network no longer takes a bottom-bar cell; it opens
  from Home. Bug fixes since 7.5.0. See `CHANGELOG.md`.

## What's new in 7.5.0

- TV Remote with Apps panel, full VAPT hardening round,
  audit fixes and cleanup. See `CHANGELOG.md`.

## What's new in 7.0.2

- Stale discovered SMB servers are pruned by a completed scan;
  long-press an unsaved discovered server to Remove it. Saved
  servers always stay.

## What's new in 7.0.1

- Security fixes: DLNA sub-entries stay LAN-only (never `.apk`),
  module packages are size-capped while unpacking, and modules
  only receive the saved SMB login on the home network.
- Network identity is no longer learned from unverified or
  automatic login saves.
- The legacy password-in-URI playback retry only runs before
  playback starts, in both the video and audio players.
- Launcher icon heals after updates, even if an old alias is gone.
- First play after an update no longer waits on the font cache.
- All 10 official modules compatible, no `.nx` rebuild needed.

7.0.0 brought libVLC 3.7.8, live SMB signing switches, and
Settings > Icons (Stock, Simple Light/Dark, Aurora Light/Dark).

Full history: [CHANGELOG.md](CHANGELOG.md).

## Design language

NexPlayer is built around a calm, commercial design
language: soft frosted surfaces, generous rounded corners,
clean hairline rims, and matched accent colours that blend
with each theme and widget design instead of shouting.
Motion is smooth and purposeful — live details such as the
sleep-timer pill appear, count down and fade in place,
never jumping or flashing. Every page follows the active
White, Dark, Dimm or System theme, in nine languages.

## Features

- **SMB, the VLC way** — LAN discovery, share/folder browsing with libVLC,
  the native VLC login dialog, logins sealed with a Keystore AES-256-GCM
  key and stored as JSON, SMB2/3 by default (up to 3.1.1) with a *Prefer
  SMB 1* toggle for old servers.
- **Smart resume** — resumes at the exact second you stopped (unless in
  the last 3 minutes), opens a folder on the next unwatched episode.
  History is capped at 1,000 entries and backed up, so one corrupt history
  can't wipe every resume position.
- **Audio & subtitle memory** — your audio and subtitle picks are
  remembered per file, by track name, so a manual pick (or "Disable
  track") survives reopening. Capped at 1,000 entries, backed up like
  History. Audio picks also carry forward across the whole folder, so
  the next episode plays the same audio without picking again.
- **Resolution badges** — 4K / 1440p / 1080p / 720p / SD by the shorter side,
  from parsed video-track metadata.
- **Copy & delete** — delete files and folders, copy between Internal, SMB
  and OTG in every direction, multi-select with Select all. Copies run on
  the SMBJ engine (16 workers, signing off): 63–66 MB/s stable both ways,
  with jcifs fallback.
- **Background transfers** — a copy keeps going with the screen off or the
  app minimised. Its notification shows the file name, a progress bar, and
  `done of total` in human-sized units, with a Cancel action.
- **All Videos, indexed** — from the MediaStore catalogue, so videos in
  deeper folders show up.
- **VLC-faithful player** — landscape-first, two-column Audio/Subtitles
  panel, aspect, speed, jump to time, sleep timer, lock, repeat, video
  info, double-tap ±10s seek.
- **Audio player** — album art, real quality badges, sleep timer with
  custom minutes, Stop in player and notification; keeps playing with
  the screen off.
- **Favorites** — star any folder to pin it on Home, in the order you
  pinned them.
- **Full Settings** — hardware acceleration (Full by default), audio output,
  preferred audio/subtitle languages, network caching, subtitle size/bold,
  custom libVLC options, dark theme — plus verbose logs, history on/off,
  and show videos in `.nomedia` folders.
- **Seamless UI** — one merged surface in light and dark mode, matching
  status and navigation bars, with a subtle precalculated frosted header.
- **NexRemote** — optional TV remote (off by default): pair an Android TV,
  swipe/D-pad control, live typing, volume/power, Wake-on-LAN and
  an Apps panel. Presses made while the TV wakes or reconnects
  are queued and replayed in order, the session survives a short
  grace window after leaving the pad, and a Quick Settings tile
  opens it. Device addresses are never shown.
- **Network Stream & Lampa** — paste an internet stream link on
  Home and play it; Lampa and similar apps can pick NexPlayer
  as their external player and the stream plays here.
- **Cast** — play to a TV with the Cast module; thick, clear
  Cast icons on every surface.
- **USB/OTG** — removable drives are detected generically across
  devices and Android versions, with a clear access prompt when
  Android blocks reading a drive. The Streams card shows drive
  size, free space and a live filled bar.

SMB thumbnails are badges-only: VLC's proper thumbnail API is VLC 4-only
and this engine is VLC 3.0.22.

## Tech

**SMB signing** — each SMB packet can carry a signature proving it
was not altered in transit. Signing costs speed, so three modes:
*Sign On* signs everything, safest and slowest. *Sign Off* signs
nothing, fastest. *Smart Sign* (default) signs browsing, login and
playback, and leaves bulk copy unsigned for full speed.

- Engine: prebuilt libVLC **3.7.8** (`org.videolan.android:libvlc-all:3.7.8`).
- SMB discovery: JCIFS-ng 2.1.10; browsing is libVLC; copy engine is SMBJ 0.14.0 with jcifs fallback.
- Saved logins: SecretStore (Keystore AES-256-GCM), JSON entries.
- Java · AGP 8.13.0 · compileSdk 36 / targetSdk 34 · minSdk 24.

## Build

Requirements: JDK 17, Android SDK with platform 34 + build-tools 34.0.0,
Gradle 8.14.1.

```bash
./restore-assets.sh   # decodes the binary assets (launcher icons, wrapper jar)
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

`local.properties` (with `sdk.dir`) is not in the repo — create it or set
`ANDROID_HOME`.

Binary files (launcher PNGs, Gradle wrapper jar) are stored base64-encoded
under `binary-assets/` — the GitHub API only carries text — and
`restore-assets.sh` decodes them back.

## Source tree

```text
NexPlayer/
├── app/                        # Android app module
│   ├── build.gradle            # app build config (version, signing, shrinking)
│   ├── proguard-rules.pro      # R8 keep rules
│   ├── proguard-release.pro    # release-only R8 rules
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/           # app source (package neel.nex.player;
│       │   │                   #   Remote*, Cast*, player/browser chunks)
│       │   └── res/            # layouts, drawables (incl. drawable-nodpi
│       │                       #   Cast icons), values, themes
│       ├── test/               # unit tests
│       └── vapt/               # security regression tests
├── modules-src/                # .nx module sources
│   ├── abrepeat/  backup/  cast/  dlna/  hookprobe/  mediainfo/
│   ├── nexplayertheme/  playercontrols/  privacy/  skipintro/
│   └── subtitles/  updates/  vault/  watchstats/
├── tools/                      # module pack/sign scripts (pack-*-nx.sh, nx-sign-v2.sh)
├── docs/                       # spec, design, module themes, remote protocol, VAPT
├── binary-assets/              # base64-encoded binaries (icons, wrapper jar, artwork)
├── restore-assets.sh           # decodes binary-assets/ back into place
├── build.gradle                # root build config
├── settings.gradle             # Gradle project settings
├── gradle.properties           # Gradle/AndroidX properties
├── gradle/                     # Gradle wrapper
├── gradlew / gradlew.bat       # Gradle wrapper launchers
├── MODULE_BOUNDARY.md          # host/module boundary rules
├── CHANGELOG.md                # release history
├── LICENSE                     # GPLv2
└── README.md                   # this file
```

## Credits

NexPlayer stands on other people's open-source work. Thank you:

- **[Anil Beesetti](https://github.com/anilbeesetti)** — author of
  [Next Player](https://github.com/anilbeesetti/nextplayer).
  NexPlayer's external stream handling (how other apps such as
  Lampa hand a stream link, title, position, headers, playlist
  and subtitles to the player) is adapted from Next Player,
  GPL-3.0.
- **[xway98 (Shivu)](https://github.com/xway98)** — author of
  [Pocket Remote / Ad-free-TV-remote](https://github.com/xway98/Ad-free-TV-remote).
  The NexRemote TV remote protocol is adapted from it,
  MIT License.
- **[Chitrarthrai](https://github.com/chitrarthrai)** — collaborator since
  Dec 2026. Implemented VideoIndex, SecretStore, NexLog, the added
  settings, the VAPT security audit and hardening, the security review (`docs/SECURITY_REVIEW_3.4.md`) and its
  fixes (copy path-traversal checks, no plain-text SMB passwords, hashed
  password fingerprint, `vlc.log` cleanup, private APK staging, no symlink
  following), the JSON saved-server store + migration, and the 4.1
  interface: Home, bottom navigation, folder screens with item menu,
  sorting and filters, copy progress sheet, player and audio player
  redesign, White/Dark/Dimm/System themes. Later work includes
  Profiles with the Privacy module, the Backup and Watch Stats
  modules, and more VAPT hardening. Later fixes and polish build
  on that base.
- **[NotDev (EikeiDev)](https://github.com/EikeiDev)** — Russian
  localization and the in-app language switcher.
- **Ricca** — Indonesian (Bahasa Indonesia), Bangla
  (বাংলা), Hindi (हिन्दी), Spanish (Español), Portuguese
  (Brasil), Turkish (Türkçe) and Arabic (العربية)
  localizations, natural UI phrasing across the whole
  interface.
- **[VideoLAN](https://github.com/videolan)** — libVLC 3.7.8 and the
  [VLC for Android](https://github.com/videolan/vlc-android)
  open-source project are the playback engine, LGPL 2.1 or later.
  NexPlayer itself is GPLv2.

Other libraries: [jcifs-ng](https://github.com/Agno3/jcifs-ng)
(LGPL 2.1), [SMBJ](https://github.com/hierynomus/smbj) by
[hierynomus](https://github.com/hierynomus) (Apache License 2.0),
AndroidX including Biometric (Apache License 2.0), Bouncy Castle
(Bouncy Castle Licence, MIT-style), Roboto (Apache License 2.0).

Official modules (13): Private Vault, NexPlayer Theme,
Player Controls, Subtitles, Updates, Skip Intro, A-B
Repeat, Media Info, DLNA, Cast, Watch Stats, Privacy and
Backup — signed `.nx` packages, attached to each release.

Crunchyroll, YouTube, Lampa and Chromecast names and icons belong
to their owners; NexPlayer is not affiliated with them.

## License

GPLv2 — see `LICENSE`.
