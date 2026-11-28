# Dose-time interaction check recovery record

Real outputs from one isolated run on the Pixel_7 emulator (`sdk_gphone16k_arm64`, API 37), using the real app start, AlarmManager and WorkManager. The app was this branch's uncommitted working tree; `environment.txt` has its APK hash. The only edit was trimming trailing whitespace. Demonstration data only (PHMS demo interactions v1). The account is fictional, and no database copies or credentials are stored here.

## What it shows (`run.txt`, `evidence-*.json`)

1. **Populate** (`DoseCheckRecoveryFixture`, `-e phmsDoseCheck populate`):
   - Warfarin and Aspirin (demo pair `pdi-1`) are scheduled through the checked MED-002 path, both due in about 45 s. Aspirin is marked **taken before its dose time**.
   - **No alarm is armed**, and the process ends.
   - Both dose-time checks are **PENDING**, and there are 0 dose-time conflict alerts (1 scheduling-time alert exists).
2. **App start after the dose time:** startup recovery (`reconcileQuietly` → `sweepDoseChecks`) runs.
   - Both checks become **CHECKED**.
   - Exactly **1** dose-time conflict alert is recorded, for the Aspirin dose, although that dose was no longer open.
   - The Warfarin dose's check found no *active* conflicting series (Aspirin was taken). This is the documented "active series" rule, a team decision.
3. **Force-stop, then start again:** unchanged, with **1** dose-time alert. Nothing is recorded twice.

## Not covered here

- **A real device reboot.** Boot recovery runs the same sweep and is covered by simulated instrumented tests.
- **The 15-minute periodic worker.** It was not waited for. Its sweep is covered by `DoseTimeCheckTest` through `MonitoringDeliveryWorker`.
- **An unavailable source and alert-write failures.** These are covered by `DoseTimeCheckTest`; the demo source cannot fail on a device.
