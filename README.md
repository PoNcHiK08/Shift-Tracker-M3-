# Shift Tracker

Offline Android app for tracking work shifts and earnings across several jobs.
Started for part-time work in Poland (PLN by default, week starts on **Monday**), now usable anywhere: each job has its
own currency, is paid hourly or a fixed monthly salary, and earnings can be shown gross or net.
UI in **Ukrainian**, **English** and **Polish**; the first launch picks the phone's language when it is one of them,
otherwise English.

100% native: Kotlin, Jetpack Compose, Material 3 — no WebViews, Flutter or React Native.

## Features

- **Jobs** — name, color from a palette, **currency** and **pay**. Deleting a job asks first and shows how many shifts go with it.
  - **Currency** per job (ISO 4217, searchable list with PLN, UAH, EUR, USD, GBP, CZK on top; a new job starts with the
    latest job's currency). Decimals follow the currency (0 for JPY, 3 for KWD) in input, limits and display. Shifts and
    bonuses are in their job's currency, and it is locked once the job has entries, so old amounts are never
    re-denominated. Amounts in different currencies are **never added up**: totals are shown per currency (with one
    currency everything looks as before).
  - **Pay type**: *hourly* (rate plus an optional **second rate for a time window**, e.g. 33 zł/h base and 37 zł/h from
    23:00 to 06:00) or a *fixed monthly salary*. A salaried job's shifts log hours only; its salary counts once per
    month, for every month from its first to its last month with a shift or bonus (a month of leave in between still
    counts). The week view shows only hours for salaried jobs and says why.
  - **Deductions**: an optional percentage per job (e.g. 13.71 %), applied to shift pay, salary and bonuses alike
    (net = gross − deduction, rounded half-up in minor units). A plain number you enter; the app doesn't compute taxes.
  - Pay changes never rewrite the past: a job with entries changes pay type, salary or deductions *from a chosen month*
    (any month, default the current one), and earlier months keep theirs (hourly rates are also saved with each shift).
- **Shifts** — job, date, start/end time (overnight shifts supported), unpaid break, note.
  Hours and pay are the **real time** that passes on the phone's clocks (its time zone): a 22:00–06:00 shift lasts and
  is paid 9 hours on the night the clocks go back (24→25 October 2026) and 7 on the night they go forward (last
  Sunday of March). A time inside the skipped hour counts as just after it; a time in the repeated hour as its first
  occurrence. Backup files and cloud records are still checked on the clock face, so no existing file is refused.
  A new shift starts at the times of its job's latest shift (08:00–16:00 for a job without any) and follows the job
  you pick until you set a time yourself. Hours are shown the same way everywhere, as decimal hours ("7,5 год").
  When the times share any minute with another shift (of any job, also one that runs past midnight from the day before),
  the editor names it under the times and says the shared time counts twice. It is only a warning: Save still works.
  Shifts that merely touch (one ends as the other starts) don't warn, and an automatic import doesn't ask.
  The time dial gives a light haptic tick for each hour or minute your finger selects (at most one per frame) and a
  confirm click on OK; opening the dial or changing the time from code stays silent. The phone's touch-feedback /
  vibration settings apply.
  Minutes inside the second-rate window are paid at that rate, the rest at the base rate; the unpaid break is taken
  from both parts proportionally. Rates are *saved with the shift*, so changing a job's rates later never rewrites past
  earnings (the editor offers "use current rate" when they differ; picking another job in the editor and coming
  back to the shift's own job brings back its saved rates, not the job's current ones). **"Apply to all shifts of this job…"** next to it
  puts the job's current rates on all its other shifts, or on those from that shift's date on: a dialog first shows
  how many shifts change and the money it moves, a safety backup is saved, and a snackbar offers Undo.
- **Bonuses** — one-off extra payments for a job on a given day (premium, tips…). They count towards earnings in the
  calendar and summary, but not towards hours or the average hourly rate.
  - **For the whole month**: the bonus editor has a switch, *On a specific day* / *For the whole month*. A month bonus
    counts in that month's earnings (calendar tiles, Summary month and year, "By job"; reduced by the job's
    deductions in Net mode) but has no day: it is not in the calendar grid or the day panel, and **not in weekly
    totals** (a week can span two months). The calendar's "Earned this month" tile has a bonus line that is always
    there ("+300,00 zł бонус", "+500,00 zł · 3 бонуси" or "Без бонусів"): it counts every bonus of the month, for a day
    or for the whole month, and tapping the tile lists them (whole-month ones first, then by day; edit one, or add a
    bonus for the month). Summary → Month lists the whole-month ones in a section of their own, where you edit, delete
    (with Undo) or add one.
