# Phase 2C real WorkManager and notification lifecycle record

These are real outputs from one isolated run on 2026-11-27 (UTC 03:22), on the Pixel_7 emulator (`sdk_gphone16k_arm64`, API 37). The app was this branch's uncommitted working tree. The run used the **real** WorkManager (JobScheduler-backed) and the **real** NotificationManager; no test WorkManager was involved. The only edit to the outputs was trimming trailing whitespace and blank lines. The fixture account is test data, and no database copies or credentials are stored here.

## Steps and results (`run.txt`, `evidence-*.json`)

1. **Populate** (`WorkLifecycleFixture`, `-e phmsWorkLifecycle populate`, on a clean install with `POST_NOTIFICATIONS` revoked):
   - An out-of-limit reading is saved through the production service, with no wake-up.
   - A simulated worker claims attempt 1 with a 2-second lease, and its process then ends before posting.
   - Periodic work is registered.
   - Result: `IN_FLIGHT generation=1`.
2. **Opened while denied:** `am start` launches the app (a cold start), which triggers the real wake-up worker through JobScheduler.
   - Result: still `IN_FLIGHT generation=1`, lease expired. It was not reclaimed, so no attempt was spent.
   - Availability is `PERMISSION_DENIED`, and no notification was posted.
   - Periodic work is `ENQUEUED every 15 min`.
3. **Permission restored on resume:** the app is reopened, still denied, then sent Home. `pm grant` is applied, and the already-running app is brought back (`LaunchState: UNKNOWN (0)`, a resume with no cold start).
   - `MainActivity.onResume` triggered recovery. JobScheduler executed `MonitoringDeliveryWorker` 4 times in this run.
   - Result: `COMPLETED generation=2 outcome=POSTED_LOCALLY`, and exactly 1 PHMS notification is shown.
   - The delivery claimed by the dead process was recovered in a later process.
   - Periodic work is still `ENQUEUED every 15 min`.
4. **Verify** (`-e phmsWorkLifecycle verify`):
   - The delivery is generation 2, posted once, under the tag `phms-monitoring:<delivery id>`, with the generic text.
   - The fixture account was then deleted, and reconciliation cancelled its notification. 0 PHMS notifications remain.
5. **Cleanup:** both packages were uninstalled.

## Not covered here (see the instrumented tests instead)

- **Notification taps:** a tap opening only the sign-in flow is covered by `OwnerNotifierAndroidTest.theTapIntentOpensOnlyTheNormalSignInFlow`. A tap while another account is signed in never showing the owner's alert is covered by `NotificationTapSessionTest`.
- **The 15-minute periodic run:** it was not waited for. Its registration is shown above, and its execution is covered by `OwnerNotifierAndroidTest.workManagerExecutesTheRealOneTimeAndPeriodicRequests`, which uses WorkManager's `TestDriver`.
- **Android 8 to 12:** not verified on a device. Only API 37 system images are installed on this machine, so the pre-Android-13 path (no runtime permission) is covered only by JVM rule tests.

## Reproduce

Build this branch's app and androidTest APKs. On an emulator **without** `com.phms.app` installed, run the commands shown in `run.txt`, in order. `WorkLifecycleFixture` is `@ManualOnly`, so Gradle test runs exclude it.
