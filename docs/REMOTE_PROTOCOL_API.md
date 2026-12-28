# TV Remote protocol API (package `neel.nex.player`)

Android TV Remote v2 protocol chunks. This is the corrected API
for the integrated local chunks — it supersedes the delivery
zip's `API.md` (whose names `saveTv/savedHost/savedName/
savedPin/clearTv`, `onTv/onLost/onError`, `isPrivateLanHost`,
`pairingDigest` and void `volumeUp()` etc. do **not** exist
here; the saved-TV list is `RemoteStoreChunk`, owned by the UI
half).

Credit: protocol logic adapted from Pocket Remote
(Ad-free-TV-remote) by Shivu,
https://github.com/xway98/Ad-free-TV-remote, upstream commit
`64c004ecfeca86fabc8f06015a94417c446a5ab7`, MIT License (full
text at the end of this file and in every chunk header).
**UI integration must also put this credit in the app
About/licenses surface.**

All classes are package-private. Hosts are private-LAN IPv4
literals only: the one gate is `LanMedia.isPrivateV4`
(10/8, 172.16/12, 192.168/16, 169.254/16; leading-zero octets,
hostnames, public addresses and IPv6/fe80 are refused before
any socket or DNS lookup).

## RemoteIdentityChunk — identity, pins, wipe

Storage: existing backup-excluded `nexplayer` prefs file
(`PrefsKeysChunk.NAME`, excluded in `backup_rules.xml` and
`data_extraction_rules.xml`; `allowBackup=false`). Identity
and pins are stored only as `SecretStore`-sealed strings
(AES-256-GCM, Android Keystore key); `isSealed` is checked
before every `reveal`, a non-sealed stored value is treated as
absent, and sealing failure refuses the store — no plaintext
fallback ever. Key material is never logged.

- `static boolean exists(Context ctx)`
- `static RemoteIdentityChunk loadOrCreate(Context ctx, String displayName) throws IOException, GeneralSecurityException`
  — background thread (RSA-2048 keygen on first use).
  `displayName` is the certificate CN, sanitized, creation only.
- `static void savePin(Context ctx, String host, byte[] pinSha256) throws IOException`
  — pin must be exactly 32 bytes, host must pass the LAN gate.
- `static byte[] pinFor(Context ctx, String host)` — 32-byte pin
  or `null` (none stored, non-private host, or undecryptable).
- `static void forgetPin(Context ctx, String host)`
- `static void wipeAll(Context ctx)` — toggle-off reset:
  identity, every pin and every other `remote_` key (saved-TV
  list, control mode) in one committed sweep. Caller closes
  any live session and stops discovery first.
- `static boolean isPrivateHost(String host)` /
  `static void requirePrivateHost(String host)` (throws
  `IllegalArgumentException`) — both delegate to
  `LanMedia.isPrivateV4` and nothing else.
- `static String toHex(byte[] b)`, `static byte[] fromHex(String s)`
  (null on malformed), `static byte[] sha256(byte[] b)`.

TLS connects are internal: `connectPinned(...)` (32-byte pin
mandatory, constant-time cert compare — the only session path)
and `connectPairing(...)` (the only unpinned connect, pairing
port only, where the on-screen code binds both certs).

## RemoteDiscoveryChunk — NSD `_androidtvremote2._tcp.`

- `RemoteDiscoveryChunk(Context ctx)`
- `boolean start(Callback cb)` — main thread; idempotent while
  running (a new callback immediately re-receives known TVs);
  `false` if NSD is unavailable.
- `void stop()` — main thread; safe when already stopped;
  forgets everything found. Generation-guarded: callbacks
  queued before `stop()` never report into a stopped or
  restarted discovery.
- `boolean isRunning()`
- `interface Callback` (all methods on the **main thread**):
  - `void onTvFound(String name, String host)` — found, or name
    changed; host is a private-LAN IPv4 literal, deduped by
    host (same TV at a new address reports `onTvLost` for the
    old host first).
  - `void onTvLost(String name, String host)`
  - `default void onDiscoveryFailed(int errorCode)`

## RemotePairingChunk — pairing, TLS 6467

One-shot per attempt; every call blocks — background thread.

- `RemotePairingChunk(RemoteIdentityChunk identity, String host, String clientName)`
  — throws `IllegalArgumentException` for a non-private host
  or null identity. `clientName` is shown on the TV
  (trimmed, capped at 64 chars).
- `void start() throws IOException` — handshakes until the TV
  shows its 6-character code (8 s handshake timeout, then a
  120 s code-entry read timeout). On failure the socket is
  already closed; create a new instance to retry.
- `byte[] finish(String code) throws IOException` — code is
  trimmed and upper-cased; malformed or mismatched code throws
  `SecurityException`, sends nothing, and leaves the socket
  open so the user can retype and call `finish` again. On
  success returns the 32-byte SHA-256 pin of the TV's
  certificate: store it with `savePin` (and the saved-TV list)
  and pass it to every session for that host. A second
  successful `finish` is refused.
- `void close()` — idempotent, any thread, including while
  `start()`/`finish()` is blocked.
- `static final int PORT = 6467`

## RemoteSessionChunk — commands, TLS 6466

- `RemoteSessionChunk(RemoteIdentityChunk identity, String host, byte[] pinSha256, Listener listener)`
  — **pin is mandatory**: null or non-32-byte pin, non-private
  host, null identity/listener all throw
  `IllegalArgumentException`. There is no unpinned session.
- `void connect() throws IOException` — blocks, call off the UI
  thread. Exactly one attempt per instance (racing callers
  cannot leak a second socket); make a new session to
  reconnect. 20 s read timeout (TV pings ~every 5 s; silence
  means dead).
- `interface Listener` — **every callback on the main thread**;
  state callbacks queued before a close are dropped, not
  delivered stale:
  - `void onReady()` — at most once per session.
  - `void onVolume(int level, int max, boolean muted)` —
    `max` is 0 if the TV reports none.
  - `void onPower(boolean on)` — first reported just before
    `onReady`, and again if the TV reports a change.
  - `void onClosed(Exception reason)` — connection died on its
    own; fires exactly once; never fires for a user `close()`.
  - `default void onKeyboard()`
  - `default void onTextField(String text)` — `""` if empty.
- Keys (any thread; `false` = not connected, press dropped):
  - `boolean sendKey(int keyCode)` — short press.
  - `boolean sendKey(int keyCode, int direction)` — direction
    `KEY_SHORT=3`, `KEY_START_LONG=1`, `KEY_END_LONG=2`.
    A repeated `START_LONG` for a held key is dropped.
  - `void releaseAllKeys()` — sends `END_LONG` for every held
    key; call on touch cancel / page leave / UI teardown.
    `close()` calls it too, before the socket goes away, so a
    long-press can never stick on the TV.
  - Helpers: `boolean volumeUp()`, `boolean volumeDown()`,
    `boolean mute()`, `boolean power()`.
  - `KEY_*` constants: `KEY_HOME=3`, `KEY_BACK=4`,
    `KEY_UP=19`, `KEY_DOWN=20`, `KEY_LEFT=21`, `KEY_RIGHT=22`,
    `KEY_CENTER=23`, `KEY_VOLUME_UP=24`, `KEY_VOLUME_DOWN=25`,
    `KEY_POWER=26`, `KEY_ENTER=66`, `KEY_DEL=67`, `KEY_MENU=82`,
    `KEY_SEARCH=84`, `KEY_PLAY_PAUSE=85`, `KEY_STOP=86`,
    `KEY_NEXT=87`, `KEY_PREVIOUS=88`, `KEY_REWIND=89`,
    `KEY_FAST_FORWARD=90`, `KEY_VOLUME_MUTE=164`, `KEY_INFO=165`,
    `KEY_CHANNEL_UP=166`, `KEY_CHANNEL_DOWN=167`,
    `KEY_SETTINGS=176`, `KEY_TV_INPUT=178`, `KEY_HDMI_1..4=243..246`.
- `boolean sendText(String text)` — IME inject into the TV's
  focused field with the counters the TV last reported;
  empty text is a no-op returning `false`.
- `boolean launchApp(String link)` — only
  `market://launch?id=<package>` or `http(s)://…`; anything
  else throws `IllegalArgumentException`.