- **Received pay** — per job and per month the pay was earned for, the salary that actually arrived: one or several
  payments (amount, an optional "received on" date and note). Summary → Month shows it next to the calculated pay of
  that month **after deductions (net, whatever the Gross / Net display is)**, with the difference (received minus
  calculated); Summary → Year has a line per job. **It counts as the real pay of its job and month:** once a job has
  at least one payment for a month, that job's money for the month is the sum of its payments, and it **replaces**
  the calculated shift pay, bonuses (for a day and for the whole month) and fixed salary of that job-month (it is
  never added on top). This is the same in Gross and Net. The calendar's month tile, Summary → Month (total and
  "By job") and Summary → Year (month rows and total) show it with a **Received** tag ("Incl. received" when the
  figure mixes received and calculated pay). Hours, shift counts, the average hourly rate, the day panel and dots,
  and **weekly totals stay calculated**. Several payments for a month are summed, so entering only an advance makes
  the month show just that amount until the rest is entered. Delete the payments and the calculated figure is back.
- **Earned, planned and forecast** — a week's, month's and year's money is split by time, only from what is in the app
  (shifts entered or imported, bonuses, fixed salaries, received pay; nothing is extrapolated). **Earned**: shifts
  that have ended (one going on now is still planned), bonuses for a day from that day on, and a fixed salary and
  whole-month bonuses once their month is over. **Planned**: the rest, worked out exactly like the period's totals
  (each shift's saved rates, the second rate's window, the unpaid break, the real time on the nights the clocks
  change; an overnight shift belongs to the month it starts in; Gross or Net per the setting). **Forecast** = earned +
  planned, which is the period's total: time never changes it, only the split. A job-month with received pay counts
  what arrived, all of it earned, with the Received tag. Currencies are never added together. The calendar's "Monthly
  earnings" tile shows what is earned so far, with "Forecast: X" under it in the month in progress and "Planned: X" in
  a month still to come (the line stays, empty, in a past month, so the strip keeps its height); hours and shifts
  count what is over too, with "of N" (the whole month) under them. Summary shows "Planned" (and how many shifts) and
  "Forecast" under what is earned, and "earned X · planned Y" for each job; the week's days and the year's months say
  what of them is still planned. The numbers roll like the other totals and move by themselves when a shift ends or a
  day starts. The widget is unchanged.
- **Calendar** — swipeable month grid with colored dots per job. Tapping a day morphs its cell from a circle into an
  M3 Expressive squircle and shows that day in a Bento panel right under the grid (shift/bonus cards, day total,
  "Add shift" / "Bonus"), so you can tap through days without opening and closing a sheet. The month's earnings,
  hours and shifts are the first thing on screen: one compact connected row right under the month name
  (all three share one height).
  Under the finger every day morphs into the squircle too.
- **Summary** — week / month / year totals (hours, earnings, average rate) with a per-job breakdown,
  plus per-day bars for a week and per-month bars for a year. Paging slides the period label in the direction of travel.
