# Medication reminder scheduling-recovery record

Real outputs from one isolated run on the Pixel_7 emulator (`sdk_gphone16k_arm64`, API 37), using the **real** AlarmManager, NotificationManager and WorkManager. The app was this branch's uncommitted working tree (`environment.txt` has its APK hash). The only edit was trimming trailing whitespace. The fixture account is test data, and no database copies or credentials are stored here.

## What it shows (`run.txt`, `evidence-*.json`)

1. **Commit without an alarm** (`MedicationRecoveryFixture`, `-e phmsMedicationRecovery populate`):
   - A dose about 90 s ahead is committed through the production `MedicationRepository`, and the process then ends **without arming any alarm**, simulating the gap between the database commit and AlarmManager.
   - Pending PHMS reminder alarms: **0**.
2. **Startup reconciliation:** launching the app re-arms the dose from Room. Pending alarms: **1**.
3. **Idempotent:** launching again leaves exactly **1** pending alarm.
4. **Force-stop:** `am force-stop` makes Android remove the app's alarms (**0**). The next launch recovers the dose again (**1**).
5. **Firing:** with the app in the background, the real alarm fires at the dose time and the generic reminder is posted.
   - 1 PHMS reminder notification is shown.
   - The dose is still `Recorded`, with **1 accepted reminder** and no open reservation.
   - The next reminder is armed (**1** pending alarm).

**How alarms were counted:** only *pending* alarms whose tag is `MedicationReminderReceiver`. An earlier count also matched `dumpsys alarm`'s history lines; a probe of the full entries confirmed that no duplicate pending alarm ever existed.

## Not covered here

- **A real device reboot.** Reboot recovery (`BOOT_COMPLETED` → `rearmAll`) is covered only by simulated instrumented tests (`MedicationMonitoringTest`), not by rebooting a device.
- **The periodic background re-arm.** It runs inside the 15-minute WorkManager job and is covered by `MedicationMonitoringTest.thePeriodicWorkerReArmsDosesWithoutAnyScreenOrSession`; the 15-minute firing itself was not waited for on the device.
- **Android 8 to 12.** Only API 37 images are available here.
