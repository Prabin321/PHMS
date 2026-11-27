# v9 → proposed v10 upgrade verification record

Real outputs from one isolated run on 2026-11-27 (UTC 02:20), Pixel_7 emulator (`sdk_gphone16k_arm64`, API 37). Every other file in this folder was written by that run. The only edits were trimming trailing blank lines and trailing spaces, for Git whitespace checks. Test accounts and passwords are fixture data. No database files, credential bytes or local configuration are stored here.

**Version 10 is PROPOSED and provisional.** This record shows that the current `MIGRATION_9_10` upgrades a real v9 install without data loss. It does not reserve the number 10, which still has to be coordinated with Prabin and Mark.

## What was run

| Item | Value | Source |
| --- | --- | --- |
| Original v9 code | `5a8158019db54d58c9b70f9138a4677f5a7ff6c5` (Room v9: accounts, Data Maintenance, Diet/Notes and Vital Signs; no Monitoring tables) | `environment.txt` |
| Build tree | `git archive 5a81580`, with `app/src/main` content hash equal to the commit (`1a6ce717…`) | `environment.txt` |
| Test sources in that tree | Only the two fixture files: `upgrade/UpgradeFixturePopulateTest.kt` (shared helpers) and `upgrade/UpgradeV9PopulateTest.kt` | `environment.txt` |
| v9 Room identity hash | `cbe9256e3b47e4dff548b7ebe481dd9a`, written into `phms.db` by the unmodified v9 app; `9.json` from that build is byte-identical to the committed one | `evidence-v9.json`, `environment.txt` |
| Proposed v10 identity hash | `86cc165fcb9128ede5e2279f137cb260` (`10.json`, with `alert_deliveries` holding no `userId` column) | `evidence-v10.json` |
| v10 app | This branch's uncommitted working tree over `5a81580` | `environment.txt` |
| Prior install | `com.phms.app` and `com.phms.app.test` were not installed; the script refuses to start otherwise | `environment.txt` |

## Steps and results

1. **`1-populate-v9.txt`:** installed the `5a81580` app and its fixture test APK, then ran `UpgradeV9PopulateTest` with `-e phmsUpgradeFixture populate-v9`: `OK (1 test)`.
   - The v9 app's own production classes created its real `phms.db`: `UserRepository`, `LoginService`, `RecoveryService`, `DoctorRepository`, `MedicineTypeRepository`, `HealthStore`, and `VitalSignsService` over `VitalSignsRepository` with a `SessionBinding`. The fixture refuses to run if `phms.db` already exists.
   - All eleven v9 tables hold rows for two accounts. `evidence-v9.json` records the counts: 2 users, 2 login logs, 2 doctors, 10 medicine types, 2 food, 1 daily plan, 1 weight, 2 notes, 1 note detail, 6 vital readings and 3 custom limits.
   - The vitals include in-limit and out-of-limit readings, a blood-pressure pair, an edited reading (nonzero `updatedAt`), and custom heart-rate, blood-pressure and glucose limits.
   - It also records 32-byte password and answer hashes, a phone extension, failed-login and recovery counters, the SHA-256 of every row (`27a18380…`), and the SHA-256 of every v9 table and index definition (`ee2d2297…`).
2. **`2-upgrade-verify-v10.txt`:** ran `adb install -r` of the v10 app and test APKs, with no uninstall and no data deletion, then `UpgradeV10VerifyTest` with `-e phmsUpgradeFixture verify-v10`: `OK (1 test)`. `evidence-v10.json` is written only after every assertion has passed. The test asserts:
   - Before opening, the file is still the untouched v9 database (identical snapshot).
   - After `PhmsDatabase.get()`, the database is version 10 with the `10.json` identity hash.
   - Every row of all eleven v9 tables is unchanged (same SHA-256, `27a18380…`): IDs, credential BLOBs, readings, limits, counters and relationships.
   - Every v9 table and index definition is unchanged.
   - Exactly seven objects were added: `alerts`, `alert_deliveries` and their five indexes. Both tables are empty after migration (no retroactive alerts), and `foreign_key_check` is clean.
   - Alice and Bob both sign in with their original passwords.
   - The v10 production classes serve the vitals and custom limits: Alice has 4 readings with custom heart-rate and blood-pressure limits; Bob has 2 readings with a custom glucose limit.
   - On the upgraded file, a new out-of-limit reading records one alert with one owner delivery in its transaction.
   - After Bob also has a v10 alert, deleting Bob's account removes his vitals, limits, alerts and deliveries (users → alerts → alert_deliveries). Alice keeps 5 readings, 2 limits, 1 alert and 1 delivery, there are no orphan deliveries, and `foreign_key_check` is clean.
3. **`3-cleanup.txt`:** uninstalled the fixture app and test app.

## Reproduce

1. Build `5a81580` from `git archive`. Its androidTest should contain only the two fixture files above, copied from this branch.
2. Build this branch.
3. On a device or emulator **without** `com.phms.app` installed, run the commands at the top of each `*.txt` file in order.

Gradle's `connectedDebugAndroidTest` excludes `com.phms.app.upgrade`, so normal test runs never touch `phms.db` this way.

## Not covered

- Installs that have been running v9 for a long time, or that hold very large tables. Migration time was not measured.
- Real user devices. This was one emulator run with fixture accounts.
- Any later renumbering of v10. If the version number changes during coordination, this run must be repeated.
