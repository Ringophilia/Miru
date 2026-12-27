# Validation artifact retention

The 2026-11-01 inventory found approximately 65.8 GB in this checkout, including 65.6 GB under `artifacts`. Repeated validation runs copied the same roughly 475 MB Debug APK into both build and test directories, then retained another copy pulled from the device. Release optimization also retained complete unsigned intermediate APKs. Source and Git history were a small part of the total.

The cleanup removed 388 superseded generated APKs totaling **63,773,563,973 bytes (63.8 GB decimal)**. The exact paths and byte counts are recorded in `artifacts/disk-cleanup/cleanup-20261101-214747-194.json`; pre/post inventories are beside it. Source, owned media fixtures, downloaded test dependencies, logs, JSON/XML reports and screenshots remain. Historical test reports retain their original hashes and paths, but pruned APK paths no longer denote available binaries.

The retained set is:

- Two most recent successful Debug build snapshots, each with main, app test and player test APKs.
- Two most recent ARM64 release APKs, selected by version.
- The latest published release's stock R8 input, identified by `stock-input.json`.
- Tracked files, third party inputs, and explicitly protected inputs. Live build/test snapshots are protected by a lease whose process ID and start time must both match a running process.

The post-cleanup inventory measured **2.017 GB for the checkout**, including **1.879 GB in artifacts**. This includes a 21 MB host-test placeholder left from an initial failed safety check; direct deletion was rejected by the command approval policy, so it remains at `artifacts/disk-cleanup/test-18c502fc01e84689a5e700020356d05b/case/dependencies/third-party.apk`. Subsequent host checks use `finally` to remove their large placeholder on either outcome.

The 2026-11-03 follow-up measured **5.853 GB for the checkout** and **1.934 GB in artifacts**, with no superseded APKs left for the retention script to remove (`cleanup-20261103-002139-432.json`). The difference from the initial post-cleanup inventory is mostly the current Gradle working outputs: `app/build` contains approximately 3.511 GB, including 2.721 GB of intermediates and 0.730 GB of outputs. Gecko native libraries account for four approximately 575 MB copies across Debug/Release merged/stripped native intermediates. These are regenerable build inputs rather than historical validation snapshots; Gradle normally overwrites them in place. An attempted additional cleanup of the two obsolete Release native intermediate directories and the duplicate x86 Release output was rejected by automatic approval policy before execution, so those files remain. Reports and release mappings were not targeted. Do not claim that this additional 1.266 GB was freed.

## Running validation

Set the local JDK/SDK environment as usual. Use a fresh name for each build or run; scripts refuse to overwrite existing evidence.

```powershell
./tools/build-player-validation.ps1 -BuildName mp4-build-08
./tools/run-device-validation.ps1 -RunName mp4-module-08 -BuildName mp4-build-08 `
    -Selector 'app.miru.player.Mp4AvcCachedTimelineTest#aOneByteHoleRevokesAllLaterSamplesInThatGopButNotTheNextIdr' -Expected 1
```

Use `-App` for app instrumentation and `-Routine` for the controlled app regression exclusions. Additional capability flags use `-InstrumentationArguments @{miruMp4NativeSeekCapability='true'}`. Pass `-Adb <path>` and `-Device <serial>` when needed.

### Testing beside a personal installation

Use the isolated Debug profile on a phone that already has Miru. It installs **Miru Test** under `app.miru.browser.validation` and sends instrumentation to `app.miru.browser.validation.test`. The runner checks the snapshot profile before installation and limits log collection to the test application UID. This profile shares the Android user, so use controlled fixtures and avoid personal files.

```powershell
./tools/build-player-validation.ps1 -BuildName phone-debug-01 -IsolatedApp
./tools/run-device-validation.ps1 -RunName phone-session-01 -BuildName phone-debug-01 -App -IsolatedApp `
    -Device $serial -UserId 0 -Expected 1 `
    -Selector 'app.miru.browser.capability.IsolatedBrowsingSmokeTest#loginPersistsAcrossNormalTabsAndIsAbsentInPrivateMode'
