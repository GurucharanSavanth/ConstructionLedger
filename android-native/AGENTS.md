# Native Android agent map

Applies to `android-native/`. Read the parent [project instructions](../AGENTS.md) and [memory map](../MEMORY.md), including dated evidence and open work, before modifying the app. Root `:app` maps to `app/` inside this directory; the root-level `app/` scaffold is retired.

## Ownership and flow

Production package base is `app/src/main/java/com/constructioncost/nativeapp/`.

- `ConstructionApplication.kt` owns the shared LedgerRepository. MainActivity, the ViewModel and reminder work must use the existing owner; do not create competing Room instances per Activity or close the shared repository in Activity destruction.
- `LedgerOperations.kt` belongs to ConstructionApplication and owns long file/backup/restore/export operations, retained confirmations/progress, the interrupted-operation journal and committed restore outcomes. It shares `ledgerLifecycleMutex` with startup/reminders. Never capture an Activity in retained work or automatically replay an interrupted write.
- `MainActivity.kt` owns startup/recovery, SAF/camera/export activity results and viewer host/back handling. `platform/UiActions.kt` is the existing UI/platform boundary.
- `ui/BuildLedgerApp.kt` owns navigation (Today, Ledger, Suppliers, Files tabs and the Add button). `ui/LedgerViewModel.kt` owns drafts, preference persistence and serialized commands.
- Screens: `TodayScreen`, `LedgerScreen`, `SuppliersScreen` (list and statement), `RecordDetail`/`DetailScreen`, `FilesScreen`/`FilesModel`, `SetupScreens`, with shared `LedgerParts`. `ui/WebReplicaScreens.kt` (Ledger lists, groups, search) and `ui/Screens.kt` (calendar, projects, categories, backup, settings) are native Compose, not a web runtime.
- Forms: `AddEntry` (Add list), `Bill*.kt`, `PaymentForm`, `PlanForms`, `WorkLogForm`, `ApplyAdvance`, `PaySlips`/`PayParts`, `PaymentEditDialog`. `ui/WideScreens.kt` owns the rail width and side-by-side rules.
- `LedgerWidget.kt` draws the home-screen widget; amounts stay out of it unless the owner switches them on.
- `ui/LedgerReads.kt` owns shared loading/read recovery and date refresh. Preserve verified-empty versus loading states in screen and one-time dialog reads.
- `domain/Money.kt` owns decimal parsing, posted rounding, units and allocations. UI ratios may use floating point; posted paise must not.
- `data/repository/LedgerRepository.kt` owns transactional finance/audits, project deletion journals, SQL read models and snapshot validation. `data/local/LedgerDatabase.kt`, `LedgerEntities.kt`, `LedgerDao.kt` and `LedgerRecoveryStateStore.kt` own Room schema/reads/recovery.
- `data/backup/BackupService.kt`, `ArchiveIO.kt`, `NativeBackupEncryption.kt` and `LegacyArchiveReader.kt` own native/legacy archive boundaries. `platform/LegacyImportMapper.kt` preserves original evidence and identifiers.
- `platform/files/AttachmentStore.kt` and `DocumentPolicy.kt` own private file operations; preview rendering is in `platform/files/DocumentPreviewScreen.kt` and `platform/pdf/PdfScreen.kt`.
- `LedgerExports.kt` owns CSV/PDF export. `ReminderScheduler.kt` also declares InstalmentReminderService. Daily jobs can be delayed; do not promise exact alarms.
- `data/export/ProjectWorkbookExport.kt` owns project-scoped Open XML workbooks and verified ZIP packages. `platform/files/AttachmentStore.kt` owns verified project-original quarantine, deletion cleanup and restart retry.

## Persistence and compatibility

Current facts: Room schema 6, native snapshot version 5, private database `ledger.db`, min SDK 26, compile/target SDK 37. Verify declarations before changing these values. Kotlin/Java output targets JVM 17; use the installed Android Studio JBR to run Gradle. The Room 5→6 migration adds the durable `project_deletions` journal; keep its recovery phases and file ownership checks aligned with `AttachmentStore`.

