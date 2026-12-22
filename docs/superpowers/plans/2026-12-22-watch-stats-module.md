# Watch Stats Module Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A module that counts real viewing time and shows hours, top shows and streaks.

**Architecture:** The module listens to the host's player events, turns them into credited milliseconds (`WatchClock`), and adds them to one JSON record per local day in its own SharedPreferences. The screen computes everything from those day records. No host change.

**Tech Stack:** Java 8 source level, Android framework views only, org.json, JUnit 4, nxpack.

**Spec:** docs/superpowers/specs/2026-12-22-watch-stats-module-design.md

## Global Constraints

- Id `neel.nex.watchstats`, name "Watch Stats", version 1.0.0 / versionCode 1, contract 1, minHost 79, signing 2, permissions `["player-events"]`, no `features`, accent `#2E9E6B`.
- Package `neel.nex.player.modules.watchstats` in `modules-src/watchstats/java`; imports from the app only `neel.nex.player.modules.host.*`; every file under 599 lines.
- No change under `app/src/main`. No network. No new player button.
- Streak day: at least 10 minutes. Finished: played to the end, or stopped in the last min(3 min, 10 %).
- Never recorded: loopback hosts, dot segments, Modules off, counting paused.
- Unit tests: only the 2 known SMB Server failures may remain. Run: `./gradlew :app:testDebugUnitTest --tests "neel.nex.player.modules.watchstats.*"`.
- Commits carry no Claude attribution. Nothing is pushed or published until the user's phone test passes.

## Review Focus

1. Paused for 10 minutes, then a seek forward: no time is added for the pause or the jump (Task 1).
2. Playback crosses midnight: each day gets its own part (Task 2).
3. The same episode opened three times today: one episode, one finish (Task 1).
4. Damaged saved day: that day reads as empty, the screen still opens (Task 1).
5. Reset or Remove while a video is in picture-in-picture: old data does not come back on the next save (Task 2).

---

### Task 1: Counting rules (pure Java)

**Files:**
- Create in `modules-src/watchstats/java/neel/nex/player/modules/watchstats/`: `VideoId.java`, `WatchClock.java`, `DayLog.java`, `Stats.java`
- Modify: `app/build.gradle` (add `'../modules-src/watchstats/java'` to the test srcDirs)
- Test in `app/src/test/java/neel/nex/player/modules/watchstats/`: `VideoIdTest`, `WatchClockTest`, `DayLogTest`, `StatsTest`

**Interfaces (produces):**
- `VideoId.of(String uri)` → `VideoId` or null when it must never be recorded. Fields `String show` ("" = hours only), `String file` (12 hex characters of SHA-256 over show + season folder + file name; over the whole URI when `show` is "").
- `WatchClock`: `void reset()`, `long onPosition(long posMs, long elapsedMs)` → ms to credit.
- `DayLog`: `static DayLog fromJson(String)`, `String toJson()`, `void addTime(String show, String file, long ms)`, `void addFinished(String show, String file)`, `void removeShow(String show)`, `long totalMs()`, `int finished()`, `boolean isEmpty()`. Shows match ignoring case; the first spelling is kept.
- `Stats` over `SortedMap<Integer, DayLog>` keyed by epoch day: `static int epochDay(long utcMs, TimeZone)`, `long total(int from, int to)`, `int finished(int from, int to)`, `List<ShowRow> top(int from, int to, int max)` with `ShowRow{String name; long ms; int episodes}`, `int currentStreak(int today)`, `int bestStreak()`, `static String hours(long ms)`.

