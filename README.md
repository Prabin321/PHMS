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

Do not commit actual health data, password secrets, local SDK configuration, or device database files. The current Android manifest enables automatic backup; configure health-data exclusions or disable automatic backup before storing sensitive records.

## Current status

As of the November 10 repository review, `main` contains a Kotlin/Compose scaffold, and the registration branch contains a UI prototype. Room/session and health modules are not yet verified as implemented. Module code and test results must be checked in GitHub before claiming completion.