- **Home-screen widget** (Jetpack Glance, Material 3) — a shift calendar and the next shift, no money on the home
  screen: the month grid (Monday first, today filled, shift days tinted with their job's color) or, one row tall, the
  current week; the shift in progress ("Until 06:00", overnight shifts included) or the next one within 60 days; and
  "+ Shift". Resizable; the layout follows both width and height (drawn for the exact sizes the launcher reports):
  2×1 next shift and "+", 3×1/4×1 one bar (this week | next shift | "+"), 2×2/2×3 a column (month, next shift when
  there's room, full-width "+ Shift"), 3×2 and up the month next to the next shift. Texts shrink to fit rather than
  being cut with "…". Taps open the new-shift editor on today, that shift's editor or Jobs (no jobs yet); the calendar
  opens the app; an open editor is never stacked on. Dynamic colors on Android 12+, the app's palette before; texts
  and dates in the app's language. It updates as soon as anything changes in the app, on its own every 30 min, on clock /
  time zone / locale changes, and soon after midnight (an inexact alarm, no special permission: Android delivers it
  within about 10 minutes), so a new day shows within minutes; a finished shift can take up to 30 min to show. A tap on a shift that is gone since (deleted here or by
  sync) opens the calendar instead of an editor.
- **Settings** — jobs & rates, **Gross / Net** for every earnings figure (when any job has deductions, amounts carry a
  small "Gross" / "Net" tag), theme (system/light/dark), dynamic color (Android 12+), language (Ukrainian, English,
  Polish, or the phone's), JSON export/import. **About** shows the version and links to the privacy policy and the
  account deletion page (when the build knows the site: `SITE_URL`, else `https://<project_id>.web.app` from
  `google-services.json`).
  Exports are format version 6 (every job, shift, bonus and received payment carries its sync id, so a backup restored
  on another phone holds the same records rather than look-alike copies; bonuses say whether they are for the whole
  month, and the received payments are a list of their own).
  An import checks the whole file before touching anything (format versions 1–6; files older than 4 import as PLN,
  hourly, no deductions; currency codes, pay types, months, salaries and percentages are validated; a file from a newer app version
  gets its own message; unique job IDs and sync ids, amounts within what the editors accept, a break shorter than the shift, a
  second-rate window that isn't empty, bonuses and received payments above zero, a real month and date for every payment)
  and replaces the data in one transaction, so a bad or
  half-written file leaves the existing data exactly as it was. Records the file doesn't have are kept as deleted
  (tombstones), records it does have are updated in place, so the replacement can later reach other devices.
- **Unsaved changes** — the shift, bonus, received-payment and job editors ask "Discard changes?" before Close,
  system back, or swiping a sheet away / tapping outside it would drop what you typed; without changes they close
  straight away (and back keeps its predictive-back animation).
- **Lists** look like Android 16: every group (a day's entries, by-job, by-day/month, settings sections, jobs) is a
  segmented list — items 2 dp apart, large outer and small inner corners; pressing an item rounds its corners.
  Single choices (week/month/year, unpaid break presets, theme, language) are M3 Expressive connected button groups;
  picking a job (shift/bonus editors, schedule import) uses toggle buttons that morph from a squircle into a pill.
- **Import from calendar** (optional, Settings → Calendar) — shifts follow one calendar on the phone (e.g. a Google
  calendar "Shifts" that syncs to it), read through Android's `CalendarContract` with `READ_CALENDAR`, asked for only
  when the switch is turned on. One way only: the app never writes to the calendar. An event becomes a shift of the
  job whose name (or one of its extra names, e.g. "BK" for Burger King) is a whole word in the event's title, else of
  the default job; an overnight event (16:00–01:30) is one shift on its first day; all-day events and ones longer than
  a day are skipped. Each imported shift keeps its event's link (`externalUid` = `gcal:<calendar>:<event>`, from
  Google's own event id, so every phone and the web agree) and a sync id derived from it: importing again adds no
  copy, a new time updates the shift (its break, note and rates stay), a deleted event removes it. A shift entered by
  hand at the same day and times is linked instead of duplicated; shifts entered by hand are never touched. Giving an
  imported shift another day, time or job, or deleting it (in the app or on the web), detaches it (`gcal-off:`, the
  event's id kept; another break, note or rate leaves it linked): the calendar no longer moves, removes or imports it
  again, and the detached link syncs to the other phones like any change. Switching to another calendar (e.g. from the
  main one to "Shifts", events moved or copied there with new ids): its events take over the old calendar's shifts on
  the same day at an overlapping time instead of doubling them; one still linked follows the new event, one edited by
  hand stays as the user left it and only takes the new event's id, still detached; one deleted by hand at the event's
  very times stays deleted and keeps it out (the old calendar's shifts are never removed by the new one). When it
  imports: at app start and coming back to it (at most once a minute), pull-to-refresh on Calendar and Summary, a
  WorkManager job with a content-URI trigger on the calendar's events (re-queued after each run), and every 15 minutes
  as a fallback; events from 30 days ago to 60 days ahead. An import that finds nothing new writes nothing (sync's
  daily write budget). Turning it off keeps the imported shifts.
- **Schedule import** — pick an `.ics` file, choose the job, preview the events (duplicates are detected and unchecked), confirm.
  An imported shift's id comes from its calendar event (UID + date + start, or the time slot when there is no UID), so
  two phones importing the same file get the same shifts, and importing an event again never adds a copy: ticking a
  duplicate in the preview only moves its shift's start/end to the calendar's (your break and note stay; a break is
  only cut down if it would no longer be shorter than the shift), and a deleted one comes back.
  Imported shifts take that job's rates, currency and pay settings.
  Handles folded lines, `TZID` / UTC / floating times, `DURATION`, Outlook time-zone names, and skips all-day/cancelled events.
  A broken event (an impossible date or duration) is skipped and counted instead of failing the whole file.
  Time zones are matched by name only: IANA IDs, Windows/Outlook names, path-style IDs (`/mozilla.org/…/Europe/Warsaw`)
  and the `X-LIC-LOCATION` of a `VTIMEZONE` block. The rules inside a custom `VTIMEZONE` are *not* interpreted, so an
  ID that matches none of these is listed in the preview with a warning that its times were read as local time.

## Download the APK

Every push builds the app on GitHub Actions:

- **Permanent link to the newest build of the default branch:**
  `https://github.com/PoNcHiK08/Shift-Tracker-M3-/releases/download/latest-build/ShiftTracker.apk`
  (only pushes to the default branch update it).
- Builds of other branches and pull requests: **Actions → Build APK → that run → Artifacts**.
- **Google Play bundle:** with your release key in the `SIGNING_*` secrets, every run's artifact also holds
  `ShiftTracker-<versionCode>.aab`, signed with that key (the Play upload key). Releasing on Play, step by step:
  [docs/play-release.md](docs/play-release.md).
- **Versions:** *Actions → Release → Run workflow* with **version** (required, e.g. `1.0.0`), or a pushed tag
  `v<versionName>`, publishes the GitHub release *Shift Tracker &lt;versionName&gt;* with the APK and the AAB, both
  signed with your release key, and the release notes from `docs/release-notes/<versionName>/`; Release has Build APK
  build it and creates the tag only once the build has passed ([how](docs/play-release.md#releasing-a-version)).

All builds are signed with the same development key (`app/signing/dev.keystore`), so a new build installs
as an update over the old one and keeps your data. Android will ask to allow installs from your browser /
file manager the first time. (Unless you give the workflow your own release key: see below.)

### Signing

| Release build has… | Result |
| --- | --- |
| `SIGNING_KEYSTORE_PATH`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD` | Signed with that key (a missing variable stops the build and names it) |
| `ALLOW_DEV_RELEASE_SIGNING=true` (env) or `-PallowDevReleaseSigning=true` | Signed with the public dev key, with a warning banner in the build log |
| neither | The build stops before signing and explains both options |

Debug builds always use the dev key. The GitHub workflow opts in explicitly for its builds, unless the
`SIGNING_KEYSTORE_BASE64` secret (your own key) and its three `SIGNING_*` secrets are set: then its release APK
is signed with your key. The dev key's password is in this repo, so anyone can sign an APK with it: fine for
test builds, **not** for Google Play. Switching an installed app to your own key means reinstalling it; see
[docs/cloud-sync.md](docs/cloud-sync.md#optional-your-own-release-key) for the steps and what happens to the
data.

## Crash reports

Sideloaded APKs have no Play Console, so the app keeps its own: if it crashes (or closes itself while a
detail screen is open), the next launch shows the error with **Copy** / **Share** buttons. Release builds
are shrunk but not obfuscated, so the report is readable without a mapping file.

## Build locally

Requirements: JDK 17+ and the Android SDK (Android Studio installs both).

```bash
./gradlew testDebugUnitTest   # unit tests + Robolectric UI smoke test
ALLOW_DEV_RELEASE_SIGNING=true ./gradlew assembleRelease
                              # app/build/outputs/apk/release/app-release.apk, signed with the dev key
./gradlew installDebug        # install a debug build on a connected phone
```

## Cloud sync (optional)

Signing in with Google in **Settings → Account & sync** and turning on **Sync** keeps the data of several
phones in step through Cloud Firestore. The app keeps working exactly as before without it: Room on the
phone stays the only data the app reads, and a build made without a Firebase config shows "Not available in
this build".

**[docs/cloud-sync.md](docs/cloud-sync.md)** has:
- the limitations;
- step-by-step tests on one phone (airplane mode) and on two phones;
- **moving your everyday app to the sync version** (what the update does, what to do first, how to roll
  back);
- switching to your own release key.

### How sync behaves

- **Off until you turn it on.** Signing in alone only checks that the cloud lets the account in. Signing out
  turns sync off; the data on the phone stays.
- **Turning it on the first time** never overwrites anything silently. If both the phone and the account have
  data, you choose: merge (records that look the same are kept once), or take the account's data (a JSON
  backup of the phone's data is saved first, in the app's files/safety-backups). Data synced with another
  account, or cloud data deleted from another phone, also asks. Nothing syncs while a question is open.
- **When it syncs:** at app start and when you come back to the app (at most once a minute), 3 seconds after
  your last change, and with **Sync now**. It runs in the background (WorkManager), only with a connection,
  so changes made offline go up by themselves when the network returns. A JSON import and a sync never overlap.
- **Conflicts:** per record, the newest change wins (by the phone's clock). The cloud refuses change times
  more than 10 minutes ahead of its own; the status then says to check the phone's date and time.
- **Free quota (20 000 writes a day):** each record uploaded is one write. Automatic syncs stop at 5 000 writes
  a day per phone, so a bug can't use the quota up; Sync now isn't limited. Records downloaded from the
  cloud are stored as already synced, so they never go back up. The status shows the writes of the last
  sync and today's total. `adb logcat -s CloudSync` logs every sync.
- **Your data stays yours to manage:**
  - **Delete my cloud data** (after a confirmation) turns sync off and deletes the account's data from the
    cloud. The phone keeps its data; other phones stop and ask.
  - **Delete account** (after a confirmation) deletes the account's cloud data and then the account itself, and
    signs out. The phone keeps its data. If Google wants a fresh sign-in first, the app asks for one.
  - With sync on, **Import data** warns that it replaces the data on all your devices.
  - Every import first saves a safety backup of the data it replaces. **Settings → Data → Safety backups**
    lists the newest 5; save one to a file or share it, and restore it with Import data.
- **Names and notes stop at 20 000 characters**, the cloud's limit, with a counter near it. Longer older
  text goes up cut instead of holding up sync.

### Setting up Firebase (once)

1. [Firebase console](https://console.firebase.google.com) → create a project (Analytics not needed).
2. **Authentication → Sign-in method → Google → Enable**.
3. **Project settings → Your apps → Add app → Android**, twice: `com.vkurylo.shifttracker` and
   `com.vkurylo.shifttracker.debug`. For each, add both fingerprints of the dev key that signs every build
   (`app/signing/dev.keystore`):
   - SHA-1 `0E:53:EF:F6:AF:70:26:32:27:B4:33:41:1E:A5:6A:38:B5:5E:7C:7B`
   - SHA-256 `8F:6C:D8:05:54:CC:9A:71:5F:4C:94:5C:26:97:68:72:50:E7:F6:E0:51:AC:9A:1E:61:D5:28:24:A1:B6:11:27`
4. Download `google-services.json` (after steps 2–3, so it has both apps and the Google sign-in client).
   **Never commit it** (it is in `.gitignore`).
   - GitHub builds: **Settings → Secrets and variables → Actions → New repository secret**, name
     `GOOGLE_SERVICES_JSON`, value: the file's whole content (or the same base64-encoded). Without the secret
     the workflow still builds, without cloud sync, and says so in a warning.
   - Local builds: put the file at `app/google-services.json`.
5. **Firestore Database → Create database**, production mode, a location near you (e.g. `europe-central2`,
   Warsaw; it can't be changed later).
6. **Publish the security rules** (below).

### If signing in fails

The Account & sync row shows why, with a code, until the next attempt; `adb logcat -s CloudSignIn` has the
full exception, the app's package and the SHA-1 of the key it is signed with.

- **"Google refused the sign-in" (Google status 16 "Account reauth failed", 10, or 28444)**: the SHA-1 fingerprint
  isn't registered for the package you're running. The debug APK is the separate app `com.vkurylo.shifttracker.debug`
  and needs its own fingerprint. The Build APK workflow warns when `google-services.json` lacks one.
- **`ERROR_INVALID_CREDENTIAL` from Firebase**: the `google-services.json` in the build is from another Firebase project.
- Closing Google's account sheet yourself shows nothing.
- **"Not available in this build"** means the APK has no usable Firebase config. Either it was built without
  the `GOOGLE_SERVICES_JSON` secret (the Build APK run warns), or a release build lost the Google sign-in client
  id to resource shrinking. That happened up to build 1.0.142; `res/raw/cloud_sync_keep.xml` now keeps it, and
  the Build APK workflow fails if either APK misses it (`.github/scripts/check-apk-cloud-sync.sh`).

### Security rules

[`firebase/firestore.rules`](firebase/firestore.rules) gives every user their own space: someone signed in
with Google, with a verified email, can read and write only `users/{their uid}`, and nobody can see or change
anyone else's data. There is no list of allowed addresses. The rules also check every field of every document,
and let a record be replaced only by a later version of it.

Publish them as committed: **Firestore Database → Rules**, paste the whole file, **Publish** (or, in
`firebase/`: `firebase deploy --only firestore:rules --project PROJECT_ID`). Republish whenever the file
changes.

**Publish the rules before installing a build that adds a kind of record** (the whole-month bonus flag and the
received-pay `payouts` collection came this way). The rules accept both the previous app version's documents and the
new ones, so publishing early is safe for a phone that has not updated yet. A new build against old rules is refused
(Settings says the cloud refused access and to publish the latest rules); nothing is lost, the changes wait.

What protects your data is these rules, not the app's fingerprints: the dev key's password is public, so
anyone can build an APK that Firebase accepts as this app, and the `google-services.json` values end up
inside every APK anyway. With the rules, such an app can only sign in with the stranger's own Google
account, which can't read or write anything.

Tests (they need Node 20+ and Java 21, and run in GitHub Actions whenever the rules or the sync code change):

```bash
cd firebase/rules-test && npm ci && npm test   # the rules on the Firestore emulator
firebase/run-emulator-tests.sh                 # the app's Firestore code and sync engine against the rules
```

## Tech stack

| Area | Choice |
| --- | --- |
| UI | Jetpack Compose, Material 3 Expressive (material3 1.5.0-beta02 on Compose BOM 2026.09), dynamic color, edge-to-edge |
| Motion | Springs (MotionScheme.expressive; screen transitions use them ~15 % quicker — same damping, stiffness × 1.38): bouncy spatial springs for position/size/shape, non-overshooting effects springs for colour/alpha; press feedback that squeezes and morphs shapes (segmented list items round their inner corners, day cells become squircles, button groups and icon buttons morph); circle -> squircle cell morph (graphics-shapes `Morph` of `MaterialShapes.Circle`/`Square`); odometer-style rolling digits for money and hours; container transform (`SharedTransitionLayout` + `sharedBounds`) from shift/bonus cards and "add" buttons into the full-screen editors, also driven by predictive back |
| Architecture | Single activity, MVVM + unidirectional data flow (ViewModel + StateFlow) |
| Navigation | Navigation Compose 2.10, type-safe `@Serializable` routes. Two levels: a root stack (home + detail screens) and a nested tab host. Material 3 transition patterns on M3 Expressive springs: shared axis X (30 dp) for forward/back, fade through for tabs, container transform for card -> editor, and M3 predictive back: while you drag, the closing screen shrinks to 90 %, rounds its corners, casts a shadow and drifts towards the swiping edge; when you let go it keeps going from that exact point (shrinks to 85 % and fades out within at most ~250 ms) instead of pausing first, and a cancelled swipe returns it to its place. An editor opened from a card is only held by the finger: it shrinks a little, rounds its corners and drifts, on a spring and up to a limit (rubber band), however far you drag, with the calendar visible behind it; it never morphs into the card under the finger. On release it flies into its card from where it was held (on a calm spring, ~5 % longer than a normal close) in plain view all the way: its content fades out early, the card's own look fades in on the shrinking container and lands exactly in the card's place. This happens on every back, however quick the flick (even one released before predictive back has started) and with the system back button; the editor's own close/save/delete buttons keep the normal container transform. Normal open/close keeps the container transform springs. Floating bottom bar (M3: fully rounded surfaceContainerHigh with a 1 dp outlineVariant edge at low emphasis, so it stands apart from the cards under it, and the stock tonal elevation, 16 dp from the sides and 8 dp above the system navigation bar, icon + label per tab) with one secondaryContainer indicator pill that slides to the selected tab on a slight spring (~300 ms) whatever selected it (tap, back gesture, widget); tab lists end above it. Scrolling a tab down hides it (slide down + fade, 200 ms) after 24 dp in one direction; scrolling up, the end of the list and a tab switch bring it back |
| Storage | Room 2.8 (jobs, shifts, bonuses, received-pay payouts; exported schemas, auto-migrations up to v6, a manual v6 → v7 that adds sync metadata: a UUID `sync_id`, `updated_at`, and deletions kept as hidden tombstones, and an auto-migration v7 → v8 that adds `bonuses.whole_month` and the `payouts` table) + DataStore (settings); money stored as `Long` minor units of each job's currency (the `*_grosze` names predate other currencies); pay settings history per job |
| Cloud sync (optional) | Firebase Auth (Google sign-in through Credential Manager) + Cloud Firestore; Room stays the source of truth |
| DI | Hilt 2.60 (KSP) |
| Build | AGP 9.5 (built-in Kotlin), Kotlin 2.4, Gradle 9.8, version catalog, R8 for release |
| Language | Per-app language via AppCompat (`values/` = Ukrainian, `values-en/` = English, `values-pl/` = Polish; `locale_config` is generated) |

## Known questions

- **The web version counts hours on the clock face.** The app counts a shift's real length (see *Shifts*), so on
  the two nights a year the clocks change, a shift across the change shows an hour more or less in the app than on
  the web (22:00–06:00 on 24→25 October 2026: 9 h in the app, 8 h on the web). The web's parity fixtures are made
  and checked in UTC, where both agree.

## Project layout

```
app/src/main/java/com/vkurylo/shifttracker/
├── domain/        models, ShiftCalculator, MoneyParser, IcsParser, ImportPlanner, repository interfaces
├── data/          Room entities/DAOs/database, repositories, DataStore, JSON backup, SAF file access
├── di/            Hilt modules
└── ui/            theme, shared components, navigation, and one package per screen
                   (calendar, summary, settings, jobs, shift, importics)
app/src/test/      calculator (incl. second rate and the nights the clocks change), money parser, .ics parser (incl. DST and time zones),
                   import planner, DB migrations from v1, v6 and v7, tombstones and the job/entry rule, JSON backup (validation, versions, rollback),
                   time-dial haptics, predictive back frame by frame, an end-to-end UI smoke test, and the sync
                   engine (last write wins, first sign-in, several phones) and its Firestore documents
firebase/          firestore.rules, its tests (rules-test/) and the emulator test runner
docs/cloud-sync.md cloud sync's limitations, phone tests, moving the everyday app, your own release key
docs/play-release.md Google Play: the AAB, versionCode, Firebase and Play Console checklist up to a closed test
web/public/        the privacy policy and account deletion pages (uk/en/pl), served at /privacy and /delete-account
```
