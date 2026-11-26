# Personal Health Monitoring System (PHMS)

CSE 3310 Fall 2026, Team 13. Android app for multiple local users to record health information, manage medications and receive alerts. Requirements and authoritative schedule are in the signed PHMS SRA; implementation mapping is in `docs/`.

## Current implementation decision

The team selected **Kotlin + Jetpack Compose** and the GitHub repository has this scaffold (`com.phms.app`, minSdk 26). The signed SRA explicitly says **Java**. Obtain instructor/GTA approval and record a formal revision or exception before submission. This README does not override the SRA.

## Documentation reading order

1. [`docs/requirements.md`](docs/requirements.md): signed SRA requirement ID map, 41 requirements.
2. [`docs/engineering.md`](docs/engineering.md): Room schema, DAOs, session, validation and integration contracts.
3. [`docs/techstack.md`](docs/techstack.md): Kotlin/Compose, Room, notifications, security and dependencies.
4. [`docs/phases.md`](docs/phases.md): owners, build order, SRA milestones, checklists.
5. [`docs/sra-change-log.md`](docs/sra-change-log.md): implementation decisions traced to the SRA.
6. [`docs/acceptance-tests.md`](docs/acceptance-tests.md): functional, security and integration acceptance checklist.
7. [`docs/google-drive-backup-setup.md`](docs/google-drive-backup-setup.md): encrypted Google Drive backup setup and limits.

## Local development

Open this repository in Android Studio, allow Gradle to sync, choose an Android 8.0+ emulator, and run the `app` configuration. On macOS/Linux run `sh gradlew assembleDebug testDebugUnitTest lintDebug` and, with an emulator running, `sh gradlew connectedDebugAndroidTest` from the repository root (`gradlew` is not marked executable in Git). Connected tests install and then uninstall `com.phms.app`, which deletes that install's `phms.db`; do not run them on a device whose PHMS data you need.

## Collaboration

`main` is the baseline. Prabin's `feature/registration-login` holds the canonical `PhmsDatabase` (`phms.db`), authentication, the single `SessionManager`, Data Maintenance and the integrated Diet, Notes and Search screens (originally from Isankumar's `diet-notes-search`). Sabik's `feature/database-session` is preserved but not merged; its Vital Signs entities/DAOs and backup protections were ported onto the local `integration/vital-signs-db` branch as Room version 9. Do not add a second Room database or `SessionManager`. Reserve the next Room version with the team before a schema change. Other modules integrate against the agreed entity/DAO contracts in `docs/engineering.md`. Keep requirements and engineering docs aligned with code changes.

Do not commit actual health data, password secrets, local SDK configuration, or device database files. Android automatic platform backup is disabled (`android:allowBackup="false"`), and PHMS excludes its application data, including the database, from Android's standard cloud backup and Android-to-Android transfer mechanisms (exclude-all rules in `res/xml/data_extraction_rules.xml` and `res/xml/backup_rules.xml`). This has not been verified against every manufacturer-specific migration tool, and Android-to-iOS transfer behavior on Android 16 QPR2 (API 36.1) and higher is unresolved. Do not re-enable platform backup. The encrypted, user-initiated Google Drive backup/restore for DM-004/DM-005 (Prabin's `CloudBackupScreen`) is separate, uses the Drive API rather than Android's backup system, and is not affected by these rules; its end-to-end use is not yet verified. See `docs/engineering.md` section 13, item 6.

## Current status

As of November 26, 2026: `main` contains only the Kotlin/Compose scaffold. `feature/registration-login` implements registration, login, recovery, session, doctors, medicine types, editing, export, account deletion, Google Drive backup code, and Diet/Notes/Search on Room version 8. `integration/vital-signs-db` (pushed for review) adds Vital Signs tables as version 9. `feature/vital-signs-ui` (pushed for review) implements Vital Signs VIT-001 to VIT-003 and VIT-004's local limit checking on that schema; VIT-004's Monitoring alert (MON-004 persistence and delivery) is not implemented, only a handoff interface. Monitoring, Medication and Communication are not implemented. Module code and test results must be checked before claiming completion; see `docs/engineering.md` for the latest verification record.
