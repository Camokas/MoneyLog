# ~ $ moneylog▌

A personal finance app for Android that looks like a terminal.
Log an expense in a few seconds, rate how necessary it was, then see where the money goes.

**No ads. No tracking. No background work.** · Android 9+ · ~3 MB

**[⬇ Download the latest APK](https://github.com/Camokas/MoneyLog/releases/latest)**

> The interface is in **Russian** or **English**, with shell-style commands.

<p align="center">
  <img src="docs/screenshots/home.png" width="220" alt="Home screen: account, due items, this month">
  <img src="docs/screenshots/add.png" width="220" alt="New expense with a necessity rating">
  <img src="docs/screenshots/necessity.png" width="220" alt="How necessary the spending was">
  <img src="docs/screenshots/plot.png" width="220" alt="Spending by category">
  <img src="docs/screenshots/advice.png" width="220" alt="Advice based on your history">
  <img src="docs/screenshots/forecast.png" width="220" alt="Forecast to the end of the month">
  <img src="docs/screenshots/sync.png" width="220" alt="Dropbox sync">
</p>

<p align="center"><sub>rendered by the test suite from invented sample data</sub></p>

## Features

**Everyday use**
- Expenses, income and transfers with a calculator keypad, categories, tags, comments and receipt photos
- Several accounts and currencies, savings accounts kept out of the total, balance corrections
- Category limits, a monthly budget, reminders and regular payments
- Search and filters, undo, PIN and fingerprint lock
- Comment suggestions in a window under the field while you type: the ones most like the text
  (a slip of the finger is forgiven), then those of the chosen category, used often or lately
- The account card you left the home screen on is the one shown at the next start

**Necessity**
- Each expense can be rated **0–10**: how impossible was it not to spend this
- 0–4 optional, 5–7 useful, 8–10 necessary
- "Could have been avoided" = amount × (10 − score) / 10, in charts and advice

**Analytics**
- Cash flow, running total against the previous period, calendar heatmap, weekdays
- Categories over twelve months, balance history
- Forecast to the end of the month, how long the money lasts, "what if I cut this"
- Trends, recurring payments, habits, unusually large purchases, a financial health score
- Advice computed on the phone from your own history (it is not financial advice)

**Coming from "Budget: expense tracker"**
- Its `.mybkp` backups are imported with accounts, categories, tags, reminders, transfers and photos
- The import is one way: MoneyLog does not write that format
- Its regular payments use a layout that is not read; set them up again in MoneyLog

## Your data

- Stored in SQLite in the app's private storage. Every change is one fully synced transaction.
- Snapshots are kept for the last 14 days with changes, plus safety copies before imports,
  restores, syncs that bring changes, and updates.
- A damaged database is set aside, never deleted, and the newest readable snapshot takes its place.
- Backups are `.mlog` files: compressed, with a SHA-256 for every part. A saved file is read back
  and compared. Excel and CSV export too.
- Import can **merge** with your data or **replace** it, after showing what is inside.
- Android's own backup, if enabled on your phone, may copy the database and photos to your Google
  account or move them to a new device.

Snapshots disappear when the app is uninstalled, so keep a backup file or Dropbox sync.

## Network

The app uses the internet for two things only, and only while it is on screen:

1. **Updates.** At most once a day it asks GitHub for the latest release of this repository
   (this can be turned off). A new version is announced on the home screen. The APK is downloaded
   when you ask, checked against the published SHA-256, the package name and version, and handed
   to the Android installer, which asks for your confirmation.
2. **Dropbox sync**, if you connect it.

No other server is contacted. As with any request, GitHub and Dropbox see your IP address.

## Dropbox sync

Sign-in works as in the *Remotely Save* plugin for Obsidian: OAuth with PKCE. You approve the
access in your browser and paste the code into the app, which never sees your password.
The app can only reach its own folder.

One-time setup:

1. Open [dropbox.com/developers/apps](https://www.dropbox.com/developers/apps) → **Create app**
2. **Scoped access** → **App folder** → any free name
3. **Permissions**: enable `files.metadata.read`, `files.content.read`, `files.content.write`, then **Submit**
4. **Settings**: copy the **App key**
5. In MoneyLog: `cfg` → sync → paste the key → get a code → paste the code
6. Choose the encryption password

How it behaves:

- The folder holds `ledger.mlog` and one folder of photos. Only new photos are transferred.
- Phones are merged record by record; for a record changed on both, the later change wins
  (this relies on the phones' clocks being right).
- Photos go up before the ledger that names them, and the ledger is replaced only if it is still
  the version that was read. Dropbox keeps earlier versions of the files.
- After you wipe, restore or replace the data on a phone, nothing is synced until you choose:
  merge, take from Dropbox, or send from the phone.

### Encryption

Everything is encrypted on the phone before it goes to Dropbox and decrypted after it comes back,
so Dropbox holds nothing it can read.

- AES-256-GCM, with a key from your password (PBKDF2-HMAC-SHA256, 600 000 iterations, random salt).
  Each file is authenticated together with its name; photo file names are keyed hashes.
- Dropbox still sees how many files there are, their sizes and when they change.
- The password is not stored; the phone keeps the key in the app's private storage.
  Other phones need the same password.
- **A forgotten password cannot be recovered.** The data on your phone stays: delete the files in
  the app's Dropbox folder, disconnect, connect again and choose a new password.
- Updating from 1.0.0: the sync asks for a password, then replaces the unencrypted copy and removes
  the unencrypted photos. Dropbox keeps deleted and earlier versions for a while (30 days on
  free accounts); delete them there if that matters. Update every phone to 1.1.0 or later.
- Backup files saved from the app and the database on the phone are not encrypted.

File layout: `MLOGENC1`, iteration count (4 bytes, big endian), salt (16), nonce (12), ciphertext
with tag. The header and the logical name (`ledger`, or `photo:` and the lower-case file name) are
the additional authenticated data. See [CloudKey.kt](app/src/main/kotlin/dev/moneylog/net/CloudKey.kt).

## Build

You need JDK 17 or newer and the Android SDK (platform 37.1, build-tools 37.0.0).
Point `ANDROID_HOME` at the SDK, then:

```bash
./gradlew assembleDebug
```

```bash
./gradlew testDebugUnitTest                                   # tests
./gradlew testDebugUnitTest -Proborazzi.test.record=true      # tests + screenshots
```

To build in your own Dropbox app key, so that it need not be typed:
`./gradlew assembleRelease -Pmoneylog.dropboxKey=yourappkey`

<details>
<summary>Signed release builds and publishing updates</summary>

Create `keystore/keystore.properties` next to your key (the folder is ignored by git):

```properties
storeFile=your-key.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run `./gradlew assembleRelease`. Without this file the release APK is unsigned.

Android only updates an installed app in place if the new APK is signed with the same key.
An APK you sign yourself cannot be installed over the one from Releases: save a backup first.

For the app to offer a new version: raise `versionCode` and `versionName`, publish a GitHub
release tagged `v<versionName>` (not a pre-release) and attach the signed APK. To offer updates
from a fork, change `Updates.REPOSITORY`.

`build.ps1` is a helper for a Windows setup with all tools in a local `.toolchain/` folder.

</details>

## Under the hood

Kotlin and Jetpack Compose with the terminal-style UI kit of
[SleepLog](https://github.com/Camokas/SleepLog) (no Material), charts drawn on `Canvas`, plain
SQLite, `HttpURLConnection`; no third-party runtime libraries beyond AndroidX and coroutines.

```
app/src/main/kotlin/dev/moneylog/
  core/   model, statistics, forecast, advice (pure Kotlin)
  data/   database, backups, import, merge, export
  net/    update check, Dropbox, encryption, sync
  ui/     screens, charts, terminal widgets
app/src/test/   logic, storage, sync and UI tests (JUnit, Robolectric, Roborazzi)
```

The tests run the sync against an in-memory imitation of the Dropbox and GitHub APIs.

## License

[MIT](LICENSE). The bundled [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono) font is
licensed under the [SIL Open Font License](licenses/JetBrainsMono-OFL.txt).

"Budget: expense tracker" and Dropbox belong to their owners; this project is not affiliated
with them.
