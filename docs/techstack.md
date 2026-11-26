# Tech Stack

**Project:** Personal Health Monitoring System (PHMS) · CSE 3310 Fall 2026 · Team 13
**Status:** Team implementation stack updated November 10, 2026; Kotlin/Compose differs from the signed SRA Java requirement and requires course approval
**Team:** 4 developers (Sabik Ghimire, Isankumar Ghetiya, Prabin Uprety, Mark Raj)

> **Compliance note:** The signed PHMS SRA specifies **Java**. The team chose **Kotlin + Jetpack Compose** after the SRA, and the cloned GitHub repository already uses Kotlin/Compose. This technical document follows the team decision; it does **not** amend the signed SRA. Ask the instructor/GTA to approve the deviation.

PHMS is **one Android app that keeps all data on the device**. There is no backend server, no web frontend, and no hosted database. The only time the app touches the outside world is when it opens the phone's dialer, SMS, or e-mail apps, sends an alert text, or saves a backup file.

## Confirmed technologies

| Area | Choice | Role |
| --- | --- | --- |
| IDE | **Android Studio (latest stable)** | Build, run, debug, emulator (SRA 5.1) |
| Language | **Kotlin** | Team choice for application code; SRA Java exception pending approval |
| Build | **Gradle Kotlin DSL** (`.gradle.kts`) + version catalog | Matches the existing `Prabin321/PHMS` repository |
| Platform | **Android 8.0+ (minSdk 26)**, targetSdk = latest stable | SRA 5.1, required for `java.util.Base64` and notification channels |
| Run target | **Standard Android Studio emulator** (Pixel device, Google Play image) | Instructor and GTA run the app here (SRA 6.2) |
| UI | **Jetpack Compose + Material 3** | Screens, forms, lists; existing `MainActivity.kt` is the Compose host |
| Database | **SQLite via Room** (latest stable 2.x) | On-device storage (SRA System Objective 2). Room is Google's official SQLite library |
| UI data updates | **Kotlin Coroutines + Flow** (ViewModel/state collection) | Observe Room queries and render Compose state without blocking the main thread |
| Reminders | **AlarmManager** (exact alarms) + **NotificationManager** (channels) | Medicine reminders, repeats, missed-dose alerts (MED-003, MED-005) |
| Background checks | **WorkManager** | Periodic monitoring checks (MON-001) |
| Restart safety | **BroadcastReceiver** for `BOOT_COMPLETED` | Re-schedule alarms after the phone restarts |
| Password security | **PBKDF2WithHmacSHA256** (JVM `javax.crypto`, callable from Kotlin) | Salted password and security-answer hashes (System Objective 6) |
| Backup encryption | **AES-GCM** (`javax.crypto`) with a key held in the **Android Keystore** | Encrypted backups (DM-004) |
| Backup location | **Google Drive API `appDataFolder`** with Google Identity authorization (implemented by Prabin; replaces the earlier Storage Access Framework proposal) | Encrypted, user-initiated cloud backup and restore (System Objective 5). See `google-drive-backup-setup.md`; end-to-end Drive use is not yet verified |
| Calls, texts, e-mail | **Implicit Intents** (`ACTION_DIAL`, `ACTION_SENDTO` with `smsto:` and `mailto:`) | COMM-001, COMM-003, COMM-004 |
| Automatic alert texts | **SmsManager** | COMM-005 alerts to designees. Works emulator to emulator |
| Export | Kotlin CSV writer; **`android.graphics.pdf.PdfDocument`** for **PDF**; **FileProvider** + share sheet | DM-006 |
| Unit tests | **JUnit 4** | Pure Kotlin logic (validators, hashing, limits, conflicts, calories) |
| Database tests | **Room in-memory database** + AndroidX Test | DAO and multi-user isolation tests |
| UI tests | **Compose UI Test** (recommended), Espresso optional for host/integration | Screen flows if time allows |
| Debugging | **Logcat** + **App Inspection > Database Inspector** | Logs and live view of tables |
| Version control | **Git + one GitHub repository** | Shared code and docs (SRA 5.1) |
| UML | **StarUML** | Diagrams (SRA 5.1) |
| Dev assistants | **Claude Code** (implementation) + **ChatGPT / Codex** (review) | Help build, review, debug, document |

## Dependencies to add during the foundation PR

The current GitHub scaffold already has Kotlin, Compose, Material 3, and Gradle Kotlin DSL, but does **not** yet declare Room or session/data-layer dependencies. Add and version-pin compatible releases of `androidx.room:room-runtime`, `androidx.room:room-ktx`, `androidx.room:room-compiler` (via **KSP**, after matching KSP to the actual Kotlin Gradle plugin), `kotlinx-coroutines-android`, and AndroidX lifecycle/ViewModel Compose integration as necessary. Choose exact versions while editing the existing version catalog and verify Gradle sync/build; do not guess a KSP version. `Navigation Compose` is optional until the team approves routes.

