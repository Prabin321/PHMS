# v10 → proposed v11 upgrade verification record

Real outputs from one isolated run on 2026-11-27 (UTC 06:20), on the Pixel_7 emulator (`sdk_gphone16k_arm64`, API 37). Every other file in this folder was written by that run. The only edits were trimming trailing whitespace and blank lines. The test accounts and passwords are fixture data. No database files, credential bytes or local configuration are stored here.

**Versions 10 and 11 are PROPOSED and provisional.** v10 is Monitoring; v11 is Mark's Medication and Communication. This record shows that the current `MIGRATION_10_11` upgrades a real v10 install without data loss. It does not reserve either number, which Prabin still has to confirm.

## What was run

| Item | Value | Source |
| --- | --- | --- |
| Original v10 code | `165c14ee4084e5b0feb4fabfb6cb08d2846e4d61`: Monitoring Phase 2C, Room v10, no `care_records` | `environment.txt` |
| Build tree | `git archive 165c14e`, with `app/src/main` content hash equal to the commit (`06e3e9ef…`) | `environment.txt` |
| Test sources in that tree | Only `upgrade/UpgradeFixturePopulateTest.kt` (shared helpers) and `upgrade/UpgradeV10PopulateTest.kt` | `environment.txt` |
| v10 identity hash | `86cc165fcb9128ede5e2279f137cb260`, written by the unmodified v10 app; the `10.json` from that build is byte-identical to the committed one | `evidence-v10.json` |
| v11 identity hash | `9f3d93bfa8e0ccfa66e3f88f7d50d2a1` (`11.json`) | `evidence-v11.json` |
| v11 app | `integration/monitoring-medication`, uncommitted integration fixes over `6dedc3a` | `environment.txt` |
| Prior install | `com.phms.app` was not installed; the script refuses to start otherwise | `environment.txt` |

## Steps and results

1. **`1-populate-v10.txt`: `OK (1 test)`.** The v10 app's own production classes filled all 13 v10 tables for two accounts:
   - accounts, a login history, doctors, private medicine types, diet, weight and notes;
   - vitals with custom limits, where out-of-limit readings recorded 3 alerts and 3 owner deliveries;
   - one of Alice's alerts marked seen;
   - Bob's delivery claimed and completed as `POSTED_LOCALLY`, without a real notification.

   It also recorded the SHA-256 of every row (`58d6c190…`).
2. **`2-upgrade-verify-v11.txt`: `OK (1 test)`** after `adb install -r` (no uninstall, no data deletion). The test asserted:
   - before opening, the file was still the untouched v10 database;
   - after `PhmsDatabase.get()`: version 11 with the `11.json` identity hash;
   - every row of all 13 v10 tables unchanged (same SHA-256) and every v10 definition unchanged;
   - only `care_records` and `index_care_records_userId` added, `care_records` empty, `foreign_key_check` clean;
   - both accounts sign in with their original passwords;
   - Alice's 3 readings and her custom heart-rate limit are served by the v11 classes;
   - her 2 alerts are shown, 1 of them seen;
   - Bob's delivery is still `COMPLETED / POSTED_LOCALLY`;
   - on the upgraded file, a new dose recorded as missed creates a MON-003 alert atomically, so Alice has 3 alerts;
   - deleting Bob removes his vitals, limits, alerts, deliveries, care records and other data, while Alice keeps hers, with no orphan deliveries.
3. **`3-cleanup.txt`:** both packages uninstalled.

## Reproduce

1. Build `165c14e` from `git archive`, with only the two fixture files above in its androidTest.
2. Build this branch.
3. On an emulator **without** `com.phms.app` installed, run the commands at the top of each `*.txt` file in order.

## Not covered

- Real user devices and large databases; migration time was not measured.
- Any later renumbering of v10 or v11, which would require this run to be repeated.
