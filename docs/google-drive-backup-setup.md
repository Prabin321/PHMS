# PHMS Google Drive encrypted cloud backup setup

**Scope:** SRA §4.9/004–005. This implementation uses Google Identity Services on Android and Google Drive v3's hidden `appDataFolder`. The app encrypts the Room-v8 account snapshot on-device using a non-exportable Android Keystore AES-256-GCM key before requesting any upload.

## One-time Google Cloud setup (required before backup works)

1. Create or select a Google Cloud project and enable **Google Drive API**.
2. Configure Google Auth Platform / OAuth consent. For a testing application, add a **disposable Google test account** as an allowed test user. Set a suitable app name and necessary authorization data.
3. Create an **Android OAuth client** for package name `com.phms.app`. Use the SHA-1 signing certificate fingerprint of the **exact installed APK**. On the team development machine, run `./gradlew :app:signingReport` (PowerShell: `.\gradlew.bat :app:signingReport`) and select the `debug` SHA-1 for emulator tests. A release or another teammate's signing certificate needs its own matching configuration. Do not commit secrets, signing passwords or access tokens.
4. If OAuth setup requires an additional linked web client, configure it in Cloud Console; PHMS does not request offline access or store a client secret.
5. Build/install PHMS on a Google Play services emulator with a Google account eligible for the consent screen, then sign in to a **disposable PHMS account**.
6. Go to **Settings → Encrypted Cloud Backup & Restore → Back up now**. Approve Google's `https://www.googleapis.com/auth/drive.appdata` access for the selected Google account. The access token stays in memory; it is never saved in Room, preferences, or the backup.
7. Confirm a verified backup timestamp appears **only after the upload completes and the downloaded ciphertext exactly matches what was uploaded**. Under **Find available backups**, select a test backup and confirm restore. Cancel must leave local data unchanged.
8. Test wrong Google account, no network, revoked permission, wrong/corrupt ciphertext, deleted installation key, expired PHMS session, and restore transaction failure using disposable test data.

## Design and limitations

- **Private Drive location:** Google Drive `appDataFolder`, not ordinary My Drive, not visible in Drive UI. Only this OAuth application can enumerate its files. Filename format `phms-<localUserId>-<timestamp>.phmsbak` is not medical data. An installation can have multiple encrypted backups.
- **Upload verification:** resumable upload creates a remote file; the app downloads the file and compares bytes with the encrypted upload. A failed upload, download, mismatch or network error does not update last-backup timestamp. Retry and Cancel are available after failure.
- **Restore:** the user selects a real Drive file and confirms the destructive replacement. The client downloads the ciphertext; Android Keystore AES-GCM validates the version/header/owner/tag. Room snapshot version 2 validates account identity and row relationships before applying one atomic transaction to the current owner's deployed tables.
- **Included local Room-v8 tables:** Doctors, private Medicine Types, Food, Daily Plans, Weight, Notes and Note Details. Local credential hash/salt/security-answer material is never serialized. Shared global starter Medicine Types are not owned by the account and are not in the user backup.
- **Installation-bound key:** The Android Keystore key cannot be exported. A backup is readable only while the same installation keeps that key. Uninstall, reinstall, new device or Keystore reset may permanently prevent recovery. **Cross-device recovery is NOT supported**. The end-to-end flow must be tested on a device using the correct OAuth client before marking Backup/Restore verified.
- **Missing teammate modules:** Vital Signs, Medication records/doses, Appointments, Emergency Contacts and Communication messages are not integrated into the current Room schema, so they are not included. Future schema integrations must extend the snapshot and bump its schema version. Do not claim full-data backup until their integrations are complete.
- **Remote deletion policy:** local Delete Account removes local owner data; existing encrypted remote Drive backups remain. This retention policy requires explicit team/client approval before reporting remote deletion as complete. Do not imply local Delete Account erases remote copies.
- **Verification status:** OAuth, network, and cloud API have not been run in the assistant environment. No real Drive upload/list/restore is claimed successful yet. Tests must be performed with a configured Google Cloud project and disposable credentials.

## Official reference

- https://developer.android.com/identity/authorization
- https://developers.google.com/workspace/drive/api/guides/appdata
- https://developers.google.com/workspace/drive/api/guides/manage-uploads


## Proposed Room-v11 snapshot v3 on fix/pr8-complete-backup-coverage (unverified)

The integration review revealed that the prior snapshot format (v2) covered only v8 records.
The v3 snapshot now includes the complete current Room v11 owner-owned storage:
Doctors, owned Medicine Types, Foods, Daily Plans, Weights, Notes and Note Details,
Vital Signs, Vital Limits, Monitoring Alerts, Alert Deliveries (through owner alerts),
and Care Records (Medication schedules/dose history, Communication, Emergency Contacts).
Account credentials and other accounts are excluded.

Restore parses and validates the expanded owner-scoped data before deleting existing rows;
the expanded records and legacy records are replaced in the same Room transaction.
Rollback on constraint, parse, or session failure is required. The encrypted envelope itself
still uses the same Android Keystore AES-GCM codec.

**Backwards compatibility:** An old incomplete snapshot (v2) is deliberately not restorable
by the new v3 decoder. Accepting v2 as a full restore would erase v9-v11 records.
Implement a separately reviewed selective/legacy restore flow before offering migration of
historical v2 backups. Do not suggest the legacy encrypted backups were deleted or corrupted.

**Important operational caveat:** A restored Monitoring delivery may be pending, in-flight,
or complete relative to the capture time; future reminder/work scheduling, lease handling,
and idempotency must be reviewed and tested before restoring this data on a real account.
For now, use disposable accounts and do not claim verified end-to-end restore.
