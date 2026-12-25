# BuildLedger for Android

Offline construction-finance ledger for Android 8.0 (API 26) and later. The app uses Kotlin, Jetpack Compose, Room and SQLite. Ledger use does not require an account or network access. Optional [signed APK updates](UPDATES.md) use GitHub over HTTPS and Android's installer approval. Native data is independent of the web server and browser stores; there is no automatic synchronization.

## Build and run

The canonical Gradle project is the repository root; `:app` maps to `android-native/app`. Use Android Studio's JBR (JDK 25, which the Gradle daemon is pinned to; the app targets Java 17), Android SDK 37 and the checked-in Gradle wrapper. Gradle finds the SDK through `ANDROID_HOME`, or through the `local.properties` (`sdk.dir`) that Android Studio writes when it first opens the project. On Windows, from the root:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
```

The debug APK is `android-native/app/build/outputs/apk/debug/app-debug.apk`. A debug installation may not match the signing key of an existing installation. Preserve and verify a backup before changing an installation; never clear data or uninstall a populated app to resolve a signing error.

## Architecture and data

Source paths below are under `app/src/main/java/com/constructioncost/nativeapp/`.

| Area | Responsibility |
| --- | --- |
| `ConstructionApplication.kt`, `LedgerOperations.kt` | Shared repository, recovery and retained file/restore operations. |
| `MainActivity.kt`, `platform/UiActions.kt`, `ui/` | Platform contracts, Compose navigation, screens, drafts and commands. |
| `domain/Money.kt`, `domain/LedgerModels.kt` | Decimal calculations, integer-paise postings and ledger models. |
| `data/repository/LedgerRepository.kt` | Transactional writes, audit, validation, deletion journal and read models. |
| `data/local/` | Room schema, queries, migrations and recovery state. |
| `data/backup/`, `platform/files/` | Archive validation and restore, original documents and previews. |
| `LedgerExports.kt`, `data/export/` | CSV, PDF and project workbook/package exports. |
| `ReminderScheduler.kt` | Local reminder jobs; scheduling is not an exact alarm. |

Room stores records in private `ledger.db`; original documents are under private `filesDir/attachments`. DataStore holds auxiliary drafts and settings. Cache files are temporary and are not the ledger. Clearing app data or uninstalling removes private data; use a verified backup for recovery. Current Room schema is 6 and the native snapshot version is 5. See [agent guidance](AGENTS.md) for ownership, compatibility and recovery constraints.

Money posted to the ledger is integer paise. Recorded cost, cash paid, supplier advances, commitments and schedules are distinct; payments and plans must not create duplicate costs. Preserve IDs, audit history, allocation boundaries and original document bytes. Do not silently recalculate imported invoices. A schema change requires an explicit migration, exported schema and matching migration fixtures.

## Verification

JVM tests are in `app/src/test/`; instrumented Room, backup, recovery and Compose tests are in `app/src/androidTest/`. Exported schemas, which the migration tests read, are in `app/schemas/`; format fixtures are in `app/src/androidTest/assets/`. Add literal expected amounts or bytes for changes to financial or persistence behavior.

One command runs every check: the build with JVM tests and lint, the whole device suite on Android 13 and 16 (add Android 8 with `--android 26,33,36`; the phones in use have Android 12 or newer), the classes that need a fresh installation, process death and a restart of the phone, the shrunk release build as a new owner meets it, an update from the last published version with data in it, and the speed run with 10,000 and 100,000 expenses, the larger of which can say nothing for half an hour.

```powershell
python android-native/scripts/check.py
```

It starts emulators of its own and deletes them afterwards, two at once when there is memory for them (`--parallel 1` for a small computer; each takes about 5 GB). The x86_64 system images for the versions must be installed in the SDK. It uses only the separate verification package, refuses a real phone, and never touches the installed app. `report.md` in `.tools/device-runs/<time>-check/` says what failed, what failed once and passed when run again with nothing beside it, and what was not run. The exit code is 0 only if nothing failed twice.

Smaller runs:

```powershell
python android-native/scripts/check.py --only build
python android-native/scripts/check.py --only suite --android 33 --class com.constructioncost.nativeapp.data.backup.BackupServiceTest
python android-native/scripts/check.py --serial emulator-5554 --disposable --only suite
python android-native/scripts/check.py --help
```

A class marked `@SeparateVerification` must also be named in `check.py`, or the run fails: no guarded test can be forgotten. `UpdatePackageTest` needs the published V23 APK (`--public-apk`); without it the report lists the class as not run. A focused pass does not replace a failed or incomplete full run. Current dated evidence and limitations are in [project memory](../MEMORY.md).

## Backup and release

Export and verify a backup before replacing a device or installation. Keep the archive and its password outside the device. Review any recovery state after an interrupted restore before making further changes.

Release builds enable shrinking. Configure `BUILDLEDGER_KEYSTORE_PATH`, `BUILDLEDGER_KEY_ALIAS`, `BUILDLEDGER_STORE_PASSWORD` and `BUILDLEDGER_KEY_PASSWORD` outside Git, then run:

```powershell
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

Release builds automatically advance `release-version.txt` and embed `f.001`, `f.002`, etc., with increasing Android version codes. Signed builds use the same numbering. Preserve and commit the advanced counter before building releases elsewhere, and raise `lastReservedRelease` in `app/build.gradle.kts` with each release given to a phone, which keeps a fresh clone from reusing a number; see [release numbering and update requirements](UPDATES.md).

Without production credentials the release APK is unsigned and cannot be installed as a public update. The `-PverificationApplication=true` package uses a separate application ID and test signing; it is for QA only. Retain the mapping file with each released APK. Never commit keys, passwords, private databases, backups or generated APKs.


## Continuous integration

`.github/workflows/android-native.yml` runs the same script: `check.py --only build`, then every device stage except the speed run on one API-36 emulator with a Pixel 8 Pro screen and software graphics. Android 13 is checked only by a local run. All builds use `-PverificationApplication=true`, so they cannot reserve a release number. Uploaded debug APKs are verification builds and must not be distributed. Reports are uploaded even after a failure; new pushes cancel obsolete runs on the same ref. Read the hosted result on GitHub: a local pass does not stand for it.