- `boolean isOpen()`
- `void close()` — releases held keys, then closes; idempotent;
  does not fire `onClosed`.
- `static final int PORT = 6466`

## RemotePbChunk

Package-private minimal protobuf codec (varint +
length-delimited fields, varint-length-prefixed frames,
1,000,000-byte frame cap, malformed input rejected). No UI use.

## Wiring flow (UI half)

1. Toggle on → page shows: `discovery.start(cb)` on the main
   thread; `stop()` when the page leaves.
2. Pick a TV with no pin: background thread
   `identity = loadOrCreate(ctx, clientName)`,
   `pairing.start()`, prompt for the code, `pin = pairing.finish(code)`,
   `savePin(ctx, host, pin)`, save the TV in the saved list,
   `pairing.close()`.
3. Connect: background thread, `pin = pinFor(ctx, host)` —
   if `null`, pair first, never construct a session without
   it — then `new RemoteSessionChunk(identity, host, pin, listener).connect()`.
4. Toggle off: `session.close()`, `discovery.stop()`,
   `pairing.close()` if live, then the saved-store/identity
   `wipeAll(ctx)`.
5. Manifest already declares `INTERNET`,
   `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` and
   `CHANGE_WIFI_MULTICAST_STATE` (NSD needs no extra
   permission beyond these on the supported range — verify on
   device).

Device-only, unverified until a real TV test: configure/
feature negotiation, IME counters, cert acceptance, NSD
behaviour across Android versions.

## Upstream license (full)

MIT License

Copyright (c) 2026 Shivu

Permission is hereby granted, free of charge, to any person
obtaining a copy of this software and associated documentation
files (the "Software"), to deal in the Software without
restriction, including without limitation the rights to use,
copy, modify, merge, publish, distribute, sublicense, and/or
sell copies of the Software, and to permit persons to whom the
Software is furnished to do so, subject to the following
conditions:

The above copyright notice and this permission notice shall be
included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
OTHER DEALINGS IN THE SOFTWARE.
