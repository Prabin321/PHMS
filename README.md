# Personal Health Monitoring System (PHMS)

Native Android application for organizing personal health records, medications, vital signs and daily health activities.

![Kotlin](https://img.shields.io/badge/Kotlin-Android-7F52FF) ![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-UI-4285F4) ![SQLite](https://img.shields.io/badge/Room-SQLite-003B57) ![Android](https://img.shields.io/badge/Android-API%2026%2B-3DDC84)

## Overview

Developed by Team 13 at The University of Texas at Arlington for CSE 3310, Fall 2026, PHMS brings multiple personal health management workflows into one Android application. The project follows a plan-driven software engineering lifecycle, including requirements, UML modeling, implementation, integration, testing and documentation.

## Features

| Module | Capabilities |
| --- | --- |
| Authentication | Registration, login, recovery, session management |
| Vital signs | Blood pressure, glucose, cholesterol, heart rate, configurable limits |
| Medication | Scheduling, reminders, demonstration interaction checks, taken/missed tracking |
| Diet | Food records, calorie tracking, daily plans, weight |
| Notes | General notes, recipes, diet descriptions, health articles |
| Search | Health records and appointment history |
| Monitoring | Local health alerts and medication notifications |
| Communication | Doctors, emergency contacts, Android communication handoffs, simulated replies |
| Data maintenance | Doctor and medicine-type management, editing, CSV/PDF export, encrypted backup/restore, account deletion |

## Technology and architecture

- Kotlin, Jetpack Compose, Material 3
- Room and SQLite; repositories, entities and DAOs
- WorkManager and Android notifications
- PBKDF2 password hashing and Android Keystore
- Google Drive API for user-initiated encrypted backup
- Gradle, JUnit, Android instrumentation and Compose UI tests

```mermaid
flowchart TD
    UI[Compose screens and navigation] --> Logic[Validation, session and feature logic]
    Logic --> Repo[Repositories and DAOs]
    Repo --> DB[(Room / SQLite)]
    Logic --> Services[Notifications, export, backup and communication]
```

The documented version 11 database snapshot contains 14 application tables and 3 infrastructure tables. Data engineering work includes relational constraints, account-specific isolation, indexing, schema migrations, structured exports and backup/restore validation.

## Individual contributions — Prabin Uprety

Primary ownership: registration and login, and data maintenance. Contributions include account validation, authentication and session workflows, doctor and medicine-type records, editing, export, backup/restore integration, database integrity checks, module integration, interface consistency and final APK verification. Other modules were developed collaboratively by Team 13.

## Getting started

Requirements: Android Studio with Android SDK 37 and an Android 8.0 (API 26) or newer device/emulator.

```bash
git clone https://github.com/Prabin321/PHMS.git
cd PHMS
git checkout feature/registration-login
```

Open the project in Android Studio, sync Gradle and run the app configuration. Register a fictional test account on first launch.

Windows build and unit tests:

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

On macOS/Linux use `sh gradlew` with the same tasks. Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

With a disposable emulator connected, run `:app:connectedDebugAndroidTest` for instrumentation tests. **These tests can uninstall the app and erase local records; never use a device containing data you need.**

## Verification

The academic submission was built from application commit [9eeb42f](https://github.com/Prabin321/PHMS/commit/9eeb42f). The debug APK was successfully installed and manually tested on an emulator, and its identity was checked against the submitted executable. Database restoration checks compared record counts and vital-sign content. These checks do not imply that every requirement or external integration is fully validated.

## Engineering documentation

- [Requirements mapping](docs/requirements.md)
- [Engineering architecture and contracts](docs/engineering.md)
- [Technology stack](docs/techstack.md)
- [Development phases](docs/phases.md)
- [SRA change log](docs/sra-change-log.md)
- [Acceptance tests](docs/acceptance-tests.md)
- [Google Drive backup setup](docs/google-drive-backup-setup.md)

These documents include historical development records; dated implementation status may precede the final integrated build. The original SRA specified Java; the implementation uses Kotlin/Compose. Refer to the change log for traceability rather than assuming formal approval.

## Limitations and privacy

- Doctor replies are simulated; communication handoffs do not prove external delivery.
- Medication interaction data is illustrative, not clinically validated.
- Notification delivery depends on permissions and Android background execution.
- Encrypted cloud restoration depends on configuration and installation-specific key availability; cross-device restoration is not established.
- Do not commit real health records, credentials, device databases or local SDK configuration. Android platform backup is deliberately disabled; do not enable it casually.

## Future work

Health trend visualization, longitudinal analytics, accessibility, clinically validated interaction data and secure multi-device synchronization.

## Team

Prabin Uprety · Sabik Ghimire · Isankumar Ghetiya · Mark Raj

University of Texas at Arlington | CSE 3310 | Team 13 | Fall 2026

**Educational project only.** PHMS is not a clinical diagnostic or treatment tool. Use fictional data for demonstrations.
