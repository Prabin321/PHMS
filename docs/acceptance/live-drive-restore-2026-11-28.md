# Live Google Drive restore verification — 2026-11-28

## Scope
Manually exercised PHMS on a disposable Pixel 7 emulator installation (package `com.phms.app`). Evidence from the tester's local database snapshots, inspected with SQLite while retaining `phms.db`, `phms.db-wal`, and `phms.db-shm`. No personal credentials or measurements are included here.

## Observed results

| Check | Observation |
|---|---|
| Previous test-account login | Rejected; earlier live SQLite snapshot had `users=0` |
| Fresh registration and login | Successful |
| Login after force-stop/relaunch | Successful |
| Fresh database snapshot | `users=1`, `login_logs=2`, `medicine_types=8` |
| Vitals created and listed | Successful |
| Before restore, local SQLite | `users=1`, `login_logs=3`, `vital_signs=2` |
| Google Drive encrypted backup creation | App reported success; backup shown in list |
| Restore confirmation | Displayed data replacement and reminder-pause warning |
| Cloud restore | App reported success |
| After restore, UI | Two Vital Signs records visible |
| After restore, SQLite | `users=1`, `login_logs=4`, `vital_signs=2`, `medicine_types=8` |
| Vitals semantic content comparison | All 2 records match when excluding primary key `id`; missing=0, additional=0 |

The content comparison used a multiset of `userId,type,value1,value2,unit,recordedAt,updatedAt,outOfLimit`, making it independent of row order and excluding database-generated `id`.

## Interpretation and limitations

- The sampled restored health measurements, ownership, timestamps, units and flags matched the pre-restore copy.
- Vital reading `id` values changed. This is **intentional** in `ExpandedBackup.replace`: it inserts readings with `id = 0` and maps old IDs to new ones for monitoring events. Do not report this as an established data-loss bug. ID remapping still merits relationship regression testing.
- The pre-restore SQLite copy was taken **after** the cloud backup was created; equality does not independently prove deleted-record recovery or rollback to a prior point in time.
- Account credentials are excluded from cloud backup by design. The presence of one user record after restore does not establish that the user record was restored from cloud; it may be the already-local account.
- One extra `login_logs` record after restore is consistent with testing activity; login history was not separately checked as a restore payload.
- The tested app commit/branch was not captured. Do not treat this as proof that the most recent PR code has passed live testing.
- The offline `pre-restore.tar` database copy does not include the installation-bound Android Keystore key and is not a full app recovery solution.
- Never clear app data or uninstall to test restore using the only encrypted backup; doing so can lose the decryption key.

## Remaining acceptance tests (disposable emulator data only)

1. Record known pre-backup Vital Signs values and timestamp, back up, then add a **third, distinct** reading; confirm three appear.
2. Restore that backup, confirm only the original two remain and their values/timestamps match. Compare SQLite multiset (exclude `id`) against an immediate snapshot captured at backup time.
3. Repeat with an edited existing reading after backup and verify its original backed-up value returns after restore.
4. With a monitoring alert referencing a vital reading, verify alert reference resolves to the new reading ID after restore; verify no stale delivery work is rearmed.
5. With medication reminders, verify restored reminders stay paused until explicitly resumed, and no stale alarm fires.
6. Verify cross-account restores are rejected without partial writes, and incorrect/corrupt ciphertext is rejected.
7. Test interruption/retry and Google Drive authorization lifecycle on the **actual final build** (PR #20 behavior).
8. Build and run JVM + connected Android regression suite against the exact final integrated commit; record its SHA and results.
9. Independently review all-record backup scope and SRA acceptance; this live test covered only Vital Signs.

## Outcome
**Vital Signs UI/data equality after an app-reported cloud restore: PASS (limited).**
**Complete backup/restore acceptance: PENDING.**

This document is test evidence and a scoped acceptance plan, not a claim that all PHMS features or the final integrated build are fixed.
