# Privacy and Backup modules (NexPlayer 7.6, minHost 140)

Both modules are only screens. The host does the work, so a missing or
broken module can neither open the lock nor leak a login. Both sets of
host calls need the permission **and** the official module signature.

## Privacy (`profile-lock`)

- A profile is a name, folder rules (only these folders, or everything
  except these) and one network switch. Kids and Guest are presets.
- `ProfileRules` (pure) decides what is allowed. Anything it can't read
  is refused: relative paths, `..`, content URIs, damaged rules. Path
  aliases (`/sdcard`, letter case, `file://`) count as the same folder.
- `ProfileLock` holds the state in `nexplayer_profiles`; a running
  profile survives a restart. Starting one stops playback and casting
  first, so the owner's position is still saved.
- While one runs: `ThemedActivity` closes every screen except Home, the
  browser and the audio player; listings, All videos, counts and
  favorites are filtered after the modules ran; no item menu, selection,
  pinning, sign-in or folder picker; Open with and `.nx` installs are
  refused; history and track choices are neither shown nor recorded;
  modules that only observe playback hear nothing.
- PIN: 4-12 digits, typed in host dialogs only, PBKDF2-SHA256 with 60,000
  rounds. After 5 wrong tries: 30 s, 1, 5, 15, then 30 min, counted with
  time since boot. Fingerprint is optional and off by default.
- Limits, said on the screen: other apps still see the files, and a
  forgotten PIN means clearing NexPlayer's data, Vault included. Someone
  with the unlocked phone can do that in Android's settings too.

## Backup (`app-backup`)

- File `.nxbackup`: `NXBK`, version 1, plain or locked, then gzipped JSON.
  Locked: AES-256-GCM, key from PBKDF2-SHA256 (150,000 rounds), header
  authenticated.
- Server logins go in only with a password of 8 characters or more.
- Never in a backup: videos, Vault files, modules, module themes, the app
  icon, the profile PIN, custom libVLC options, module logins and keys.
- `settings.defaults` lists the settings still at their default, so
  restoring resets them; ones a backup doesn't mention stay as they are.
- Restore adds and updates, never deletes. The newer history entry wins;
  logins and profiles are added only where there is none. Restored logins
  aren't sent automatically until the user signs in on that network.
- The file isn't trusted: a fixed list of settings with allowed values,
  known fields only, and limits on file size, unpacked size and rounds.
- `ModuleData` in the module covers Watch Stats, Skip Intro, the subtitle
  language and the feature switches. Restoring twice counts nothing twice.

Changing these formats: add fields, keep version 1 readable. The Watch
Stats day format is known to `ModuleData.joinDay` as well.