./tools/clean-validation-artifacts.ps1 -Apply
```

The local test signs into a loopback fixture with temporary values. To also visit the public Baidu, Bilibili and GitHub home pages, select the whole class with `-Expected 2 -InstrumentationArguments @{'miru.publicSites'='true'}`. No personal account is used.

For an explicitly created isolated Android test user, pass `-UserId $TestUserId`. The runner applies that ID to installation, `pm path` and instrumentation, and records it in `input.json`. Without it, existing default-user behavior is retained. The caller owns creating/switching/removing that user and restoring network settings; the runner does not erase application data. Dotted instrumentation keys such as `-InstrumentationArguments @{'miru.requireNoNetwork'='true'}` are supported. Host checks cover user forwarding, dotted arguments, installed-byte mismatch, result counts and transport loss.

The runner checks each APK against the successful build manifest, installs from that path, and compares the installed bytes and SHA-256 using a temporary pull. It deletes that pull on success and failure. Run directories contain evidence and paths/hashes, without another APK copy. `input.json` records the exact instrumentation command; success requires the expected count, no negative status codes, zero ADB exit status, and terminal JUnit OK.

The build helper freezes source hashes, requires successful Gradle/JVM/lint tasks without source drift, snapshots the three APKs once, and applies retention in `finally`. A failed build never accepts previous APKs or reports as current results. Ordinary Gradle outputs/dependencies remain useful incremental build inputs; the retention script does not remove shared caches.

Release optimization deletes generated unsigned and unpublished signed scratch in `finally`, preserving logs, hashes and reports. A deliberate `-KeepScratch` investigation is the exception and must be cleaned afterward. Run retention after publishing a release so the previous stock input can be pruned safely.

## In-place Release upgrade

Use a single explicitly selected device and Android user. Check the package name, signing certificate, installed version and candidate hash before using `adb install -r`. Never uninstall the browser or clear its data to resolve an update error. The general R8 smoke runner resets an emulator and is unsuitable for an in-place check on a personal phone.

The signed, dependency-free harness built by `tools/build-release-runtime-probe.ps1` also has an optional `app.miru.releaseprobe/app.miru.releaseprobe.UpgradeDataProbe` entry point. Run it only when the browser is stopped, before replacement and again before normal startup. Instrumentation starts a new process. The probe skips application initialization, opens only existing databases read-only and returns counts and file fingerprints. Retain the comparison locally and do not publish personal device reports. Ordinary navigation and downloads can change database files after startup.

Use the launcher first so the saved session can restore before opening any test links. Exercise browsing in a temporary private tab, remove only the test downloads, and remove the temporary harness after verification.

## Private notification permission case

The regular `PrivateTabsNotificationIntegrationTest` class covers notification actions and Gecko private-cookie cleanup. The separate `app.miru.browser.capability.PrivateNotificationPermissionIntegrationTest` needs a controlled API 33+ device with no private tabs open and notification permission revoked before instrumentation. Revocation ends the app process, so it cannot be performed inside the test. This capability class is excluded from `-Routine`; run it separately at the relevant checkpoint. It clicks the real system denial button, checks that browsing remains usable without repeated prompts, then grants permission and verifies the restored notification's close action.

Set `$FeatureBuildName` to a currently retained snapshot containing this test, and use a fresh run name. Historical snapshots may have been pruned. The commands below revoke and finally grant the test application's notification permission:

```powershell
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
try {
    & $adb -s emulator-5554 shell pm revoke app.miru.browser android.permission.POST_NOTIFICATIONS
    & $adb -s emulator-5554 shell pm clear-permission-flags app.miru.browser android.permission.POST_NOTIFICATIONS user-set
    & $adb -s emulator-5554 shell pm clear-permission-flags app.miru.browser android.permission.POST_NOTIFICATIONS user-fixed
    ./tools/run-device-validation.ps1 -App -BuildName $FeatureBuildName `
        -RunName private-notification-permission-check `
        -Selector app.miru.browser.capability.PrivateNotificationPermissionIntegrationTest -Expected 1
} finally {
    & $adb -s emulator-5554 shell pm grant app.miru.browser android.permission.POST_NOTIFICATIONS
}
```

## Website notification permission case

The separate `app.miru.browser.capability.SiteNotificationPermissionIntegrationTest`
uses the same host preparation above on a controlled API 33+ device. Select that
class with `-Expected 1` and a fresh run name. It clicks the real Android denial
button, checks retained website consent, enables the application's main notification
switch in Android Settings and returns to the original page to post a real notification.
The grant on this success path comes from the system switch; the test's final grant
is cleanup. This capability class is also excluded from `-Routine`.

Run each permission capability class separately with a new host preparation;
the first class restores notification permission, so a combined selector would
violate the next class's revoked-permission precondition. Record the original
permission and user-set/user-fixed flags before changing them, and restore and
compare them afterward. The controlled November 5 run started granted with
user-set, and its host `finally` restored the same state and flags. Do not use a
permission revocation during an active instrumentation process.

## Client certificate challenges

`app.miru.browser.capability.ClientCertificateIntegrationTest` uses the public
`https://client.badssl.com/` TLS client-authentication challenge. Run each method
in a separate fresh application process with `-Expected 1`; do not select the
whole class in one process. TLS may remember a previous no-certificate choice
or reuse the connection and skip a new challenge. The capability package is
excluded from `-Routine`.