- [ ] **Step 1: Write failing tests** with these assertions.

  `VideoIdTest` (input → show):
  - `file:///storage/emulated/0/TV/Dark/Season 1/e1.mkv` → `Dark`; the same with `S01`, `Staffel 2`, `Specials`, `Season%201` → `Dark`
  - `smb://nas/media/Planet%20Earth/e1.mkv` → `Planet Earth`; `/storage/emulated/0/Movies/a.mp4` → `Movies`
  - `smb://nas/Season 1/e1.mkv` → `Season 1` (no parent); `/storage/emulated/0/a.mp4` → `Internal storage`
  - `http://192.168.1.41:2869/x/22.mp4` and `content://media/external/video/5` → `""`, not null
  - `http://127.0.0.1:4000/token`, `http://localhost/x`, `http://[::1]:80/x`, `/storage/emulated/0/.private/a.mp4`, `smb://nas/m/%2Ehid/a.mkv`, `smb://nas/m/%252Ehid/a.mkv`, null, `""` → null
  - `Season 1/01.mkv` and `Season 2/01.mkv` of one show have different `file`; `smb://` and `file://` copies of the same show, season and file name have the same `file`

  `WatchClockTest`:
  - first event credits 0; 1 s of play at 1× credits 1000; at 2× (position +2000 in 1000 ms) credits 1000; at 0.5× (+500 in 1000) credits 1000
  - +10 s jump within 1 s credits 0; backwards credits 0; the second after a jump credits 1000
  - 10-minute gap then position +5 min credits 0; position +500 after a 4 s pause credits 1000

  `DayLogTest`: JSON round trip; `Dark` and `dark` are one show; the same file added three times is one episode and one finish; `removeShow` lowers `totalMs` and `finished`; `fromJson("{bad")` and `fromJson(null)` are empty.

  `StatsTest`: top order by time then name, `""` left out of `top` but in `total`; an episode seen on two days counts once in `top`; streak 5 when today has 9 min and the 5 days before have 10+; streak 0 after a missed day; best streak found in the middle; `hours`: 0 → `0 m`, 59 s → `0 m`, 45 min → `45 m`, 380 min → `6 h 20 m`; `epochDay` for 23:59 and 00:01 in Asia/Kolkata differ by 1.

- [ ] **Step 2: Run** → FAIL (classes missing).
- [ ] **Step 3: Implement.** Decisions the tests leave open:
  - Clock: with `real` and `moved` as deltas since the last event, credit 0 if `moved <= 0`, `real > 5000` or `moved > 2.2 * real + 1500`; otherwise `min(real, 2 * moved)`.
  - Season folder regex, ignoring case: `(season|series|staffel|saison|temporada|stagione)[ ._-]*\d{1,3}\b.*|s\d{1,2}|specials`.
  - Show names come from `file:`, `smb:` and plain paths only; other schemes give `""`.
  - Percent-decode names once for display and twice for the dot check, as the app's `HiddenPaths` does.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `Watch Stats module: counting rules`.

### Task 2: Storage and player events

**Files:**
- Create: `DayStore.java`, `Recorder.java`, `WatchStatsModule.java` (same source folder)
- Test: `RecorderTest`, `WatchStatsGuardTest`

**Interfaces:**
- Consumes: Task 1 types.
- Produces:
  - `interface Days { DayLog get(int day); void put(int day, DayLog log); boolean paused(); }`
  - `DayStore(Context) implements Days`, plus `SortedMap<Integer, DayLog> all()`, `void setPaused(boolean)`, `void removeShow(String)`, `void wipe()`. Prefs file `nexplayer_watchstats`, keys `d<epochDay>` and `paused`. `wipe` keeps nothing, `paused` included.
  - `Recorder(Days)`: `void start(String uri, long durationMs)`, `void position(long posMs, long elapsedMs, int day)`, `void stop(long posMs, boolean completed, int day)`.

- [ ] **Step 1: Write failing tests.**
  - `RecorderTest` with an in-memory `Days`:
    - 40 one-second events write at 30 s and again at `stop`, 39 000 ms in total
    - a day change between events puts each part on its own day
    - an excluded URI or `paused()` writes nothing; pausing mid-video stops counting at the next event
    - `stop` at 95 % of 20 min finishes; at 80 % does not; unknown length finishes only when `completed`; `completed` with nothing watched does not finish
    - after the store is emptied mid-playback, the next write holds only time counted since the last write
  - `WatchStatsGuardTest`: contract-only imports, file length, no menu label, no `NexModulePlayerControls`, no `java.net.` classes other than `URLDecoder`.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement.** The recorder keeps only uncommitted time and always re-reads the day before adding to it. The module implements `NexModule`, `PlayerEvents` and `PlayerScreenEvents`: `onStart` keeps the duration, and recording begins in `onPlayerScreenStart` (it gives the Context and is not called while Modules are off). `removalPrompt`: "Your watch stats will be deleted." `onRemove` wipes and returns `{1, 0}`.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `Watch Stats module: records viewing time from player events`.