Do not replace the existing Kotlin/Compose Gradle setup with an unrelated sample build.

## Android permissions

| Permission | Why |
| --- | --- |
| `POST_NOTIFICATIONS` | Show reminders on Android 13+ (runtime permission, must be requested) |
| `SCHEDULE_EXACT_ALARM` or `USE_EXACT_ALARM` | Exact reminder times on Android 12+ |
| `RECEIVE_BOOT_COMPLETED` | Re-schedule alarms after restart |
| `SEND_SMS` | Automatic alert texts to designees (COMM-005). Runtime permission |

No `INTERNET` permission is needed by the app itself. Location permissions are **not** used (GPS is out of scope).

## Decide later

| Area | Status | Recommended default |
| --- | --- | --- |
| Screen navigation | **Compose selected; routing details still open** | Prefer one `MainActivity` host with screen destinations and guarded navigation; approve choice of Navigation Compose dependency first |
| Charts (vitals, weight) | **Decide later** | Skip. Requirements only need summaries. If added: MPAndroidChart (record in `reuse-log.md`) |
| COMM-002 receive doctor reply | **Decide before building Communication** | App cannot read an e-mail inbox. User records the reply in the app ("Add reply"), which is saved, notified, and marked read when opened |
| COMM-005 e-mail alerts | **Decide before building Monitoring** | Texts sent automatically by SmsManager; e-mail alerts open the mail app pre-filled for the user to send (no server means no automatic e-mail) |
| Recommended health articles (NOTE-004) | **Decide later** | Small seeded list stored in the database |

Do not silently substitute a different library or approach for any item above. Record the decision in `engineering.md` section 11 first.

## Architecture

```text
Android device
 └── PHMS app (Kotlin)
      ├── UI: Jetpack Compose + Material 3 in Activity host
      ├── logic/        pure Kotlin rules (validation, hashing, limits, conflicts)
      ├── session/      logged-in user + 10 min auto logout
      ├── reminders/    AlarmManager, notifications, WorkManager, boot receiver
      ├── comms/        dialer / SMS / e-mail intents, SmsManager alerts
      ├── backup/       AES-GCM backup, restore, CSV/PDF export
      └── data/         Room entities + DAOs
            └── SQLite database file (phms.db) on the device
```

## Repository layout

```text
PHMS/
├── app/                      # the Android app module
│   └── src/
│       ├── main/java/com/phms/app/
│       ├── main/res/
│       ├── test/             # JUnit tests (no emulator)
│       └── androidTest/      # Room / Espresso tests (emulator)
├── docs/
│   ├── requirements.md
│   ├── techstack.md          # THIS FILE
│   ├── engineering.md
│   ├── phases.md
│   ├── design.md
│   ├── testplan.md
│   ├── user-manual.md
│   └── reuse-log.md
├── CLAUDE.md
├── AGENTS.md                 # optional, rules for Codex reviews
├── README.md
└── .gitignore
```

Full package layout is in `engineering.md` section 2.

## Development rules

1. **Kotlin + Compose** for all new app screens and shared modules. Preserve and integrate the existing teammate Compose code. This is a team decision pending SRA/instructor approval.
2. **No backend, no Firebase, no cloud database.** All data lives in the on-device SQLite database.
3. **Every query for user data filters by the logged-in user's id.** Several users can share one device (SRA 6.1).
4. **Never touch the database on the main thread.** Use Room suspend DAOs, coroutines, and `Flow` through repositories.
5. **Never store passwords or security answers in plain text.**
6. Every feature, test, and commit references its **requirement ID** (e.g. `MED-003`).
7. Every third-party library or copied code snippet goes in `docs/reuse-log.md` (course requirement).
8. Keep the app runnable on a fresh emulator with only the steps in `README.md`.

## Backup and session safety

The current GitHub manifest enables Android automatic backup. Before health data is stored, disable or explicitly exclude sensitive Room/prefs files from the platform backup; the signed requirement for encrypted, user-controlled backup is a separate DM-004/DM-005 feature. Persist registered users with salted password hashes in Room, but keep the **authenticated session in process memory only** so cold start returns to Login. Background medication workers obtain the record owner from Room and are independent of the foreground session.

## Out of scope for this stack

No backend server, REST API, Firebase, Supabase, cloud database, Google Sign-In, Google Drive API, push notification service, GPS/location, wearables, hospital or pharmacy systems, iOS, or web version.

See [`requirements.md`](./requirements.md) for what to build and [`engineering.md`](./engineering.md) for how to build it.
