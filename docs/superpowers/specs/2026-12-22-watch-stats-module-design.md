# Watch Stats module: design (22 Dec 2026)

Status: approved by the user in chat, 22 Dec 2026.

## Intent
Show the user how much they watch, and what: hours, top shows, streaks.
For fun and curiosity (our reading of the request, not stated by the user).

## Goals
- Module `neel.nex.watchstats` 1.0.0, works on the released host 5.3.0
  (minHost 79). No host change, no new permission beyond `player-events`.
- One screen, opened from the Modules tab: this week's hours, streak
  (current and best), day bars, Week / Month / Year / All time, top shows,
  all-time hours and videos finished.

## Non-goals
- Music (the audio player sends no module events).
- Any estimate of viewing before the install: stats start from zero.
- New player buttons, network use, accounts, export.

## Anti-goals
- Vault titles or hidden-folder names appearing anywhere in the stats.
- Hours inflated by pauses, seeks or a sleeping phone.

## Approaches
1. **Module counts from player events (picked).** Real hours, works on
   5.3.0. Cost: starts from zero.
2. Read the app's saved history through a new host call. It holds only the
   last position per file (max 1,000), so no hours per day and no rewatches,
   and needs a new app release.
3. Both (count, plus an estimate for the past). Needs the app release and
   mixes accurate and guessed numbers.

## Rules
- **Hours:** real time while playing. Pauses and seeks add nothing; one hour
  of video at 2x counts as 30 minutes. Time goes to the local calendar day
  on which it was watched, split at midnight.
- **Show:** the file's folder. A season folder ("Season 1", "S01",
  "Staffel 2", "Specials") is grouped under its parent folder's name.
- **DLNA and "Open with" videos** count towards hours, not Top shows.
- **Episodes / finished:** a show's episode count is the number of different
  files watched in the period. "Finished" means the player reported the end,
  or the stop was in the last 10 % (at most 3 minutes), as the app does.
- **Streak:** consecutive days with at least 10 minutes. Today not reaching
  10 minutes yet does not break it.
- **Never recorded:** Vault playback (loopback address), any path with a dot
  segment (always, whatever the app's hidden-folder setting), and anything
  while Modules are off or counting is paused.
- **User control:** remove one show, reset everything, pause counting.
  Deleting the module deletes its data.

## Storage
Private to the module on the phone; file names are stored only as hashes,
folder names as text (needed for the list). Written during playback at
intervals and at stop, so a killed app loses under a minute.

## Left to the builder
Storage format, bar drawing, wording, period picker styling (follow the
look of the other official modules).