For a retained snapshot that contains these tests, use a separate runner call
and fresh run name for each selector:

```text
app.miru.browser.capability.ClientCertificateIntegrationTest#aRealCertificateChallengeCanBeCancelledInTheBrowser
app.miru.browser.capability.ClientCertificateIntegrationTest#systemPickerCancellationOrNoMatchingCertificateCompletesTheRealRequest
app.miru.browser.capability.ClientCertificateIntegrationTest#closedPrivateRequestCannotLaunchACertificatePickerForAnotherPage
```

The runner reinstalls the pinned input and starts a new application process on
each call. The three selectors above cancel their requests. A usable network
and an actual fresh server challenge are required.

Run the successful authentication case separately in a disposable Android user.
The case installs and selects the public BadSSL test identity through the
system UI. See [the client certificate validation record](B13-CLIENT-CERTIFICATES.md)
for the selector, opt-in instrumentation argument and user cleanup.

## Cleaning

```powershell
./tools/clean-validation-artifacts.ps1                 # Plan only, with JSON ledger
./tools/clean-validation-artifacts.ps1 -Apply          # Delete superseded generated APKs
./tools/clean-validation-artifacts.ps1 -Apply `
    -Keep 'm3-cached-ranges/specific-build/main.apk'    # Explicit additional input
```

The tool only removes known generated APK names inside this repository's `artifacts`, rejects reparse paths, and protects Git-tracked files. It does not infer that an arbitrary large third party APK is disposable. Each deletion ledger records the path, size, reason and actual removed count. Keep the retained artifacts near or below **3 GB** at current package sizes; investigate any new growth before making more full binary copies.

Host safety checks: `./tools/test-validation-artifacts.ps1` and `./tools/test-device-validation.ps1`. These cover retention, dry run, live/stale leases, version ordering, outside-root and junction rejection, idempotence, installed hash mismatch and incorrect JUnit counts. A real device smoke test passed **1/1**, including installed APK SHA-256/size equality, with no retained pull or run-local APK; evidence is under `artifacts/m3-cached-ranges/disk-cleanup-runner-smoke/`. The existing release parameter preflight passed **19 checks**. Real release pipeline checks passed for both successful packaging and deliberate signing failure, retaining reports and deleting both unsigned APKs; evidence is under `artifacts/disk-cleanup/release-smoke-a63547686b2a43c4a4e8c9be20b9afaf/`. The build helper subsequently completed `benchmark-release-build-01`: 602 frozen source files without drift, JVM79/79 and lint0/27. Its automatic retention removed the three APKs of the superseded build-06 (0.511 GB), keeping artifacts near 1.886 GB.
