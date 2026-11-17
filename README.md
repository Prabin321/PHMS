# Personal Health Monitoring System (PHMS)

CSE 3310 Fall 2026, Team 13. Android app for multiple local users to record health information, manage medications and receive alerts. Requirements and authoritative schedule are in the signed PHMS SRA; implementation mapping is in `docs/`.

## Current implementation decision

The team selected **Kotlin + Jetpack Compose** and the GitHub repository has this scaffold (`com.phms.app`, minSdk 26). The signed SRA explicitly says **Java**. Obtain instructor/GTA approval and record a formal revision or exception before submission. This README does not override the SRA.

## Documentation reading order

1. [`docs/requirements.md`](docs/requirements.md): signed SRA requirement ID map, 41 requirements.
2. [`docs/engineering.md`](docs/engineering.md): Room schema, DAOs, session, validation and integration contracts.
3. [`docs/techstack.md`](docs/techstack.md): Kotlin/Compose, Room, notifications, security and dependencies.
4. [`docs/phases.md`](docs/phases.md): owners, build order, SRA milestones, checklists.

## Local development

Open this repository in Android Studio, allow Gradle to sync, choose an Android 8.0+ emulator, and run the `app` configuration. On macOS/Linux you can try `./gradlew assembleDebug` and `./gradlew testDebugUnitTest` from the repository root. These commands are guidance, not proof of a successful build.

## Collaboration

`main` is the baseline and Prabin has `feature/registration-login`. Proposed foundation branch: `feature/database-session` (Room, session, security and tests), reviewed with Prabin before merging. Do not overwrite the existing Compose registration work. Other modules integrate against the agreed entity/DAO contracts. Keep requirements and engineering docs aligned with code changes.

Do not commit actual health data, password secrets, local SDK configuration, or device database files. Android automatic platform backup is disabled (`android:allowBackup="false"`), and PHMS excludes its application data, including the database, from Android's standard cloud backup and Android-to-Android transfer mechanisms (exclude-all rules in `res/xml/data_extraction_rules.xml` and `res/xml/backup_rules.xml`). This has not been verified against every manufacturer-specific migration tool, and Android-to-iOS transfer behavior on Android 16 QPR2 (API 36.1) and higher is unresolved. Do not re-enable platform backup. The encrypted, user-initiated backup/restore required by DM-004/DM-005 is a separate feature and is not yet implemented. See `docs/engineering.md` section 13, item 6.

## Current status

As of the November 10 repository review, `main` contains a Kotlin/Compose scaffold, and the registration branch contains a UI prototype. Room/session and health modules are not yet verified as implemented. Module code and test results must be checked in GitHub before claiming completion.