### Task 3: The screen

**Files:**
- Create: `StatsUi.java` (view factories copied from `SkipUi`, only those used), `BarsView.java`, `StatsScreen.java`, `Period.java`
- Test: `PeriodTest`; extend `WatchStatsGuardTest`

**Interfaces:**
- Consumes: `DayStore`, `Stats`.
- Produces: `StatsScreen.create(Activity, ModuleHost, DayStore)`; `Period {WEEK, MONTH, YEAR, ALL}` with `int from(int today, TimeZone)` and `List<Bar> bars(Stats, int today, TimeZone)`, `Bar{String label; long ms}`.

- [ ] **Step 1: Write failing `PeriodTest`:** weeks start on Monday; WEEK gives 7 bars Mon–Sun, MONTH one per day of the month (31 for December, 29 for February 2028), YEAR 12 bars, ALL one bar per year from the first record; ALL with no data gives one bar of 0.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement `Period`** → PASS.
- [ ] **Step 4: Build the screen**, top to bottom, following `SkipScreen`:
  - Title "Watch Stats", subtitle "Counted on this phone only".
  - Card 1: period total in large text; "5-day streak · best 12".
  - Period capsules Week / Month / Year / All time; `BarsView` (accent bars, labels thinned to fit, TalkBack description with the total).
  - Card "Top shows": up to 10 rows, name (one line, ellipsized) over "3 h 10 m · 4 episodes"; "1 episode" in the singular; tap → dialog "Remove Dark from your stats? Its hours are removed too."
  - Card "All time": hours, videos finished.
  - Switch "Count what I watch"; link "Reset all stats" with a confirm dialog.
  - Empty state: "Play a video and your stats start here. Music, Vault and hidden folders aren't counted."
  - Rebuild in `onScreenResume`.
- [ ] **Step 5: Extend the guard test** (the module calls `StatsScreen.create(`; both dialogs are present) and run the package's tests → PASS.
- [ ] **Step 6: Commit** `Watch Stats module: screen`.

### Task 4: Package and docs

**Files:**
- Create: `modules-src/watchstats/make_art.py` (white three-bar chart glyph on the accent; `icon.png` 192×192, `banner.png` 960×360), `tools/pack-watchstats-nx.sh` (from `pack-skipintro-nx.sh`)
- Modify: `docs/VAPT.md` (module line: no network, data stored, `player-events`), `CHANGELOG.md` (an "Unreleased" entry; module only, works on 5.3.0)
- Test: extend `WatchStatsGuardTest` with the manifest values from Global Constraints and the output path `12-watch-stats/watch-stats-1.0.0.nx`

- [ ] **Step 1:** Write the guard test → FAIL; create the files → PASS.
- [ ] **Step 2:** Pack with `JAVAC="/c/Program Files/Java/jdk-17/bin/javac" TMPDIR=<scratchpad as C:/...> bash tools/pack-watchstats-nx.sh`. Expected: `nxpack validate` passes; size and SHA-256 printed.
- [ ] **Step 3:** Full suite → only the 2 known failures.
- [ ] **Step 4: Commit** `Watch Stats module: artwork, pack script, docs`.

### Task 5: Phone test, then publish

- [ ] **Step 1:** Push the `.nx` to `/sdcard/Download/NexModules53`, media-scan it, and give the user this checklist: play 2 minutes and see them; pause and skip add nothing; season grouping; SMB; DLNA hours without a show; Vault and dot folder absent; music absent; the four periods; remove a show; pause counting; reset; delete the module.
- [ ] **Step 2:** After the user confirms and asks to publish: add the `.nx` and a README section to `../NexPlayerModules`, add the asset to its v5.3.0 release, push.