Schema changes need explicit migration, exported schema and migration fixture updates together. Preserve posted totals, existing IDs, original document hashes/bytes, audits, idempotency and revision watermarks. No destructive migration fallback.

Keep costs, actual cash, supplier advances, agreements and schedules separate. Do not silently recalculate imported invoices. Reuse repository validation and exact Money helpers instead of reproducing financial rules in Compose.

Backup installation must be based on an isolated validated candidate. `inspectRecordsFile` validates input; the internal `replaceInspectedRecordsFile` takes only a file it has just inspected. (`replaceRecordsFile` in the tests does both in turn.) Do not turn this optimization into a validation bypass.

Preserve recovery markers, old originals and transaction rollback. Missing metadata alone does not authorize deleting a private original or recovery artifact. Keep attachment-operation locks and critical commit/cancellation behavior when moving code.

## Checks and fixtures

Prefer commands from the workspace root:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
```

Run only the checks the change needs. For affected device journeys, use a disposable emulator/application and the instrumentation class selector, for example from the root:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest -PverificationApplication=true '-Pandroid.testInstrumentationRunnerArguments.class=com.constructioncost.nativeapp.data.backup.BackupServiceTest'
```

- `app/src/test/`: exact-money, chart, document-policy, encryption and archive JVM assertions.
- `app/src/androidTest/`: Room/repository, backup/originals, migration, recovery, navigation and Compose workflows.
- Project deletion and XLSX coverage: `data/repository/ProjectDeletionTest.kt`, `data/export/ProjectWorkbookExportTest.kt`, and Room edge migrations in `data/local/LedgerMigrationTest.kt`.
- Project manager create/switch/cancel/active-and-final deletion UI coverage is in `ui/VendorNavigationTest.kt`.
- `app/schemas/`: exported Room schemas, also read by the migration tests. `app/src/androidTest/assets/`: format fixtures.
- Old web backups: `platform/LegacyImportMapper.kt`; `NativeConverterTest` and its `converter/` assets hold it and old native backups to exact results.
- SafV7FixtureTest writes the sample ledger that the `update` stage enters in the old version. Inspect the guards of RecoveryV7ActivityTest and the other guarded classes before running one by hand; do not disable preconditions to make the default suite green.
- LedgerPerformanceTest has long 10k/100k scenarios. Run it for relevant performance changes, record fixture/device conditions and avoid claiming a speedup from an unpaired sample.
- Each run keeps its logs, pictures and `report.md` in its own folder. A passing focused rerun does not prove the previous broad run passed.
- `scripts/check.py` is the one test command: build, device suite on Android 13 and 16 (Android 8 only when asked for), guarded classes, process death and reboot, the shrunk release build, an update from the last tag, and the speed run ([how to use it](README.md#verification)). `scripts/check_test.py` tests the script. A new `@SeparateVerification` class must be added to `GUARDED` there. A test that failed once and then passed is named in the report: look at it, do not ignore it.
- If the ordinary application already has data on the emulator, use the separate `verificationApplication=true` package for isolated project tests. Do not clear or uninstall the existing package to create a disposable target.

After changes to money, posting, allocation, migration or restore, use literal expected paise and original bytes in meaningful regression cases. UI work also needs loading/error, recreation, draft retention and accessibility assertions relevant to that flow.

## Current cautions and handoff

The shared owner, committed-restore outcome, retained operations and shared read-recovery fixes exist. Current-source verification is recorded in the parent memory and audit; compile success alone does not establish full acceptance. The root CI workflow runs the full API-36 device suite; check the hosted result itself, since configuration and local passes do not prove a remote run.

Project-management verification (2026-10-24): `:app:testDebugUnitTest` passed 32 tests with 0 failures; one symlink case was skipped because the Windows host lacks symlink privilege. `:app:lintDebug` passed. (with the script that `scripts/check.py` has since replaced) `python android-native/scripts/test-device.py --serial emulator-5554 --mode verification --class com.constructioncost.nativeapp.ui.VendorNavigationTest#projectManagerCreatesSwitchesAndCancelsDeletionInAnEmptyLedger --disposable` passed 1/1 on Pixel_10_Pro_XL/API 36. Receipt: `../.tools/device-runs/20261024-133851-verification-26d278c3/summary.json`. The ordinary package already contains `ledger.db`; use the verification package for isolated project fixtures and volume runs.

Keep no-login/offline ledger operation and narrow FileProvider grants. Internet and user-approved package installation permissions are authorized for GitHub APK updates; see UPDATES.md. Never clear a populated app's storage or uninstall it without preserving a verified backup. Release signing uses the BUILDLEDGER_* environment variables in `app/build.gradle.kts`; keep keys and passwords outside Git.

Public distribution targets direct APK downloads. Release builds enable R8 and resource shrinking. With no production signing environment the public package stays unsigned. `verificationApplication=true` changes the application ID and signs its release variant with the local test key solely for runtime QA; do not distribute that package. CI also compiles/optimizes the unsigned release and runs release lint. Preserve mapping files with each final APK.

Production release variant tasks reserve `f.NNN` and numeric code `N + 1` through `ReserveReleaseVersion` in `app/build.gradle.kts`. `release-version.txt` holds the last reserved number outside generated outputs, and `lastReservedRelease` in the build script is the floor under it (raise it with each release given to a phone); preserve and commit its advanced value before releasing from another checkout. Failed builds can leave gaps. APK/AAB in one invocation share a reservation. Sync/dry-run/debug/verification builds do not reserve. `ui/AppUpdates.kt` compares verified APK version codes independently of GitHub tag names, caches APKs by digest and rechecks package/signing/version before installer handoff. Keep UPDATES.md aligned. Separate `ui/UpdatePackageTest` requires the public V23 APK staged at `/data/local/tmp/buildledger-updater-V23.apk` on a disposable verification emulator; do not commit the downloaded APK fixture.

`platform/files/CameraCaptures.kt` keeps camera bytes under persistent `filesDir/camera-captures` until import commits or the user confirms discard. Files exposes explicit review/retry. Nonempty legacy captures must survive cache cleanup; no automatic financial/file replay on startup. A kept source may already have a committed document after interrupted cleanup, so recovery UI must describe that uncertainty.

Match existing Kotlin formatting and Compose components. No new framework or dependency for routine refactoring. Update the parent memory map when changing ownership, schema, commands or verification status.


## Lifecycle verification follow-up

- Clean ordinary gate on 2026-11-11 (later state is in the parent memory): 269/269 cases, zero failures/errors/skips, recorded in `../.tools/device-runs/20261111-230646-ordinary-120ca75f/summary.json`.
- Windows emulator graphics stalls were observed across app, SystemUI and launcher. Existing AVD ran the clean gate with process-local `-no-snapshot-load -no-snapshot-save -gpu swiftshader -no-window`; do not wipe or replace its data to reproduce this setup. Preserve prior failed reports and avoid concurrent UI captures during instrumentation.
- `WorkflowRestartTest`, `ReminderOverflowProcessTest`, `ProcessDeathIntegrityTest` and `ReminderProcessTest` run in phases with different PIDs; the `restart` stage of `scripts/check.py` holds the order and what is done between the phases. Reminder continuity uses `am kill`, since force-stop removes notifications.


## CI workflow and process runner

- CI runs `scripts/check.py --only build` and then the device stages on API 36 with SwiftShader. The script builds the APKs once at the start of a run, checks that each is the verification app and sets them aside; every device stage of that run uses those copies, so an edit made meanwhile is not tested.
- CI build/optimization/lint tasks use `verificationApplication=true`, so they do not reserve production release versions. The debug artifact is explicitly named buildledger-verification-debug. Branch/ref concurrency cancels obsolete runs; reports and unique device receipts upload on failure.
- Tests of the script itself: `python -m unittest discover -s android-native/scripts -p "*_test.py" -v`. A hosted run is separate evidence.
