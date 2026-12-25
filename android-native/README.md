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

JVM tests are in `app/src/test/`; instrumented Room, backup, recovery and Compose tests are in `app/src/androidTest/`. Exported schemas are in `app/schemas/` and migration fixtures are in `app/src/androidTest/assets/`. Add literal expected amounts or bytes for changes to financial or persistence behavior.

Device tests require a disposable emulator and the separate verification package. The receipt runner saves device identity, source hashes and results before a rerun:

```powershell
python android-native/scripts/test-device.py --serial emulator-5554 --disposable
python android-native/scripts/test-device.py --serial emulator-5554 --disposable --mode verification
```

For a focused test, select one class or method per invocation:

```powershell
python android-native/scripts/test-device.py --serial emulator-5554 --disposable --mode verification --class com.constructioncost.nativeapp.data.backup.BackupServiceTest
```

To split the full suite over several emulators, give each one its own part with `--shard I/N` (for example `--shard 1/3`). Running three at once can overload one computer: a system "isn't responding" dialog then covers the app and fails tests, so rerun those classes alone.

Use `python android-native/scripts/test-device.py --help` for fixture and performance modes. Classes marked `@SeparateVerification` run only when a mode or `--class` selects one; every run prints the ones it left out and lists them in `summary.json` under `guarded_classes_not_run`. Some tests require explicit preparation; retain their guards. A focused pass does not replace a failed or incomplete full run. Current dated evidence and limitations are in [project memory](../MEMORY.md).

## Backup and release

Export and verify a backup before replacing a device or installation. Keep the archive and its password outside the device. Review any recovery state after an interrupted restore before making further changes.

Release builds enable shrinking. Configure `BUILDLEDGER_KEYSTORE_PATH`, `BUILDLEDGER_KEY_ALIAS`, `BUILDLEDGER_STORE_PASSWORD` and `BUILDLEDGER_KEY_PASSWORD` outside Git, then run:

```powershell
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

Release builds automatically advance `release-version.txt` and embed `f.001`, `f.002`, etc., with increasing Android version codes. Signed builds use the same numbering. Preserve and commit the advanced counter before building releases elsewhere, and raise `lastReservedRelease` in `app/build.gradle.kts` with each release given to a phone, which keeps a fresh clone from reusing a number; see [release numbering and update requirements](UPDATES.md).

Without production credentials the release APK is unsigned and cannot be installed as a public update. The `-PverificationApplication=true` package uses a separate application ID and test signing; it is for QA only. Retain the mapping file with each released APK. Never commit keys, passwords, private databases, backups or generated APKs.


## Continuous integration

`.github/workflows/android-native.yml` runs JVM tests, debug/release optimization checks, lint, Android-test compilation, receipt-runner tests and legacy converter tests. All CI Gradle builds use `-PverificationApplication=true`; release checks cannot reserve production version numbers. Uploaded debug APKs are verification builds and must not be distributed.

An API-36 emulator with a Pixel 8 Pro screen uses software graphics and runs the full ordinary suite, the guarded classes that need no preparation (restore/recreation, empty-ledger backup, background reminder, schedule volume and recovery retry), then both genuine process-restart campaigns sequentially. The update package, process-death integrity, reboot reminder, performance, sync benchmark and SAF fixture classes stay manual. Run the same process gate locally on a disposable emulator:

```text
python android-native/scripts/test-process.py --serial emulator-5554 --disposable
python -m unittest discover -s android-native/scripts -p "test_*receipts_test.py" -v
```

The process runner builds and installs only metadata-verified verification APKs, records source/APK hashes and device identity, and rejects failed, skipped or missing test results. It never clears or uninstalls application data; an existing unverified workflow campaign is preserved and rejected. Different-PID assertions prove the restart. Receipts are under `.tools/device-runs/` and uploaded with test/lint reports even after CI failures. New pushes cancel obsolete runs on the same ref. Hosted execution status must be checked independently of local results.
