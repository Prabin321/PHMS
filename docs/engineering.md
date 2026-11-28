# Engineering: Database Schema, Project Structure & Module Contracts

**Project:** Personal Health Monitoring System (PHMS) · CSE 3310 Fall 2026 · Team 13
**Status:** Implementation contract for Increment 3 (Design and Implementation), updated November 10, 2026; Kotlin/Compose decision recorded
**Source of scope:** SRA Increment 2 v1.0 (`requirements.md`). Requirement IDs (e.g. `REG-002`) refer to that file.

> **Purpose:** This is the shared build reference for all four developers and for AI assistants. When a table, field, screen, or rule changes, **update this file first**, then the code. Scope comes from `requirements.md`; dependencies from `techstack.md`; build order from `phases.md`; visuals from `design.md`.
>
> **Status of code:** This document describes what the code **should** be. It does not mean the code exists yet. An earlier scaffold (`phms-db.zip`) was written before the final SRA and **does not match this contract**; regenerate from this file instead of copying it.
>
> **Items marked "(team to confirm)"** are recommended defaults the SRA does not specify. Confirm or change them in section 11.
>
> **SRA deviation requiring approval:** The signed Increment 2 SRA specifies **Java**. The team has since selected **Kotlin + Jetpack Compose** and the existing GitHub repository uses that stack. This document describes the team-selected implementation, **not an amendment to the signed SRA**. Obtain instructor/GTA approval and record the formal revision before claiming compliance with the Java requirement. See section 11.

## 1. Architecture

| Area | Implementation |
| --- | --- |
| App | Single Android app module, **Kotlin**, minSdk 26, package `com.phms.app`; Kotlin Gradle DSL |
| UI | **Jetpack Compose + Material 3**, existing `ComponentActivity` host; navigation library and exact route design require team approval |
| Storage | SQLite through **Room**; one database file `phms.db` per device holding every registered user |
| Users | Multiple users per device; each sees only their own data (SRA 6.1) |
| Background | AlarmManager for exact dose times; WorkManager for periodic checks; boot receiver to re-schedule |
| Network | None required. Communication goes through the phone's own apps or SmsManager |

```mermaid
flowchart LR
    UI[Compose screens + Activity host] --> LOGIC[logic/ pure Kotlin rules]
    UI --> SESSION[session/ SessionManager]
    UI --> DAO[data/ Room DAOs]
    LOGIC --> DAO
    REM[reminders/ alarms + workers] --> DAO
    REM --> NOTIF[Android notifications]
    REM --> COMMS[comms/ intents + SmsManager]
    UI --> COMMS
    UI --> BACKUP[backup/ AES backup, CSV/PDF export]
    BACKUP --> DAO
    DAO --> DB[(SQLite phms.db)]
```

**Layer rules**
- `logic/` is **pure Kotlin** where practical: no Android imports or database access in validators, limit checks, conflict checks, dose scheduling, and calorie calculations. The password hasher uses JVM cryptography. Keep domain logic unit-testable with JUnit.
- Compose screens collect input and display state; ViewModels/repositories coordinate validation and Room access using coroutines. The existing Activity hosts Compose. **Do not put business rules inside composables or the Activity**.
- DAOs only read and write. No calculations in DAOs or entities.

## 2. Project Structure

This is the **target structure**, not a claim that each file exists. The GitHub `main` branch currently contains `MainActivity.kt`, a Compose theme, and Gradle scaffolding; `feature/registration-login` additionally contains Prabin's `RegistrationScreen.kt`. Reuse those files instead of creating an unrelated app.

```text
app/src/main/java/com/phms/app/
├── MainActivity.kt                  # existing Compose host; add session-aware navigation
├── PhmsApplication.kt               # notification channels and WorkManager startup (planned)
├── data/
│   ├── AppDatabase.kt               # Room database, versioning and seed logic
│   ├── entity/                      # Room entities for section 3's tables
│   ├── dao/                         # user-scoped Room DAOs
│   └── repository/                  # suspend/Flow data access facade
├── logic/                           # testable Kotlin domain rules
│   ├── PasswordHasher.kt            # PBKDF2 hash + verify (passwords, answers)
│   ├── RegistrationValidator.kt     # REG-001
│   ├── VitalValidator.kt            # VIT-002
│   ├── VitalLimitChecker.kt         # VIT-004, MON-004
│   ├── InteractionChecker.kt        # MED-002, MON-002
│   ├── DoseScheduler.kt             # dose scheduling
│   ├── CalorieCalculator.kt         # DIET-002, DIET-003
│   └── WeightSummary.kt             # DIET-004
├── session/
│   └── SessionManager.kt            # session state, logout, inactivity checking
├── reminders/
│   ├── AlarmScheduler.kt
│   ├── DoseAlarmReceiver.kt
│   ├── MonitoringWorker.kt
│   ├── BootReceiver.kt
│   └── NotificationHelper.kt
├── comms/
│   ├── CommunicationHelper.kt
│   └── AlertSender.kt
├── backup/
│   ├── BackupManager.kt
│   └── Exporter.kt
└── ui/
    ├── auth/        # integrate Prabin's existing RegistrationScreen.kt
    ├── dashboard/   # DashboardScreen.kt
    ├── vitals/      # VitalListScreen.kt, VitalEditScreen.kt, VitalLimitsScreen.kt
    ├── medication/  # Medication screens
    ├── diet/        # Diet screens
    ├── notes/       # Notes screens
    ├── search/      # SearchScreen.kt
    ├── comms/       # Message/Contact screens
    ├── maintenance/ # Data maintenance screens
    └── theme/       # existing ui/theme Compose theme, do not duplicate

app/src/test/java/...         JUnit tests for domain logic
app/src/androidTest/java/...  Room in-memory tests and Compose UI tests
```

**Conventions**
- Package `com.phms.app`. Kotlin classes `PascalCase`, functions/variables `camelCase`; Compose screen functions `PascalCase` and named `*Screen`.
- Reference the implementing requirement in nearby comments or tests (for example `// MED-003`). Do not treat comments as proof that a requirement passes.
- User-facing text should use Android string resources when reusable or localized; keep error wording aligned with section 6.
- Dates/times continue to be stored as `Long` epoch milliseconds and formatted for the user's local time zone.
- Use Room `suspend` functions for one-off DAO operations and `Flow` for observable queries; call through repositories from coroutine scopes or ViewModels. Never query Room on the main thread.
- Do not add new Compose navigation libraries or change `MainActivity.kt` without discussing the shared route contract with Prabin.

## 3. Database Schema (Room)

### 3.1 Relationships

```mermaid
erDiagram
    USER ||--o{ LOGIN_LOG : has
    USER ||--o{ DOCTOR : saves
    USER ||--o{ APPOINTMENT : has
    USER ||--o{ EMERGENCY_CONTACT : has
    USER ||--o{ VITAL_SIGN : records
    USER ||--o{ VITAL_LIMIT : sets
    USER ||--o{ MEDICATION : takes
    MEDICATION ||--o{ DOSE_EVENT : schedules
    USER ||--o{ FOOD_ENTRY : logs
    USER ||--o| DIET_SETTINGS : has
    USER ||--o{ CALORIE_BURN : logs
    USER ||--o{ WEIGHT_ENTRY : logs
    USER ||--o{ NOTE : writes
    NOTE ||--o| RECIPE : details
    NOTE ||--o| DIET_DESCRIPTION : details
    NOTE ||--o| HEALTH_ARTICLE : details
    USER ||--o{ MESSAGE : sends
    USER ||--o{ ALERT : receives
    DOCTOR ||--o{ APPOINTMENT : with
    MEDICINE_TYPE ||--o{ MEDICATION : names
```

All user-owned tables have `userId` with a foreign key to `users.id` and **`onDelete = CASCADE`**, so DM-007 (Delete Account) removes everything for that user and nothing for anyone else. Every user-owned table gets an index on `userId`.

### 3.2 Tables

#### `users` (REG-001 to REG-004)
| Field | Type | Notes |
| --- | --- | --- |
| `id` | long PK auto | Internal id used as `userId` everywhere |
| `loginId` | String, **unique** | The "User ID": 8+ chars, letters and digits only. Display value preserves capitalization. Independently indexed normalized key |
| `firstName`, `lastName` | String | Required |
| `email` | String, **unique** | Required; login also accepts e-mail (REG-002). Display value preserves capitalization. Independently indexed normalized key |
| `phoneRegion`, `phoneDialingCode`, `phoneText` | String | Selected region, its dialing code, and a canonical E.164 number for new saves |
| `passwordHash`, `passwordSalt` | String | PBKDF2, binary hash and salt. **Never** plain text |
| `securityQuestion` | String | Chosen from a fixed list in `strings.xml` |
| `securityAnswerHash`, `securityAnswerSalt` | String | Answer is trimmed and lowercased with `Locale.ROOT`, then hashed |
| `gender` | String | |
| `age` | int | Must be 18 or older (SRA assumption) |
| `weightLbs`, `heightIn` | double | |
| `failedLoginCount` | int | REG-002, reset to 0 on success or password reset |
| `failedResetCount` | int | REG-003 |
| `resetLockedUntil` | long | 0 = not locked (REG-003 "lock after 3 tries") |
| `lastBackupAt` | long | 0 = never (DM-004) |
| `createdAt` | long | |

Doctor name, visit dates, and annual checkup date from registration are saved as rows in `doctors` and `appointments`, not as columns here.

#### `login_logs` (REG-002 post-condition)
`id`, `userId`, `loggedInAt` (long). Insert only.

#### `doctors` (REG-001 personal info, DM-001, DM-003)
`id`, `userId`, `name` (required), `specialty` (optional), `phone`, `email`.

**DM-001 validation decision.** SRA §4.9/001 lists doctor name, phone, and e-mail as collected fields and expects the saved doctor to be available to Communication. The engineering contract requires a nonblank name and at least one nonblank contact method (phone or e-mail). The SRA leaves that minimum unspecified. For a supplied phone number, the Add Doctor form uses the shared country selector and region-aware validation. Email can still satisfy the contact requirement on its own. As a user-requested validation enhancement, Add Doctor checks the basic format of any supplied email and rejects malformed input even when a valid phone is present. A blank email is allowed when a valid phone is supplied. The Phone and Email labels mark a field optional once the other contact is valid. The form shows the missing-contact message only when both fields are blank after Submit and shows format errors beneath the corresponding field. New doctor numbers are saved in E.164 using the existing phone column, with region and dialing code stored separately. The list displays national formatting when a saved number is valid for its stored region. Legacy doctors without region metadata retain their original display text.

Doctors opens on **Saved Doctors**. The **Add Doctor** tab keeps its draft while the user switches between tabs. A successful save clears the draft, returns to **Saved Doctors**, and announces “Doctor added successfully.” The list observes the signed-in account’s Room rows, and Cancel and Exit discard the draft.

**Emulator verification pending.** The JVM tests cover national formatting, canonical saves, and Add Doctor contact validation. Host SQLite checks verified the version 6 migration. The Android tests for editing and paste-style replacement, Room save and reopen, the placement of Add Doctor validation errors, and Doctors tab navigation compiled and still need to run on an emulator.

#### `appointments` (REG-001 visit dates, SRCH-003)
`id`, `userId`, `doctorId` (nullable, `SET_NULL` on doctor delete), `dateTime` (long), `type` (`VISIT` | `ANNUAL_CHECKUP`), `notes`.

#### `emergency_contacts` (designees: MON-002 to MON-004, COMM-003 to COMM-005)
`id`, `userId`, `name`, `relationship`, `phone`, `email`, `notifyMissedDose` (bool, default true), `notifyConflict` (bool, default true), `notifyVitals` (bool, default true).

#### `vital_signs` (VIT-001 to VIT-004)
| Field | Type | Notes |
| --- | --- | --- |
| `id`, `userId` | long | |
| `type` | String enum | `BLOOD_PRESSURE`, `GLUCOSE`, `CHOLESTEROL`, `HEART_RATE` |
| `value1` | double | Systolic for BP; the reading for others |
| `value2` | Double, nullable | Diastolic for BP only |
| `unit` | String | `mmHg`, `mg/dL`, `bpm` |
| `recordedAt` | long | User picks date/time |
| `updatedAt` | long | Set when edited (VIT-003); 0 = never edited |
| `outOfLimit` | boolean | Result of VIT-004 at save time |

**Implemented in `PhmsDatabase` version 9** (`data/VitalSignEntity.kt`, `data/VitalSignDao.kt`; see "November 26, 2026 integration" below). Foreign key `userId` → `users.id` with `ON DELETE CASCADE`; indexes on `userId` and (`userId`, `recordedAt`).

#### `vital_limits` (VIT-004 "default limits can be changed by the user")
`id`, `userId`, `type` (unique per user), `min1`, `max1`, `min2` (nullable), `max2` (nullable). **Implemented in `PhmsDatabase` version 9** (`data/VitalLimitEntity.kt`, `data/VitalLimitDao.kt`); foreign key `userId` → `users.id` with `ON DELETE CASCADE`, unique index (`userId`, `type`).

**Initialization (implemented 2026-11-26, `feature/vital-signs-ui`):** no default rows are seeded and Registration is unchanged. The limits in force for a type are the account's saved row if one exists, otherwise the defaults below, computed in code (`vitals/VitalRules.kt`, `VitalType.defaultLimits`). New accounts and accounts upgraded from older database versions therefore get the same defaults with no schema or registration change. A row is written only when the user customizes a type, and "Reset to default" deletes it. The default **values** below remain team-to-confirm.

Defaults (**demo values, not medical advice; team to confirm**), used as implemented:

| Type | Safe limits (default) | Possible values (VIT-002 rejects outside) |
| --- | --- | --- |
| Blood pressure | systolic 90 to 140, diastolic 60 to 90 mmHg | systolic 50 to 300, diastolic 30 to 200; systolic must be > diastolic |
| Glucose | 70 to 180 mg/dL | 10 to 1000 |
| Cholesterol | 0 to 240 mg/dL | 50 to 1000 |
| Heart rate | 50 to 110 bpm | 20 to 300 |

#### `medicine_types` (DM-002)
`id`, `userId`, `name`, `normalizedName`. Version 7 adds this table to the existing Room database and seeds shared starter names with a null `userId`. A name added by a signed-in account belongs to that account and is deleted with it. Display names retain their capitalization after trimming. The repository uses a trimmed, `Locale.ROOT` lowercase lookup key and rejects duplicates among the shared starter names and the current account's additions. Separate accounts can add the same private name. This visibility and duplicate policy implements the requested account isolation. SRA §4.9/002 specifies neither policy.

**Starter catalog.** New databases and upgrades from version 6 seed eight shared demo names from the `drug_interactions` examples below. They are Aspirin, Clarithromycin, Ibuprofen, Lisinopril, Nitroglycerin, Sildenafil, Simvastatin, and Warfarin. The starter catalog is an engineering feature beyond SRA §4.9/002. The seed populates names only.

**MED-001 handoff.** In the signed-in Add Medicine screen, construct `MedicineTypeRepository(database, activeUserId)` and collect `observeAvailable()` to obtain the current account's choices as stable `id` and `name` pairs. Use the selected ID as `medicineTypeId` and ensure it remains visible to the active account when saving the schedule. Use `Locale.ROOT` when matching names against normalized interaction data. This branch provides the shared catalog interface. The actual Add Medicine picker and its scheduling and safety flow remain pending integration.

#### `drug_interactions` (MED-002, MON-002)
`id`, `drugA`, `drugB` (lowercase, store with `drugA < drugB` alphabetically), `severity` (`LIFE_THREATENING` | `MODERATE`), `description`. Shared, seeded on first launch. **Demo data only, not a medical reference.** Seed at least: aspirin + warfarin (LIFE_THREATENING), nitroglycerin + sildenafil (LIFE_THREATENING), clarithromycin + simvastatin (LIFE_THREATENING), ibuprofen + lisinopril (MODERATE). Matching medicine names must exist in `medicine_types`.

#### `medications` (MED-001 to MED-005)
| Field | Type | Notes |
| --- | --- | --- |
| `id`, `userId` | long | |
| `medicineTypeId` | long FK | Name comes from `medicine_types` |
| `dosage` | String | e.g. `10 mg` |
| `frequency` | String enum | `DAILY` or `WEEKLY` |
| `daysOfWeek` | int bitmask | WEEKLY only (Mon = 1, Tue = 2, Wed = 4, ...) |
| `intakeTimes` | String | Comma-separated 24h times, e.g. `08:00,20:00` (1 to 4 times) |
| `startDate`, `endDate` | long | `endDate >= startDate`; required (MED-001) |
| `status` | String enum | `PENDING_VERIFY`, `SCHEDULED`, `COMPLETE`, `CANCELLED` (states from the Medication state diagram) |
| `conflictVerifiedAt` | long | 0 if no conflict was found; set when user presses Verify (MED-002) |
| `createdAt` | long | |

Medications are never hard-deleted while they have dose history; cancelling sets `status = CANCELLED` and cancels alarms.

#### `dose_events` (MED-003 to MED-005, MON-003, SRCH-004)
One row per scheduled dose. This is the medicine-taken history.

| Field | Type | Notes |
| --- | --- | --- |
| `id`, `userId`, `medicationId` | long | |
| `scheduledAt` | long | Dose time |
| `status` | String enum | `PENDING` -> `TAKEN` or `PENDING` -> `MISSED`. **Final states never change** |
| `alertCount` | int | 0 to 5 (MED-003) |
| `respondedAt` | long | Set from the system clock when marked TAKEN. **Never typed by the user** |

**Anti-falsification rule (REG requirement "no altering medicine type or intake time"):** the DAO exposes only `insert`, `incrementAlert(id)`, `markTaken(id, now)` and `markMissed(id)`, and the update queries include `WHERE status = 'PENDING'`. There is **no edit or delete screen** and no general `@Update` or `@Delete` on this table.

#### `food_entries` (DIET-001, DIET-002)
`id`, `userId`, `foodName`, `calories` (int, 0 to 10000), `dietType`, `eatenAt` (long).

#### `diet_settings` (DIET-001, DIET-002, DIET-003)
`userId` (PK), `dailyCalorieGoal` (int, default 2000, team to confirm), `currentDiet` (String).

#### `calorie_burns` (DIET-003)
`id`, `userId`, `date` (long, start of day), `caloriesBurned` (int), `activity` (String, optional).

#### `weight_entries` (DIET-004)
`id`, `userId`, `weightLbs` (double, 50 to 1000), `recordedAt` (long).

#### `notes` (NOTE-001 to NOTE-004)
| Field | Type | Notes |
| --- | --- | --- |
| `id` | long PK | Also shown as the **note number** |
| `userId` | long | |
| `title`, `message` | String | Title required |
| `type` | String enum | `GENERAL`, `RECIPE`, `DIET_DESCRIPTION`, `HEALTH_ARTICLE` |
| `priority` | int | 1 (low) to 5 (high), default 3; raise/lower buttons |
| `author` | String | Filled with the user's name by the system |
| `createdAt`, `updatedAt` | long | `createdAt` is the "date written" |

Detail tables share the note's id (`noteId` is both PK and FK to `notes.id`, `CASCADE`):
- `recipes`: `noteId`, `ingredients`, `steps`, `calories`, `cookTimeMinutes`, `rating` (1 to 5), `favorite` (bool). (NOTE-002)
- `diet_descriptions`: `noteId`, `dietName`, `dietType`, `description`, `goal`, `calories`, `foodsToAvoid`. (NOTE-003)
- `health_articles`: `noteId`, `articleName`, `articleAuthor`, `description`, `sources`, `dateWritten` (long). (NOTE-004)

#### `recommended_articles` (NOTE-004 "see recommended articles")
`id`, `articleName`, `articleAuthor`, `description`, `sources`. **Shared, seeded, read-only** (no `userId`). A user can tap "Save to my notes" to copy one into their own `notes` + `health_articles` (team to confirm).

#### `messages` (COMM-001, COMM-002)
| Field | Type | Notes |
| --- | --- | --- |
| `id`, `userId` | long | |
| `contactKind` | String enum | `DOCTOR` or `EMERGENCY_CONTACT` |
| `contactId` | long | Must belong to this user (COMM-001 validation) |
| `subject`, `body` | String | |
| `direction` | String enum | `OUT` (sent) or `IN` (reply) |
| `status` | String enum | `SENT` for OUT, `RECEIVED` for IN |
| `parentMessageId` | Long, nullable | Reply points to the sent message |
| `isRead` | boolean | IN messages start false; true when opened |
| `createdAt` | long | |

#### `alerts` (Monitoring log: MON-002 to MON-004, COMM-005)
`id`, `userId`, `type` (`MISSED_DOSE`, `CONFLICT`, `VITAL_OUT_OF_LIMIT`), `message`, `relatedId` (dose, medication, or vital id), `createdAt`, `smsSent` (bool), `emailPrompted` (bool).

### 3.3 Database rules
- Every DAO query on user-owned data takes `userId` as a parameter. **No query returns another user's rows.**
- Enums are stored as Strings; define constants in the entity class and never hard-code the strings elsewhere.
- Prefer `exportSchema = true` with checked-in Room schemas and explicit migrations for version changes. Do **not** use `fallbackToDestructiveMigration()` once real user records exist: it would erase health data. If a throwaway database is needed during early scaffolding, keep that behavior isolated to disposable debug builds and document it.
- Seed data (medicine types, interactions, recommended articles) is inserted in the Room `onCreate` callback.
- `PhmsDatabase` (`phms.db`) is the **only** production Room database. Exported schemas live in `app/schemas/com.phms.app.data.PhmsDatabase/<version>.json` (KSP `room.schemaLocation`) and are committed; `1.json`, `7.json`, `8.json` and `9.json` are present (2 to 6 were never exported). Adding a table or column means bumping the version, adding an explicit migration to `PhmsDatabase.MIGRATIONS` (used by `PhmsDatabase.get()` and the migration tests) and exporting the new schema. Reserve the next version number with the team before starting a schema change.

## 4. Screen Map

| Screen | Requirements | Notes |
| --- | --- | --- |
| Login | REG-002 | Fields: User ID or e-mail, password. Buttons: Submit, Forgot ID or Password, Cancel, Exit |
| Register | REG-001 | On a successful save, clear the completed form and open Login with “Registration successful” and a checkmark. Authentication still requires submitting credentials |
| Forgot Password | REG-003 | User ID + e-mail + security answer, then new password |
| Dashboard | REG-004 | Tiles: Vital Signs, Medication, Diet, Notes, Search, Messages, Contacts & Doctors, Data & Settings, Logout. Shows count of unread replies and recent alerts |
| Vital list / edit / limits | VIT-001 to VIT-004 | Type picker, value(s), unit, date/time. Out-of-limit readings highlighted |
| Medication list / edit | MED-001, MED-002 | Pick medicine type, dosage, frequency, times, dates. Conflict dialog with Verify / Cancel |
| Dose confirm | MED-004 | Opened from a reminder notification after login. Taken / Cancel |
| Medication history | MED-004, SRCH-004 | Each dose with status and time |
| Diet home / food / calories / weight | DIET-001 to DIET-004 | Over-goal dialog Yes / No |
| Note list / editors | NOTE-001 to NOTE-004 | Filter by type, sort by priority, delete confirmation |
| Search | SRCH-001 to SRCH-004 | Keyword + category spinner; quick buttons "Last appointment", "Next appointment", "Medication history" |
| Messages list / compose / detail | COMM-001, COMM-002 | Unread replies bold; "Add reply" on a sent message |
| Contacts & doctors | COMM-003, COMM-004, DM-001, DM-003 | Each row: Call, Text, E-mail, Edit |
| Data & settings | DM-002 to DM-007 | Medicine types, profile edit, backup, restore, export, delete account |

Every protected Compose route (including Dashboard and health records) must check the active session at the navigation boundary; Login, Register, and Forgot Password are public. Do not rely only on hiding buttons. The Compose host must redirect expired sessions to Login and clear the protected back stack.

## 5. Module Contracts

### 5.1 Registration, login, session (REG-001 to REG-004)
**Registration implementation decisions for teammate review.** Increment 2 SRA §4.1/001 requires a phone number and prohibits duplicate registration. The following rules are agreed implementation decisions.

- User ID and email each have an independent unique Room index on their own lookup key. Trim surrounding whitespace and lowercase each key with `Locale.ROOT`. Preserve the trimmed capitalization for display. Passwords are hashed exactly as entered.
- Registration requires a selected country or region and nonblank phone text. The user-requested validation enhancement uses libphonenumber to check supplied numbers against their selected country in Registration and Add Doctor. The closed picker displays the flag and calling code and exposes the selected country name in its accessible description. The editor keeps typed or pasted text intact while focused and displays valid input in national format when focus leaves the field. For example, US numbers require ten national digits excluding +1, while Nepal uses its own numbering and formatting rules. An international number that conflicts with the selected region must be corrected or have its region changed. New saves use the existing phone columns for the canonical E.164 base number. The version 6 migration adds a nullable phone extension to accounts and doctors, since E.164 does not include extensions. Existing rows keep their saved phone text and other values. Ownership and reachability are unverified.
- The account-only database started with the version 1 `users` table. Version 2 preserves those rows and adds a login-attempt counter and login timestamps. The profile, session-counter, and health fields proposed in §3 describe future schema work. Credential hashes and salts are stored as binary values.
- `UserRepository.register(RegistrationInput)` returns `Success(accountId)`, `DuplicateAccount`, `InvalidInput`, `CredentialFailure`, or `SaveFailed`. `UserDao.insert(UserEntity)` inserts the complete account once using abort-on-conflict semantics. Only a completed insert opens the registration success screen. Its Login button opens Login without creating a session. The completed form is removed from navigation.

**Checkpoint verification.** The earlier Submit action that appeared to do nothing was in Android Studio's `RegistrationScreenPreview`. The preview uses the default no-op `onSubmit` callback. In the earlier flow, running the app configuration saved the account and displayed “Registration successful” on Login, as reported by the developer. Visual verification of the new welcome animation and screen transitions is pending.

**Validation (registration):**

| Field | Rule |
| --- | --- |
| User ID | `^[A-Za-z0-9]{8,}$` (8+ letters/digits, no special characters); unique (case-insensitive) |
| Password | At least one letter, one digit, one uppercase letter, one special character (`[^A-Za-z0-9]`) |
| E-mail | Nonblank; independently unique (case-insensitive) |
| Phone | Required and valid for the selected country or region according to libphonenumber |
| Names | Not blank |

**Login flow (REG-002):**
1. Find one account by its normalized `loginIdKey` or `emailKey`. Verify the password exactly as entered. Reject an ambiguous identifier rather than selecting an account arbitrarily.
2. For a registered account, store its failed count in SQLite. User ID and email share that account's count. For an unknown account, count failures by normalized identifier in process memory. These are implementation decisions about counter scope and lifetime.
3. The first two failures permit retries. The third ends the login operation, removes the credential form, discards the password and recommends recovery. By approved implementation decision, **Start new login attempt** on the ended-operation screen clears the ended counter for that identifier and opens a fresh Login form with the identifier filled in and the password empty. The user must submit credentials separately. If the counter cannot be cleared, the ended operation stays closed to credential submission. The stored count for a registered account is shared across ID and email aliases and remains at three across app restarts until explicit restart or a successful password reset. A submission probing an already-ended identifier checks the counter before any password check. Unknown-identifier counts last for the process lifetime. The explicit fresh-operation entry resolves behavior the SRA leaves unspecified.
4. On success, reset the account counter and insert a timestamp into `login_logs` in one Room transaction. Start the process-memory session with the account ID after that transaction commits.
5. Show “Incorrect username or password” for a wrong password or unknown identifier on each failed credential check. On the third, also show the recovery guidance. An already-ended operation shows only the recovery guidance because no password is checked. Technical failures keep the generic operation-failure message. This wording is an implementation decision. REG-002 specifies the attempt limit and recovery recommendation without prescribing credential-rejection wording. Keep credentials and account identifiers out of logs.

**Forgot password (REG-003).** Verify normalized User ID and registered email, the selected question against the stored question, and the answer against its salted hash in a single submission. The shared selector uses the same question text as Registration and starts without a selection. For mismatched identity details, show “The User ID, email, security question, or answer does not match our records.” alongside the SRA message “Operation failed, please try again”. Count one failure per completed mismatch submission. Only then offer the replacement-password form. A successful update atomically replaces the password hash and salt, clears both login and recovery counts and the lock timestamp, and returns to Login. Cancel and Exit abandon verification. Forgot ID remains pending.

**Approved recovery lock decision.** The SRA specifies a lock after three recovery tries. By approved implementation decision, three incorrect identity-verification submissions lock **password recovery only** for 15 minutes. For registered IDs, the counter and absolute expiry are persisted in SQLite across app restarts. Unknown IDs use the same policy in process memory, keyed by normalized User ID. At expiry recovery resumes with a fresh attempt budget. Incorrect email and answer count on Verify Submit. Cancel, Exit, replacement-password validation, and storage failures do not count. Login remains available under its own rules, and it does not clear the recovery counter.

**Session (`SessionManager`):** holds `currentUserId` and `lastInteractionAt` **in process memory only**. On a cold start the user must log in again; do not persist an authenticated user ID in unencrypted preferences. Successful login records the user ID and an interaction timestamp from a monotonic clock; logout clears both. The Compose host updates activity on actual interactions and checks the ten-minute inactivity limit on resume and while active (REG-004). An expired session routes to Login and clears protected navigation history. Background alarms/WorkManager operate from stored record ownership, never from the interactive session. **Contract:** `login(userId)`, `logout()`, `currentUserId`, `isLoggedIn`, `recordInteraction()`, `isSessionExpired()`; exact observable-state mechanism is an implementation detail to agree with Prabin. A process death always returns to Login.

### 5.2 Vital signs (VIT-001 to VIT-004)
1. User enters a reading. `VitalValidator` rejects empty, non-numeric, or impossible values (table in 3.2) with an input error on the field.
2. Save the row (`recordedAt` from the picker). On failure show "Could not save the reading. Please try again."
3. `VitalLimitChecker` compares against the user's `vital_limits` row and sets `outOfLimit`.
4. If out of limit: create an `alerts` row (`VITAL_OUT_OF_LIMIT`), show a dialog to the user, and pass it to `AlertSender` (MON-004, COMM-005).
5. Editing (VIT-003) runs the same steps 1 to 4 and sets `updatedAt`.

### 5.3 Medication, reminders, monitoring (MED-001 to MED-005, MON-001 to MON-003)
**Add (MED-001, MED-002):**
1. Validate fields (medicine type chosen, dosage not blank, 1 to 4 intake times, `endDate >= startDate`).
2. Save with `status = PENDING_VERIFY`.
3. `InteractionChecker.findConflicts(newName, activeNames, interactions)` against the user's `SCHEDULED` medications.
4. No conflict: set `SCHEDULED`, generate dose events, schedule alarms.
5. Conflict: show dialog listing each conflict and severity, with **Verify** / **Cancel**. Verify sets `conflictVerifiedAt`, then step 4. Cancel sets `CANCELLED`. If any conflict is `LIFE_THREATENING`, also create a `CONFLICT` alert and call `AlertSender` (MED-002 "also sent to the Monitoring System").

**Dose events:** `DoseScheduler` (pure Kotlin) turns frequency + days + intake times + date range into a list of dose times. To keep the table small, generate events for the **next 7 days** and top up daily from `MonitoringWorker`. Each `PENDING` event has one exact alarm (`AlarmManager.setExactAndAllowWhileIdle`).

**Reminder (MED-003):** `DoseAlarmReceiver` runs at dose time:
1. Load the dose event. If not `PENDING`, stop.
2. **MON-002 at dose time:** re-check conflicts against the user's current scheduled medications. If a life-threatening conflict exists, create a `CONFLICT` alert, notify the user, call `AlertSender`.
3. Increment `alertCount`, show the notification, and schedule the next repeat in **5 minutes** (interval: team to confirm) while `alertCount < 5`.
4. When the 5th alert goes unanswered (next firing after it), mark `MISSED` (MED-005).

**Notification privacy (MED-003):** text is `"<First name>, it's time to take your medicine."` **No medicine name or dose.** Tapping it opens Login if nobody (or a different user) is logged in, then opens **Dose Confirm** for that dose. There is **no "Taken" action button on the notification**, because marking a dose must happen inside the app after login (MED-004). Notification channel ids: `dose_reminders`, `missed_doses`, `monitoring_alerts`.

**Taken (MED-004):** Dose Confirm shows the medicine and scheduled time with **Taken** / **Cancel**. Taken calls `markTaken(id, System.currentTimeMillis())` and cancels remaining repeats. When the last dose of a medication before its `endDate` is TAKEN or MISSED, set the medication to `COMPLETE`.

**Missed (MED-005, MON-003): one shared implementation, two independently tested requirements.** Mark Raj owns the Medication reminder flow and `dose_events` status transition (MED-005); Sabik Ghimire owns the Monitoring consumption check, recovery, and escalation to designees (MON-003). Both AlarmReceiver and MonitoringWorker must call the **same idempotent missed-dose operation**. The operation atomically changes a dose from `PENDING` to `MISSED` only once. Only that first successful transition posts the user's missed-dose notification, creates one `MISSED_DOSE` alert, and requests `AlertSender` notification for designees with `notifyMissedDose`. If the dose is already `TAKEN` or `MISSED`, it must not create duplicate alerts or change the final state. MED-005 tests verify recorded missed status and user notice; MON-003 tests verify consumption outcome and designee escalation. Keep both IDs in the requirement tracker and test plan.

**MON-001 background check:** reminders fire for every registered user on the device whether or not they are logged in, because alarms are keyed by dose event, not by session. `MonitoringWorker` (WorkManager, every 15 minutes, the WorkManager minimum) is the safety net: it marks overdue doses that were missed by a killed alarm, tops up the 7-day dose window, and re-schedules any missing alarms. `BootReceiver` re-schedules all `PENDING` alarms after restart.

### 5.4 Diet (DIET-001 to DIET-004)
- Daily total = sum of today's `food_entries.calories`. Net = total minus today's `calorie_burns`.
- **DIET-002:** before inserting, if `todayTotal + newCalories > dailyCalorieGoal`, show "This entry exceeds your daily calorie count. Add it anyway?" with **Yes** (save) / **No** (discard).
- **DIET-003:** shows goal, eaten, burned, net, remaining. "Manually update calories" = edit a food entry or add a calorie burn.
- **DIET-004:** `WeightSummary` returns first weight, latest weight, change (gain or loss), and change since the previous entry.

### 5.5 Notes (NOTE-001 to NOTE-004)
- Every note type creates a `notes` row first, then its detail row, inside one Room `@Transaction`.
- `author` = user's first + last name, `createdAt` = now; neither is editable.
- Delete always shows a confirmation dialog; deleting the note cascades to its detail row.
- Priority buttons clamp to 1 to 5.

### 5.6 Search (SRCH-001 to SRCH-004)
- Category spinner: Vital Signs, Medication history, Diet, Notes and Appointments. Search matches the trimmed keyword as a case-insensitive literal substring of the result title or description. A blank keyword lists that category's available records.
- Vital Signs Search takes a one-time read from the current login's Vital Signs repository using the owner-scoped Room query. It displays blood pressure (both values), glucose level, cholesterol and heart rate with stored units and the reading's local date and time in `yyyy-MM-dd HH:mm` format, matching the Vital Signs card. Results are newest first with descending row ID for ties. The rendered type, full timestamp, values and unit are searchable. Search results are session-tagged and removed when that login ends or expires.
- Diet, Notes and taken Medication retain their existing providers. Appointments and the last/next appointment lookups have no production provider, so SRCH-001 remains partial.
- Empty result shows "No results found" and keeps the form (SRCH-002).
- Quick actions: last appointment (`dateTime < now ORDER BY dateTime DESC LIMIT 1`), next appointment (`dateTime >= now ORDER BY dateTime ASC LIMIT 1`), medication history (all `dose_events` joined to medicine names, newest first). **SRCH-003 precondition uses appointments entered during REG-001 registration or maintained through DM-003, not REG-004 (Logout).**

### 5.7 Communication (COMM-001 to COMM-005)
- **COMM-001:** contact list shows the user's doctors and emergency contacts. On Send: validate the recipient belongs to this user and has an e-mail; otherwise "Invalid contact, please retry". Save the message with `status = SENT`, open the e-mail app (`ACTION_SENDTO` + `mailto:`, subject, body), and show "Message sent".
- **COMM-002 (team to confirm):** on a sent message, **Add reply** lets the user record the doctor's reply. It is saved as an `IN` message, a notification "New reply from doctor" is posted, it appears bold until opened, and opening it sets `isRead = true`.
- **COMM-003:** `ACTION_SENDTO` with `smsto:<phone>` and the message pre-filled.
- **COMM-004:** `ACTION_DIAL` with `tel:<phone>` (no CALL_PHONE permission; the user presses call in the dialer).
- **COMM-005 `AlertSender`:** for each designee with the matching notify flag: send an SMS with `SmsManager` if `SEND_SMS` is granted, and set `smsSent`. E-mail alerts are prompted (open mail app pre-filled) the next time the user opens the app, and `emailPrompted` is set (team to confirm). Alert text never includes more than: user's name, alert type, and time. On the emulator, demonstrate SMS by sending to a second emulator's number (e.g. `5554`).

### 5.8 Data maintenance (DM-001 to DM-007)
- **Backup payload v3:** the `PHMS-MAINTENANCE` JSON now includes Vital Signs readings and custom limits, medication schedules and dose history with persisted interaction-check results, outgoing and reply history, emergency contact details and historical consent, and Monitoring alerts with seen/dismissed state. Doctors, owned Medicine Types, Diet and Notes remain included. The `PHMSBK01` v1 envelope and installation key are unchanged. A v2 restore replaces only the categories present in v2.
- **Restore policy:** validate the snapshot, then replace the included owner-scoped records in one Room transaction and recheck the original session before commit. Restore gives readings, doses and alerts fresh IDs and rewrites extant links and event keys. Missing historical alert sources stay historical. Backed-up contacts are validated as history. Restore leaves the live directory, channel consent and revocations intact, and never matches or imports historical contact details. A deleted contact stays deleted even when the directory is full. Restore shares the designee mutation gate.
- **Background work:** restored open doses are persisted as paused. Recovery and interaction sweeps cannot act on them. The owner can use Resume reminders to recheck a future occurrence and the current demonstration interactions. If the first eligible daily occurrence moved, the original dose remains historical and the new occurrence gets a fresh ID. Blocked schedules stay paused. Historical alerts are inserted directly without delivery rows, and medication reservations and delivery queues are excluded. Accounts, authentication logs, shared catalog entries, device preferences and runtime state are excluded.
- **Acceptance:** DM-004 and DM-005 remain incomplete. Local encrypted restore is exercised in instrumentation. Live Google Drive round-trip and cross-device restore have not been verified. The original Keystore key is required, so this format does not provide recovery on a replacement device.
- **DM-001 to DM-003:** Add Doctor and Add Medicine Type are entered from the signed-in Dashboard. Add Medicine Type uses Submit to save the name, and Cancel or Exit screen to discard its draft. Edit Record remains pending.
- **DM-004 Backup:** capture the supported records, encrypt with AES-GCM using the Android Keystore alias `phms-backup-install-key-v1`, then upload to Google Drive's private `appDataFolder` via the Drive API. The last verified backup date updates after read-back verification. Unreadable medication or emergency contact rows abort capture with a category-specific message before upload starts.
- **DM-005 Restore:** select a backup from the Drive listing. The confirmation explains which newer data and pending handoffs can be lost. After confirmation, download, authenticate and decrypt the file, then apply the restore policy above. After commit, PHMS makes a best-effort cancellation of notifications tagged with the removed medication dose IDs. Older alarms can still fire, but the old IDs cannot reach restored doses. Restore schedules no new alarms or notifications.
- **DM-006 Export:** CSV (one file per category, or one file with sections) and PDF (`PdfDocument`, simple text pages). Share with `FileProvider` + `ACTION_SEND`.
- **DM-007 Delete account:** warning dialog, re-enter password. Wrong password asks again. Correct: cancel all of the user's alarms, delete the `users` row (cascade removes everything else), log out.

## 6. Messages Shown to the User

Use these exact strings (from the SRA) in `strings.xml`:

| Situation | Text |
| --- | --- |
| Registration success | Registration successful |
| Registration or reset operation failure, or technical login failure | Operation failed, please try again |
| Wrong login password or unknown identifier | Incorrect username or password |
| Third failed login or submission to an ended operation | Operation failed. Please use Forgot Password. |
| Search with no matches | No results found |
| Message sent | Message sent |
| Invalid message recipient | Invalid contact, please retry |
| Calorie goal exceeded | This entry exceeds your daily calorie count. Add it anyway? |
| Reminder notification | `<First name>`, it's time to take your medicine. |
| New reply | New reply from doctor |

## 7. Security and Privacy Rules

- PBKDF2WithHmacSHA256, 120,000 iterations, 16-byte random salt, 256-bit key, constant-time compare. Same for security answers.
- No health data on any screen before login. Notifications never show medicine names, doses, or readings.
- Every DAO query for user data takes `userId`. Never trust an id passed in an Intent without checking it belongs to the current user.
- Never log passwords, answers, or health values to Logcat.
- Backups are encrypted before they leave the app.

## 8. Threading Rules

- Room throws if called on the main thread. Use `suspend` DAO methods and `Flow`; perform database operations through repositories and coroutine scopes.
- `BroadcastReceiver`s use `goAsync()` and the executor for database work.
- Never block the UI waiting for the database.

## 9. Minimum Tests Before Demo

**JUnit (`app/src/test`, pure logic):**
- User ID rule: 8+ alphanumeric passes; 7 chars or a special character fails.
- Password rule: missing number, uppercase, or special character fails.
- PasswordHasher: correct password verifies, wrong one fails, same password with different salts gives different hashes.
- VitalValidator: empty, non-numeric, and impossible values rejected; BP with systolic <= diastolic rejected.
- VitalLimitChecker: values on the boundary are inside; one past is outside.
- InteractionChecker: finds a conflict regardless of name order and case; no false positives.
- DoseScheduler: DAILY 2 times for 3 days gives 6 doses; WEEKLY only lands on chosen days; nothing after `endDate`.
- CalorieCalculator: warning triggers only when the new total exceeds the goal.
- WeightSummary: gain and loss reported correctly.

**Room in-memory (`app/src/androidTest`):**
- User A cannot read User B's vitals, medications, notes, or messages through any DAO method.
- Duplicate `loginId` or `email` insert fails.
- `markTaken` on a `MISSED` dose changes nothing; there is no way to edit `respondedAt`.
- Deleting a user removes all their rows and leaves another user's rows untouched.
- Restore replaces only the restoring user's rows.

**Manual on emulator (go into `testplan.md`):**
- Reminder fires at the set time with no medicine name, repeats 5 times, then marks missed and alerts designees.
- Reminder fires while logged out and while another user is logged in.
- Alarms come back after an emulator reboot.
- Auto logout after 10 minutes of inactivity.
- Call, text, and e-mail open the right app with the info filled in.

## 10. Build Order (summary; details in `phases.md`)

1. Existing Kotlin/Compose project setup, Room database, seed data, `SessionManager`, and protected Compose navigation.
2. Register, Login, Forgot Password, Logout, Dashboard.
3. Doctors, contacts, medicine types, appointments (Data Maintenance basics, needed by other modules).
4. Vital Signs, Notes, Diet (independent, can be built in parallel).
5. Medication + reminders + monitoring (start early, hardest part).
6. Communication + AlertSender.
7. Search.
8. Backup, restore, export, delete account.
9. Tests, user manual screenshots, demo rehearsal.

## 11. Decisions

### 11.1 Fixed by the SRA (do not change without updating the SRA)
| Decision | Value |
| --- | --- |
| Platform / language | Signed SRA: Android 8.0+, **Java**, Android Studio, standard emulator. Team implementation decision on 2026-11-10: **Kotlin + Jetpack Compose**, pending instructor-approved SRA revision. |
| Storage | SQLite on device (Room) |
| Login attempts | 3, then Forgot Password |
| Reset attempts | 3, then lock |
| Auto logout | 10 minutes of inactivity |
| Reminder repeats | Up to 5 alerts per dose |
| Reminder privacy | User's name only, no medicine name or dose |
| Multi-user | Several users per device, fully separated data |
| Communication | Through the phone's dialer, SMS, and e-mail apps |

### 11.2 Recommended defaults (team to confirm, then mark "Confirmed")
| Decision | Default | Status |
| --- | --- | --- |
| Navigation | Single Activity with Compose screen navigation; choose routing implementation before adding screens | Proposed (Compose chosen; library not chosen) |
| Password minimum length | 8 characters | Proposed |
| Reset lock duration | 15 minutes | Proposed |
| Reminder repeat interval | 5 minutes | Proposed |
| Dose window | Generate 7 days ahead, top up daily | Proposed |
| Daily calorie goal default | 2000 | Proposed |
| Vital safe limits / possible ranges | Table in 3.2 (implemented as-is in `vitals/VitalRules.kt`) | Proposed; values still need team confirmation |
| COMM-002 doctor reply | User records reply in app | Proposed |
| COMM-005 e-mail alerts | SMS automatic; e-mail prompted in app | Proposed |
| Backup location | User-chosen file via file picker (Drive allowed) | Proposed |
| Recommended articles | Seeded shared list | Proposed |
| Charts | None | Proposed |

**Change process:** propose the change in the team chat, update this section and the affected sections, then change the code. If a change touches a requirement, it must also be noted in the SRA revision history.

## 12. Known SRA Issues

- **Java vs Kotlin deviation (new, 2026-11-10):** The signed SRA requires Java. The team selected Kotlin + Jetpack Compose and the existing repository is Kotlin/Compose. Do not change the SRA statement in `requirements.md`; obtain course approval and record a signed SRA revision or explicit exception before submission.

- **SRCH-003 (documentation correction applied):** The signed SRA pre-condition cites "Registration and Login 004". REG-004 is Logout, so implementation and tests must use appointment dates from **REG-001** and edits in **DM-003**. Corrected in sections 5.6 and `phases.md`; signed SRA remains unchanged pending formal revision.
- **MED-005 and MON-003 (implementation overlap resolved):** Retain both requirement IDs, but use a single idempotent `PENDING -> MISSED` operation. Mark Raj owns MED-005 reminder/dose status; Sabik Ghimire owns MON-003 monitoring and designee escalation. Separate tests must cover each requirement without duplicate missed alerts. See section 5.3 and `phases.md`.
- **COMM-002** cannot be implemented as a true inbox without a server; see 11.2.
- **DM-004 and DM-005** require verified encrypted cloud backup and a saved-backup listing for restore. PHMS implements the listing and transport through the Drive API. A live Drive round trip remains unverified, and the key remains installation-bound.


## 13. Shared Room and Session Integration Contract (team coordination)

**Proposed implementation lead:** Sabik Ghimire on `feature/database-session`, subject to team approval. **Shared infrastructure ownership remains Shared.** Prabin continues Registration/Login; the infrastructure PR must not overwrite `RegistrationScreen.kt` or the auth branch.

1. **Room schema:** Keep table and field definitions in section 3, including user-owned `userId` columns, indexed user lookups, and the shared catalogs explicitly marked shared. Build entity/DAO types as Kotlin files under `data/`; review schema/DAO changes with module owners.
2. **User-scoped repository methods:** Accept the current `userId` explicitly. For update/delete, filter by both entity ID and `userId`; tests must verify cross-user IDs cannot read or change records. Do not allow callers to provide arbitrary user IDs from an input field.
3. **Shared authentication interfaces:** Prabin's registration screen should call a shared `UserRepository` rather than implement its own SQL, and Login should verify salted PBKDF2 hashes with `PasswordHasher` before calling `SessionManager.login(userId)`. Only successful login starts a session.
4. **Session lifetime:** Active session is process-memory-only. A fresh process starts logged out; manual logout and ten minutes of inactivity clear the current user and protected navigation stack. Failed authentication never creates a session.
5. **Background monitoring:** `MonitoringWorker`, reminders and boot recovery must query the owning `userId` from persisted dose events. An absent interactive session must **not** stop already scheduled health monitoring.
6. **Privacy (Android platform backup disabled; integrated 2026-11-26):** Android's automatic platform backup is turned off, and PHMS app data, including `phms.db` (every user's health records and password/security-answer hashes) and shared preferences, is excluded from Android's standard cloud backup and Android-to-Android device transfer:
   - `AndroidManifest.xml` sets `android:allowBackup="false"` and keeps both rule references.
   - `res/xml/data_extraction_rules.xml` (Android 12+) excludes all nine documented domains from `<cloud-backup>` (with `disableIfNoEncryptionCapabilities="true"`) and from `<device-transfer>`. This is required because on some manufacturers' devices `allowBackup="false"` does not stop device-to-device transfer.
   - `res/xml/backup_rules.xml` (Android 8 to 11) excludes all app data as a second line of defence.
   - `<cross-platform-transfer>` (Android 16 QPR2, API 36.1, iOS) is not declared: it requires iOS `bundleId`/`teamId` and PHMS has no iOS app. **Android-to-iOS transfer behavior on API 36.1+ is unresolved:** Android's documentation does not state whether a missing section, or `allowBackup="false"`, prevents that transfer.
   - Consequence: automatic restoration of PHMS data through Android cloud backup/restore and Android-to-Android device transfer is disabled. This does **not** claim that every manufacturer-specific migration tool or Android-to-iOS transfer is blocked; those have not been verified. Do not re-enable platform backup.
   - This does not affect the separate user-initiated encrypted Google Drive backup/restore (DM-004/DM-005, `CloudBackupScreen`, `backup/`), which uses the Drive API over the network, not Android's backup system. `BackupConfigurationTest` checks the installed app's flag and both rule files.
7. **Tests:** Room in-memory DAO tests, multi-user read/update/delete isolation, new-user registration persistence, password hash verification, cold-start-login requirement, manual logout, inactivity expiry and worker independence.
8. **Integration gate:** Complete and review the foundation PR before Prabin hooks up final registration persistence or Sabik connects Vital Signs screens; both developers should first agree on the same User entity, UserDAO, and SessionManager API.

**Checkpoint scope.** The registration working branch implements account creation, login with persisted attempts and timestamps, and process-memory sessions with logout confirmation and ten-minute inactivity expiry. Password recovery implements REG-003 and the approved recovery-only lock. Data Maintenance supports adding and listing doctors for the signed-in account (DM-001) and saving medicine types to the version 7 catalog (DM-002). The Communication and Medication picker handoffs, Forgot ID, and remaining health modules are pending. The database-session branch has a separate version-1 schema with the same file name. **Resolved 2026-11-26:** that `AppDatabase` was never opened by app code and was not carried into the integration branch; `PhmsDatabase` is canonical and Vital Signs were added to it as version 9.


## November 19 implementation note — owner-scoped maintenance (provisional)

The feature branch implements DM-003 editing for existing doctors and account-private medicine names, keeping IDs stable through ownership-qualified SQL updates. Shared starter medicine names remain immutable to an individual account. A separate Edit Records Compose screen is linked from the signed-in dashboard.

DM-006 now has a field-whitelisted export for the **currently deployed** account contact, doctor and private medicine-type records. PDF uses Android PdfDocument; CSV uses record_type,record_id,field,value and RFC-style quoted values; Android CreateDocument and ACTION_SEND provide save/share. The export reads all included tables in one Room transaction. It does not yet cover modules not in the repository, and must be extended during integration.

DM-007 now has current-password verification and a transactional owner deletion. Existing user-owned tables use ON DELETE CASCADE. Local deletion does **not** delete remote cloud files. Remote backup retention/deletion must be confirmed before claiming comprehensive deletion.

**Integration gates:** Before connecting teammate modules, give each new user-owned entity a userId foreign key with CASCADE or an explicitly reviewed dependent cleanup; add explicit nondestructive Room migrations; extend owner-scoped export/backup/restore snapshot serializers; test relationships, failure atomicity and other-user preservation. The original SRA/UML remain authoritative; this engineering note is not instructor approval. The new code is not yet compiled or executed in an Android environment.


## Integration gate: Diet, Notes, Search source branch (reviewed 2026-11-19)

The separate `diet-notes-search` branch currently contains `features/DietScreen.kt`, `NotesScreen.kt`, `SearchScreen.kt`, `FeatureUi.kt`, and `HealthStore.kt`. Its `HealthStore` extends `SQLiteOpenHelper` and writes to a separate `phms_features.db` with string `owner` columns; this conflicts with the existing single-Room-database and numeric `users.id` ownership contract. Its `SearchService` requires a `TeamSearchSource` provider for Vital Signs, Medication History and Appointments. Do not claim those categories are integrated or populated.

**Required owner tasks before merger:**

1. Preserve the feature screens and their behavior, but replace `HealthStore` access with shared Room-backed repositories and the session-bound numeric user ID. Do not add a competing production database.
2. Define `food`, `daily_plan`, `weight`, `notes`, `note_details` Room entities with account ownership, stable IDs and foreign keys to `users.id`; create an explicit schema migration from current Room version 7. Child note details must cascade from notes. Import the old independent `phms_features.db` only when an unambiguous mapping from string owner to account ID is available, with transaction validation and no silent destruction.
3. Update exported snapshot, encrypted cloud backup, transactional restore, and account-deletion cascade for every added table. Restore must handle cross-table relationships and primary-key collisions without affecting other accounts.
4. Expose `SearchService` through repositories; supply actual owner-scoped `TeamSearchSource` implementations only after Vital Signs, Medication and Appointments are present. Unavailable categories remain explicitly unavailable.
5. Add tests for persistence, multi-account isolation, migration preservation, edit/cancel, search correctness, export, backup integrity, atomic restore, and deletion. Do not merge to `main` before the shared build and tests pass.

This is a code review contract, **not** a merge, a claim of completed integration, or an amendment to the fixed SRA/UML. The independent teammate branch remains unchanged.

## November 19, 2026 follow-up — Room-v8 backup contract and release status

The earlier v7-only snapshot note above is superseded for the integrated Room-v8 tables: `MaintenanceBackupStore` version **2** captures/restores Doctors, private Medicine Types, Food, Daily Plans, Weight, Notes and Note Details. The internal restore is account-bound, prevalidated and transactional. The original teammate `diet-notes-search` branch was not modified; the working adaptation resides on `feature/registration-login` and uses only `phms.db`.

**Still not a cloud feature:** The repository has no confirmed Google Drive OAuth credentials/provider and no verified cloud upload/list/download flow, last-backup timestamp, user-facing restore picker/confirmation, or approved remote deletion policy. The backup codec's Android Keystore key is installation-bound; recovery after uninstall or device replacement is not supported. Future modules (Vital Signs, Medication doses, Appointments and Communication contacts/messages) require owner-scoped data adapters and snapshot extensions before full-app restore.

For the complete functional and security release gate, see `docs/acceptance-tests.md`. This update and the added tests are committed but **no Gradle compilation, CI run or emulator test has been performed here**. Do not merge into `main` until local verification succeeds.

## November 26, 2026 integration — Vital Signs in Room v9 (`integration/vital-signs-db`)

**Branch and scope.** Local branch `integration/vital-signs-db`, created from `feature/registration-login` at `fd51957`. Selected files from `feature/database-session` (`d9ae1c3`) were ported in; that branch was **not** merged, so its duplicate `AppDatabase`, `UserEntity`, `UserDao`, `LoginLogEntity`/`LoginLogDao` and their tests never entered this branch. Both feature branches and `main` are unchanged. This is a database and contract integration only. The Vital Signs UI, `VitalValidator`, `VitalLimitChecker` and Monitoring (MON-001 to MON-004) are **not** implemented.

**Schema.** `PhmsDatabase` version 9 = version 8 (users, login_logs, doctors, medicine_types, food, daily_plan, weight, notes, note_details, unchanged) + `vital_signs` + `vital_limits` (section 3.2). `MIGRATION_8_9` only creates the two tables and their four indexes; its SQL is identical to the exported `9.json`. It changes no existing table or row and does not re-seed `medicine_types`. Version 8's schema had not been exported; `8.json` was generated from Prabin's unchanged v8 entities and checked against his `MIGRATION_7_8` (Room validation after a 7→9 upgrade). All four exported schemas agree: every v7 table is identical in v8, and every v8 table is identical in v9.

**Vital Signs data contract (for the VIT UI task; revised after review on 2026-11-26).** Inside the signed-in `key(activeUserId)` block in `MainActivity`, create `SessionBinding.of(login, userId)` (`session/SessionBinding.kt`) and, if it is not null, `VitalSignsRepository(PhmsDatabase.get(context), binding)`. There is no constructor without a binding and no permissive default. The binding is built only from the single existing `SessionManager` through `LoginViewModel` (`sessionStamp`, `isCurrentSession`, `currentUserId`, `expiresAt`, `remainingIdleMillis`); no new session instance exists. It is tied to the login's `SessionStamp`, so it is permanently invalid after logout, idle expiry, a switch to another account, or a new login to the same account.
- **Ownership:** the repository always writes its bound user (a forged owner or id in an entity is ignored) and every DAO call stays scoped by that user ID.
- **Observed lists** (`observeReadings`, `observeReadings(type)`, `observeLimits`) are raw `SessionSnapshot`s tagged with the binding (`SessionBinding.observe`). **Raw delivery is not authorization:** a snapshot can reach a collector after the session ended (a hand-off already in progress), and the raw flow stops querying and completes once the binding notices the session ended. A screen must take records only from a `SessionDisplay` (`repository.newDisplay(emptyList())`, then `display.collectFrom(repository.observeReadings())`, and render only `display.displayed()`):
  - `accept` takes a snapshot only if it came from the same binding and the session is current at acceptance; a stale snapshot, or one from another account or from an earlier or later login of the same account, is rejected and clears what is shown;
  - `displayed()` re-checks the session at every call and is **the render boundary**: after logout, switch, idle expiry or a new login to the same account it returns the empty value even before any new emission. `collectFrom` also clears when the session ends;
  - `state` is a **redraw trigger only**. It emits session-tagged `SessionSnapshot`s (never a plain list) when records are accepted or cleared and when the session state changes. A held or cached emission is readable only through `valueIfCurrent()`, which returns null once its session is no longer current;
  - **Prohibited:** rendering a cached or collected health list directly; storing the result of `displayed()` or `valueIfCurrent()` in remembered Compose state, a ViewModel or a property; passing health lists between screens. Compose pattern for the Vital Signs screen, inside the existing signed-in `key(activeUserId)` block: `LaunchedEffect(display) { display.collectFrom(repository.observeReadings()) }`, read `display.state.collectAsState(initial = null).value` only so the screen recomposes, then render `val readings = display.displayed()` in that composition;
  - limit: a frame already drawn from records read just before the session ended stays until the screen's next read, which the session-change emission triggers. There is no stronger guarantee, because rendering and session changes are not coordinated by a lock.
- **Point reads** (`findReading`, `limitsFor`) check the session before the query and again before returning; a read in flight when the session changes throws `IllegalStateException` instead of returning data.
- **Writes** (`addReading`, `editReading`, `deleteReading`, `saveLimits`) run in one Room transaction. **The authorization point is the final session check inside that transaction, after the statement.** If authorization was revoked before that check, the transaction rolls back, nothing is saved and `IllegalStateException` is thrown. A write that passed the check may still commit if logout happens immediately afterwards, while Room commits. It remains owned by its original user, and the ended session cannot read or display it. There is deliberately no lock between session changes and transactions; no requirement demands one.
- **Background Monitoring** (MON-001 to MON-004, reminders, boot recovery) must not use `SessionBinding` or `VitalSignsRepository`; it uses `VitalSignDao`/`VitalLimitDao` with the owner taken from stored rows (section 13, item 5).

Validation (VIT-002) and limit checks (VIT-004) belong to the Vital Signs feature and are not in the repository.

**Account deletion (DM-007).** Prabin's `userDao().deleteById` inside `LoginViewModel.deleteAccount` cascades to `vital_signs` and `vital_limits` through the foreign keys, leaving other accounts' rows untouched (`VitalSignsOwnershipTest`).

**Data Maintenance handoffs (Prabin's modules, not changed here):**
- `MaintenanceBackupStore` snapshot version 2 does **not** include `vital_signs` or `vital_limits`. Restore leaves them untouched, so they are neither backed up nor lost by a restore. `google-drive-backup-setup.md` states that new schema integrations must extend the snapshot and bump its version; that change belongs to the backup owner.
- DM-006 export (`ExportDataScreen`) does not include Vital Signs yet.
- `SearchService` has no Vital Signs `TeamSearchSource` yet (SRCH category remains unavailable).

**Verification on the Pixel_7 emulator (API 37), 2026-11-26.** Baseline (Prabin's `fd51957` unchanged, except a test-only compile fix: `DoctorsTabsTest.FakeDoctorDao` did not implement the four owner-scoped `DoctorDao` members added later, so no instrumented test could compile; it now implements them as `DoctorContactValidationTest` already did): `assembleDebug`, `testDebugUnitTest` (42/42) and `lintDebug` (0 errors) pass; instrumented 34 tests, 11 failures. After integration: build, 42/42 unit tests and lint pass with the same 18 warnings; instrumented 63 tests, 9 failures, all of them present in the baseline (Drive backup codec `Caller-provided IV not permitted` ×5, Compose UI timing/duplicate-node failures ×4). The two baseline migration-chain failures (`LoginPersistenceTest`, `MedicineTypePersistenceTest`, which did not register `MIGRATION_7_8`) now pass using `PhmsDatabase.MIGRATIONS`. New tests: `PhmsDatabaseMigrationTest` (schema consistency, 1→9, 7→9, 8→9 with every v8 table populated and a real PBKDF2 login after upgrade, fresh v9, and a negative test proving Room validation rejects an incomplete migration), `VitalSignDaoTest`, `VitalLimitDaoTest`, `VitalSignsOwnershipTest`, `BackupConfigurationTest`. Migration tests create old databases from the exported JSON schemas instead of `MigrationTestHelper`, because on this dependency set `room-testing` 2.8.5 fails at runtime (kotlinx-serialization-core pinned to 1.7.3 by the app classpath). No real user `phms.db` was read, changed or deleted; `com.phms.app` was not installed on the emulator before testing.

**Review fixes and v8 → v9 upgrade evidence (2026-11-26).**
- *Session security (second review, stale Flow hand-off):* the earlier pre-send check and upstream cancellation are kept only to stop querying; authorization now happens at the consumer (`SessionDisplay`, above). Deterministic tests: `staleQueuedEmissionIsNeverAcceptedAfterLogout`. In it, Alice's collector is held after the pipeline delivered a second snapshot containing both readings; Alice logs out before acceptance; on resume the display rejects it and stays empty; Bob's display, a new Alice login's display and the old display all reject that snapshot. `suspendedHandoffDuringLogoutIsNeverDisplayed` logs out while the producer's hand-off waits on a busy collector. Also covered: live display cleared on logout, observation after logout, idle expiry, Alice → Bob, same-account re-login, and `writeAuthorizedAtTheFinalCheckCommitsEvenIfLogoutFollows`, where logout is injected at the outer `END TRANSACTION` after the final check: the write commits, is owned by Alice and is not displayed. Removing the consumer checks makes six display tests fail.
- *Session security (final review, display boundary):* `SessionDisplay.state` previously emitted an untagged list that a collector could hold and render after logout. It now emits tagged `SessionSnapshot`s and the contract above makes `displayed()` the only render source. `heldStateEmissionCannotBeRenderedAfterLogoutSwitchOrRelogin` has a consumer take a populated `state` emission (checked to contain Alice's record), held before rendering. It then invalidates the session (logout; switch to Bob; new Alice login), resumes the consumer, and asserts the held emission's value is null, `displayed()` is empty, later emissions are not renderable, and the now signed-in account's display rejects the emission. Restoring a plain, always-readable `state` value makes this test fail.
- *Session security (first review):* see the revised data contract above. `VitalSignsOwnershipTest` covers a live collector during logout, collection after logout, idle expiry without `expireIfIdle()`, switching Alice → Bob, logout then a new login to the same account, a read in flight when the session ends, writes (insert, update, delete, limits) in flight when the session ends (all rolled back), and 60 concurrent writes racing a logout (saved rows equal acknowledged writes). The in-flight cases inject the logout from Room's query callback as the SQL statement runs. Removing the post-operation checks makes the in-flight tests fail, confirming they detect the defect.
- *Authentic v8 database:* `git archive fd51957` was built unchanged (`app/src/main` content hash identical to the commit). Its build generated an `8.json` byte-identical to the committed one. Only that copy's androidTest sources were replaced by `UpgradeFixturePopulateTest` (its own androidTest set does not compile at `fd51957`). On the Pixel_7 emulator, with no prior `com.phms.app` install, that unmodified v8 app's production classes (`UserRepository`, `LoginService`, `RecoveryService`, `DoctorRepository`, `MedicineTypeRepository`, `HealthStore`) created its real `phms.db`: two accounts with PBKDF2 password and security-answer hashes, a phone extension, a login log, failed-login count 2, recovery counts 1 and 3 with an active recovery lock, doctors (one with an extension), the 8 starter and 2 private medicine types, food, a daily plan, weight, and notes with details. The Room identity hash written by that app (`420e240596ebe06fa886bbe1a3aaaf2f`) equals `8.json`. The v9 app was then installed over it with `adb install -r` (no uninstall, no data deletion), and `UpgradeFixtureVerifyTest` confirmed:
  - the file was still the untouched v8 database before opening;
  - after `PhmsDatabase.get()`: version 9 with the `9.json` identity hash, and every row of all nine v8 tables unchanged (IDs, credential BLOBs, contacts, counters, lock times, relationships);
  - every pre-existing table and index definition unchanged; only the two vital tables and four indexes added, both empty; `foreign_key_check` clean;
  - login with the original password and full password recovery (verify, reset, login with the new password) work, and Bob's v8 recovery lock is still enforced.
  The procedure passed in three runs on 2026-11-26. Outputs of the last run are retained in `docs/verification/v8-to-v9-upgrade/` (commands, instrumentation results, identity hashes, row and schema digests before and after, login and recovery outcomes, cleanup); the first two runs' outputs were not kept. The fixture install was uninstalled after each run. To reproduce: build `fd51957` from `git archive` with only `upgrade/UpgradeFixturePopulateTest.kt` in androidTest; install both APKs; `adb shell am instrument -w -e phmsUpgradeFixture populate -e class com.phms.app.upgrade.UpgradeFixturePopulateTest com.phms.app.test/androidx.test.runner.AndroidJUnitRunner`; `adb install -r` the v9 app and test APKs; run the same command with `verify` and `UpgradeFixtureVerifyTest` within 15 minutes (the recovery-lock check). Gradle connected runs exclude `com.phms.app.upgrade` (`notPackage` runner argument), and both fixtures also skip themselves unless the argument is given; populate refuses to run if `phms.db` exists.
  - *Not verified:* upgrades from real databases at versions 1 to 7 created by historical app builds. Those are covered only by fixtures built from the exported 1.json and 7.json schemas (`PhmsDatabaseMigrationTest`), and versions 2 to 6 have no exported schema.
- *Alternate `AppDatabase` v1 (from `feature/database-session`):* it used the same file name `phms.db`, but no app code ever opened it, and no installation holding it is known. If such a file ever existed on a device, its schema differs from `PhmsDatabase` v1 and Room would fail on open (there is no destructive fallback, so nothing is deleted automatically). Before any recovery, that device's data must be exported manually; do not uninstall the app or delete `phms.db` without checking.
- *Final run on Pixel_7 (API 37):* `:app:assembleDebug` pass; `:app:testDebugUnitTest` 42/42; `:app:lintDebug` 0 errors, 18 warnings, 2 hints (same as baseline); `:app:connectedDebugAndroidTest` 75 tests (after the final review; 74 after the second, 71 after the first), 9 failures, all confirmed baseline failures (Drive codec `Caller-provided IV not permitted` ×5 including `MaintenanceBackupStoreTest`; `AddMedicineTypeNavigationTest`, `DoctorContactValidationTest`, `InternationalPhoneFieldTest`, `LogoutNavigationTest` UI tests).

## November 26, 2026 — Vital Signs module, VIT-001 to VIT-004 (`feature/vital-signs-ui`)

Built on the v9 integration (`78245dc`). Uses the existing `PhmsDatabase`, single `SessionManager`, `SessionBinding`/`SessionDisplay`, `MainActivity` navigation and Material 3 components. No new database, session, navigation system or UI framework, and no schema change (still Room v9). Revised after an independent review the same day.

**Files.**
- `vitals/VitalRules.kt`: `VitalType` (codes, units, labels, possible and default ranges), `VitalValidator` (VIT-002 and limit input) and `VitalLimitChecker` (VIT-004). Pure Kotlin.
- `vitals/VitalSignsService.kt`: transactional record and edit, edit loading, limits, and the MON-004 handoff.
- `vitals/VitalSignsScreen.kt`: Readings, Record and Limits tabs, plus the edit form.
- `data/VitalSignsRepository.kt`: adds `inTransaction` (owner-scoped operations in one Room transaction), `resetLimits`, a public `userId` and `isSessionCurrent()`.
- `MainActivity.kt` and `AuthenticatedScreen.kt`: the destination, drawer entry and dashboard card.

This replaces the planned `logic/VitalValidator.kt` / `ui/vitals/*` layout in section 2.

**VIT-001 Record.** The user picks a type (blood pressure: systolic and diastolic; glucose level; cholesterol; heart rate), enters the value(s), **selects the unit** (required, SRA §4.2/001) and enters the date (YYYY-MM-DD) and time (HH:MM, 24-hour), which start at the current time. Buttons are Submit, Cancel (discards the draft) and Exit screen. Saved readings are listed newest first, showing the type, value with its **saved unit exactly as stored**, date/time, an "Outside limits" or "Within limits" label (text and colour) and "Edited". A save failure shows "Could not save the reading. Please try again."

**Unit policy.** Each type accepts exactly its documented unit: blood pressure mmHg, glucose mg/dL, cholesterol mg/dL, heart rate bpm (`VitalType.allowedUnits`).
- The form offers those units as a required selection.
- Record and Edit use the same validation: blank → "Choose a unit"; anything else → "Use <unit> for <type>".
- No value is ever converted.
- A stored reading whose unit is not allowed (for example imported data) is shown with its saved unit, offered for correction, and cannot be saved until a supported unit is chosen.
- **Acceptance limitation:** the SRA lets the user enter and correct a unit but does not say which alternative units (for example mmol/L) are valid or how to convert them. So today the only possible "correction" is to the documented unit. Adding units with an approved conversion policy is a **team decision**.

**VIT-002 Validate** (`VitalValidator.validateReading`; nothing invalid is ever saved, and field-level errors keep the typed input):

| Check | Rule |
| --- | --- |
| Required | Every value, the unit, date and time |
| Number | Grammar `-?[0-9]+(\.[0-9]+)?`: ASCII digits, optional leading `-`, optional `.` with digits. Locale-independent; rejects commas, exponents, `NaN`, `Infinity`, `+`, hex and non-ASCII digits |
| Plausible | Inclusive "possible values" from section 3.2: systolic 50–300, diastolic 30–200 mmHg; glucose 10–1000; cholesterol 50–1000 mg/dL; heart rate 20–300 bpm |
| Blood pressure | Both values required; systolic must be greater than diastolic. A second value on a one-value type is rejected |
| Unit | See the unit policy |
| Date | Exactly `YYYY-MM-DD` with a four-digit year (no sign or expanded year), strictly a real calendar date, from 1900-01-01 |
| Time | Exactly `HH:MM`, 00:00–23:59 |
| Not future | At most 60 s after now |
| Type | One of the four codes |

The 1900 lower bound and the 60-second tolerance are implementation sanity checks, not SRA rules. Shape and range are checked before any epoch conversion, and conversion errors become field errors rather than crashes.

**Time zone and daylight-saving policy.** Readings are stored as epoch milliseconds (unchanged). Dates and times are entered and shown in the device's time zone.
- **Spring-forward gap** (for example 02:30 on the change day): the time does not exist, so it is **rejected** with "This time does not exist on this date because of a daylight-saving change". It is never shifted.
- **Fall-back overlap** (for example 01:30 happening twice): the form shows "First (UTC-05:00)" and "Second (UTC-06:00)". One must be chosen, otherwise "This time occurs twice on this date. Choose which one" is shown. Both occurrences can be saved.
- **Occurrence choices are bound to one timestamp:** the choice is stored as (date, time, zone, offset) (`LocalOccurrence`). Validation uses it only when all four match the entry being saved. Editing the date or time clears it in the form, and a choice made for another time, date or zone is never reused, so the user must choose again.
- **Edits keep the exact instant:** an edit is compared with the baseline it was loaded from (date and time as shown in the load zone, stored instant, revision). If the date and time fields still show the baseline values and no different occurrence was chosen, the **exact stored instant is kept** (including seconds and milliseconds). That holds even if the device time zone changed while the form was open, so unchanged fields are never reinterpreted.
- **Saved fall-back readings:** for a saved reading in a repeated hour, the saved occurrence is preselected while the zone is unchanged. Choosing the other occurrence is an explicit correction and moves the reading.
- **Changed fields** are interpreted in the device time zone in force at Submit.
- **Zone changes:** saved instants stay correct and are displayed in the current zone.

**VIT-003 Edit.** Tapping a reading loads it through a session-checked, owner-scoped read.
- **Load failure:** a storage failure shows "Could not load the reading. Please try again." with **Retry**. A missing reading and another account's id show the same "This reading is no longer available." (no disclosure), and an ended session shows the session message. Other exceptions are not caught.
- **Correcting:** the type is fixed; the value(s), unit and date/time can be corrected. Submit validates (VIT-002), re-checks limits (VIT-004), sets a new `updatedAt` revision and keeps the `id` and owner. Cancel and Exit screen discard the changes.
- **Changed meanwhile:** if the reading was changed after the form opened (its revision or instant differs from the loaded baseline), nothing is overwritten and "This reading was changed after you opened it" is shown.
- **Restored drafts:** unsaved form fields are saved as one draft stamped with the reading id, its revision, and the **time zone its date/time fields were shown in** ("new" for Record). After screen or activity recreation, the reading is reloaded, and a draft whose stamp does not match is **discarded** and the current values are shown:
  - with "This reading changed after your unsaved edits were made…" when the revision differs;
  - with "Your device time zone changed after your unsaved edits were made…" when only the zone differs. A draft's date/time text is never reinterpreted in another zone.
  - A draft whose reading, revision and zone all match is restored. A live (not recreated) edit form keeps its loaded baseline when the zone changes, so an unchanged timestamp keeps its exact instant.
- Delete is not offered; the SRA does not require it.

**VIT-004 Limits.**
- **Comparison:** a reading is within limits when every value is ≥ minimum and ≤ maximum. Blood pressure is outside if systolic **or** diastolic is outside.
- **Limits in force:** the account's saved row, else the defaults (section 3.2).
- **Customizing:** each bound is a number from 0 up to the type's highest possible value, minimum strictly below maximum, and blood pressure needs both pairs. "Reset to default" deletes the row. Values round-trip exactly through the form: editable numbers are formatted as plain decimals, never scientific notation, so 0.0001 is shown as `0.0001`.
- **When limits change:** `outOfLimit` is the result at save time. Saved readings and their status are never rewritten when limits change, and no retroactive alert is sent; editing re-checks against the limits then in force.
- **Out-of-limit save:** shows a "Reading outside your limits" dialog with the value, unit and limits, labelled as a demonstration check, not medical advice.

**Concurrency.** Record and edit each read the limits in force (and, for edits, the stored reading and its revision) and write in **one** Room transaction (`VitalSignsRepository.inTransaction`; Room serializes write transactions).
- **Transaction receiver:** `inTransaction` passes a private, non-constructible `VitalsTransaction`, bound to the exact transaction that created it (that transaction's thread and an open flag cleared when it ends).
  - **Checks:** every call checks the binding, that a Room transaction is active, and that the session is current. Reads (`reading`, `limits`) check again **after** the DAO call resumes, so no row is returned if the session ended during the query.
  - **Leaked references:** one leaked out of the block is rejected for reads and writes after commit, rollback, logout, account switch or expiry. That includes use from another thread and reuse inside a later transaction.
  - Owner-scoped DAO predicates and the final in-transaction write check are unchanged.
- **Limit races:** a limit change racing a save waits for the save's transaction. The save keeps the limits it read and the matching status; the change applies to later saves (tested).
- **Event identity:** an edit's revision is strictly increasing (`max(now, previous + 1)`), so several transitions in the same millisecond, and out → in → out, get distinct (`readingId`, `revision`) event ids (tested).
- A concurrent limit change is therefore used if it committed first and has no effect otherwise.
- Two edits loaded from the same revision cannot both commit: the second gets a conflict.
- The in→out transition is decided once per committed change, so simultaneous edits produce one Monitoring event (tested with 8 parallel edits).
- No schema change was needed: the existing `updatedAt` column is the revision.

**Session contract.** The repository is created with `SessionBinding.of(login, userId)` inside the existing `key(activeUserId)` block, remembered per `userId`. A new login (even to the same account) recreates it.
- **What is shown:** readings and limits are rendered only from `SessionDisplay.displayed()`, and `state` is read only to recompose.
- **Render-time gate:** the screen also checks `repository.isSessionCurrent()` on every recomposition. After logout, idle expiry, an account switch or a re-login it shows only "Your session ended. Please sign in again.", so open forms and dialogs disappear.
- **Writes follow the approved authorization point:** the final session check inside the write transaction. A write rejected there returns `SessionEnded` and nothing is saved. A write that **passed** it commits even if logout happens immediately afterwards; it stays owned by its user, and the ended session can no longer show it.
- **Form drafts** (values being typed, or the single reading being edited) are saveable form state, as in Doctors, not record lists, and are discarded with the signed-in composition.

**Layout.**
- On narrow screens or with large text (width < 440 dp or font scale > 1.15), date and time stack vertically, the tabs become scrollable with whole-word labels, and the header is smaller. While the keyboard is open, the header is hidden.
- Checked with screenshots at font scale 2.0 and density 560 (about 308 dp wide) with the keyboard open, using `manual/VitalSignsLayoutCheck`. That check is manual and excluded from Gradle runs.
- The dashboard itself (Prabin's) also wraps heavily at that size; not changed here.

**MON-004 interface (handoff only; Monitoring not implemented).** `VitalAlertHandoff.onOutOfLimit(VitalOutOfLimitEvent)` runs **after** the reading's transaction has committed. That is tested: the handoff sees the committed row and runs outside any transaction.
- **Event contents:** user id, reading id, `revision` (the committed `updatedAt`; 0 for a new reading), type, values, unit, `recordedAt` and the limits used.
- **When it fires:** a new out-of-limit reading, or an edit that turns an in-limit reading out of limits. It does not fire when limits change, for an edit of an already-out reading, or for an edit back within limits.
- **Failure isolation:** exceptions are swallowed, so a Monitoring failure never undoes a saved reading.
- **Today:** `MainActivity` passes `VitalAlertHandoff.NotIntegrated`: **no alert is stored or sent, and VIT-004's "triggers a Monitoring alert (MON-004)" post-condition is not met end to end.**

Requirements for the MON-004 implementation (Sabik):
1. **Stable identity:** one alert per (`readingId`, `revision`), unique in storage.
2. **Owner-scoped persistence:** a v10 `alerts` table (`type = VITAL_OUT_OF_LIMIT`, `relatedId` = reading id, `userId` FK with CASCADE, revision, created time, delivery state), reviewed with the team as a schema change.
3. **Durability:** the in-process callback is lost if the process dies between commit and callback. The durable design writes the `alerts` row **in the same transaction** as the reading (an outbox), and background delivery reads it from there.
4. **Duplicates:** insert-or-ignore on the unique key; delivery marks rows sent.
5. **Retry:** WorkManager retries undelivered alerts with backoff, using the row's owner and never the interactive session (section 13, item 5).
6. **Delivery:** the user-facing alert, plus COMM-005 `AlertSender` to designees with `notifyVitals`, with message content limited as in section 5.7.

**Tests.** All run on the Pixel_7 emulator (API 37) on 2026-11-26.
- JVM: `VitalValidatorTest` (17) and `VitalLimitCheckerTest` (4). Covers every validation rule; four-digit and expanded/signed years; earliest-date and future boundaries; spring-forward gap; both fall-back occurrences; keeping the stored instant; unit rules; plain-decimal round trips; locale-independent parsing; inclusive limit boundaries.
- Room instrumentation: `VitalSignsServiceTest` (26). Covers all four types; persistence across reopen; invalid input never saved; defaults and boundaries; per-account custom limits and reset; no rewrite on limit change; handoff transitions, failure isolation and committed-data visibility; edit identity, ownership and manipulated ids; editing a second-occurrence reading without shifting it; required and correctable units; edit-load storage failure (a real `SQLiteException`), missing, other account and ended session; stale-edit conflict; 8 simultaneous edits; logout before and after the final check; decimal limits round trip; an account upgraded from v8; a device time-zone change during an edit; a changed ambiguous timestamp needing a fresh choice; a leaked transaction receiver rejected for reads and writes (after the transaction, from another thread, after logout); same-millisecond transitions and out→in→out with distinct event ids; a limit update racing a save; session revoked while a receiver's `reading`/`limits` query runs (the block receives nothing); a leaked receiver rejected inside a later transaction while that transaction's own receiver works.
- Compose: `VitalSignsScreenTest` (20). Covers every type with unit selection; validation errors with preserved input; blood-pressure rules; the out-of-limit dialog and card; edit prefill, cancel and update; customized limits and reset; logout, switch and re-login clearing the screen; form and dialog disappearing at logout; idle expiry; edit-load failure with Retry; showing and correcting a saved unit; Cancel/Exit discarding unsaved changes; logout with an edit form open; the fall-back occurrence choice and spring-forward rejection; stacked date/time at font scale 2 and 320 dp; an occurrence choice cleared when the time or date changes; an unchanged second-occurrence edit keeping its instant; a restored draft discarded after the reading changed, and kept when it did not; a restored draft discarded after the device zone changed (Chicago → Tokyo), showing Tokyo values and keeping the exact epoch on an unchanged submit.
- Navigation: `VitalSignsNavigationTest` (1), through `MainActivity`: dashboard card, record, back, reopen through the **drawer menu**, then logout.

**Unresolved decisions (team).**
- The default and possible values are demonstration values awaiting confirmation; cholesterol's default minimum (0) is below its lowest possible reading (50).
- Which alternative units are allowed, if any, and their conversion.
- The date/time sanity bounds (1900 and 60 seconds).
- MON-004 alert storage and delivery (above).

**Handoffs.**
- Prabin / Data Maintenance: include `vital_signs` and `vital_limits` in `MaintenanceBackupStore` (snapshot version bump), DM-006 export and the Search `TeamSearchSource`.
- Monitoring: MON-004 as above.
- Communication: COMM-005 `AlertSender`.

## Monitoring Phase 1, MON-001 to MON-004 (`feature/monitoring`, from `d288d98`)

**Status.** Phase 1 is **pure Kotlin domain groundwork** only, in `com.phms.app.monitoring`. **No MON requirement is implemented, and no delivery is operational.** There is no Room table, migration, WorkManager, notification, manifest permission, `AlertSender` or Medication or Communication integration. The production Vital Signs handoff is still `VitalAlertHandoff.NotIntegrated` (no second no-op was added), and the Vital Signs UI and service are unchanged. Revised after an independent review the same day.

**Persistable event rule.** A `MonitoringEvent` contains only:
- the owner id;
- opaque record ids;
- two timestamps;
- structured source provenance;
- structured classifications.

It never contains measured values, units, limits, medicine names, interaction descriptions or any other free text. Event keys are built from ids only.

**Implemented (pure, JVM-tested):**
- `MonitoringEvents.kt`:
  - `AlertType`.
  - `AlertBasis`: configured limit exceeded; dose recorded missed; `SourceClassification` (source ref + bounded entry id + the source's own life-threatening flag).
  - `AlertUrgency`: engineering delivery priority, **not** clinical severity. URGENT only when the source classifies the pair as life-threatening.
  - `InteractionSourceRef`: bounded tokens `[A-Za-z0-9._-]{1,64}`.
  - Events:
    - `VitalOutOfLimit`: owner, reading, revision, vital type code. Built from the existing `VitalOutOfLimitEvent` with an explicit detection time, dropping values, unit and limits.
    - `MissedDose`: owner, dose.
    - `MedicationConflict`: owner, trigger, `MedicationPair`, classification.
  - **Timestamps:** `occurredAt` is the measurement, dose or scheduling time, and any signed epoch-millisecond value is valid, including 0 and negative (Vital Signs allows readings back to 1900). `detectedAt` is the event creation time and must be positive.
- **Event identity** (owner + versioned key):
  - `v1:vital:{readingId}:r{revision}` and `v1:missed-dose:{doseEventId}`.
  - `v1:conflict:{dose:{doseEventId} | schedule:{medicationId}}:pair:{lowId}-{highId}`.
  - Conflict identity uses two positive `MedicationId`s, canonically ordered, so A/B equals B/A and distinct pairs cannot collide. (The earlier name-joined key let ("a", "b+c") and ("a+b", "c") collide.) The trigger part is separate from the pair part.
- **Medication ids:** must be the persisted ids of Medication records, **supplied by the Medication module (Mark)**, stable across checks and never derived from names or regenerated. Mark's final entity and DAO are not assumed.
- `DrugInteractions.kt` (name matching kept outside the persistable model):
  - **Name normalization** (trim, collapse whitespace, `Locale.ROOT` lowercase) is a Phase 1 proposal and remains **open**: it must match how the approved source and Medication store names.
  - `DrugName` and `DrugNamePair` (for lookup only, redacted `toString`), and `MedicationName` (id + name, redacted `toString`).
  - The `InteractionSource` interface and `InteractionReport`: a structured entry id and flag, plus display-only `wording` that never enters an event.
  - `InteractionMatcher`, which returns `ConflictFinding`s identified by medication ids.
  - **No interaction data is included**, and error messages never echo names.
- `AlertDelivery.kt`:
  - Delivery identity (event + channel + recipient), separate from event identity.
  - Channels: `LOCAL_NOTIFICATION` (owner only; never designee delivery), `DESIGNEE_SMS`, `DESIGNEE_EMAIL`.
  - Outcomes with structured codes only (`FailureCode`, `SkipCode`, no free text):
    - `PostedLocally`, valid only for local notifications, so it can never be used as SMS or e-mail proof;
    - `HandedOff`, valid only for designee channels; receipt is not confirmed;
    - `RetryableFailure` and `Skipped`.
  - `RetryPolicy`:
    - Validates the attempt count (1..`maxAttempts`), the time and outcome/channel compatibility before anything else.
    - Returns distinct `RetryAt`, `Completed`, `Skipped` and `Exhausted` states.
    - Uses capped exponential backoff (defaults 1 min doubling to 6 h, 8 attempts), constant delay when the multiplier is 1, and is overflow-safe.
    - Retry times are earliest times, not guarantees.
- `MonitoringContracts.kt`:
  - One generic notification text for every account and alert ("PHMS" / "You have a new PHMS alert. Sign in to view it.").
  - `AuthorizedDesignees`, created only by the future owner-scoped designee query. Phase 1 code uses `none(owner)`.
  - `EventDeliveryPlan`: an event plus its initial deliveries, validated together (every delivery belongs to the event, the owner's local notification is always included, and designees must belong to the event's owner).
  - **`MonitoringEventWriter`**: the Phase 2 contract only. It must be a private receiver bound to an authorized, owner-scoped transaction and its thread, unusable after the transaction or inside another one. The event and its deliveries commit or roll back with their cause. **Database uniqueness** (not read-then-insert) deduplicates. No health details or free text are stored. **No code provides these guarantees yet.** Required Phase 2 instrumentation tests: rollback, concurrent inserts, mismatched owner or deliveries, unauthorized designees, escaped writer.
- Tests: `MonitoringEventsTest` (9), `AlertDeliveryTest` (8), `MonitoringPrivacyAndInteractionTest` (6). Drug tests use placeholder names and a test-only source; privacy tests inspect event fields, keys, `toString` output and error messages.

**Phase 1 decisions.**
- Ownership comes from persisted `userId`, never from `SessionManager`/`SessionBinding`.
- Processing is designed to be idempotent; exactly-once external delivery is not claimed.

**Planned, not implemented (needs confirmation).**
- **Phase 2:**
  - Room v10 `alerts` + `alert_deliveries` (version and ownership to be agreed with Prabin and Mark).
  - MON-004 recording inside `VitalSignsRepository.inTransaction`.
  - An Alerts screen through `SessionDisplay`.
  - WorkManager drain to local notifications (dependency, `POST_NOTIFICATIONS` and manifest changes).
- **Phase 3, MON-001/002/003 (needs Mark):**
  - persisted medication ids, `dose_events`, and an approved interaction source;
  - the single idempotent missed-dose operation;
  - alarm and boot ownership.
- **Phase 4, designee delivery (needs Communication):** `emergency_contacts` with notify flags, the owner-scoped designee query, `AlertSender`, and the COMM-005 e-mail/SMS approach.

**Decisions needing team approval.**
- **Interaction source:** which one, if any, may classify a conflict as life-threatening; its entry ids; and its "demonstration data" disclosure.
- **Name normalization:** the final rule.
- **MON-002 frequency:** every dose, or once per conflict per day.
- **MON-003 reminder ownership:** reuse MED-003.
- **COMM-005:** e-mail and SMS delivery on the emulator.
- **Defaults:** the generic notification text and the retry defaults.
- **Backup and export:** whether alerts are included.

## Monitoring Phase 2A, MON-004 alert infrastructure without persistence (`feature/monitoring-phase2`, from `dceb8df`)

**Status.** Phase 2A adds reusable, tested MON-004 logic and a standalone list component that need no database or teammate changes. **Nothing is wired into the app.**
- No Room table, DAO, migration, schema version change, WorkManager, notification, permission, manifest or Gradle change.
- No change to `MainActivity`, `AuthenticatedScreen`, `VitalSignsService`, `VitalSignsRepository` or Vital Signs behaviour.
- Production still passes `VitalAlertHandoff.NotIntegrated`, and no second no-op exists.
- **MON-004 is not complete:** no alert is stored, shown in the app's navigation, notified, or sent to designees.

**Implemented (pure logic, reusing the Phase 1 models):**
- `AlertState.kt`:
  - `AlertRecord`: future row id + recorded `MonitoringEvent` + `AlertReadState` (`Unread` → `Seen` → `Dismissed`; dismissing also marks seen).
  - **Read rules:** the owner is checked first, always, including for replays.
    - A change already in effect (seeing a seen or dismissed alert, dismissing a dismissed one) is an idempotent replay that returns `Unchanged` whatever the clock says, so a stale mark-seen never reverts a dismissal.
    - Real changes keep times monotonic: after a clock rollback they are recorded at the earliest consistent time (the detection time or the first seen time) instead of failing.
  - **`AlertListRules`:** owner-only, newest first (detection time, then occurrence time, then id), dismissed hidden unless requested, and an unread count.
- `DeliveryState.kt`, the **attempt model** (revised after review):
  - Three separate identities: the event, the delivery, and one attempt (`AttemptToken` = delivery + generation, starting at 1).
  - **States:** `Pending`(attempts made, next time, last failure) and `InFlight`(generation, claimed at, lease until) are active. `Completed` (generation + posted locally or handed off), `Skipped` (generation + code) and `Exhausted` (attempts made) are final and distinct. Construction rejects inconsistent states and completion outcomes impossible for the channel.
  - **`DeliveryRules.claim`** is the only way an attempt starts. A due pending delivery, or an in-flight one whose lease has expired (that attempt then counts as made), becomes `InFlight` with the next generation. Otherwise it reports `NotDue`, `AlreadyClaimed` or `AlreadyFinal`. If the budget is already used (including after `maxAttempts` is lowered), it becomes `Exhausted` (`BudgetExhausted`). A retry time becoming due is not an attempt.
  - **`DeliveryRules.complete`** accepts a result only from the token of the attempt currently in flight.
    - **Accepted:** completes, skips, exhausts, or schedules a retry. A failure on an attempt at or beyond a lowered budget exhausts instead.
    - **Duplicate:** the same result for the attempt that already recorded it.
    - **Rejected:** `STALE_ATTEMPT` (an older generation), `NO_ACTIVE_ATTEMPT` (nothing claimed, a never-claimed generation, or a different result for a finished attempt) or `WRONG_DELIVERY`.
    - So a stale success can never complete a later delivery, and a stale failure can never consume a retry.
  - **Overflow:** generations stay at most `maxAttempts`, so counts near `Int.MAX_VALUE` cannot overflow; lease times saturate at `Long.MAX_VALUE`.
  - **`DeliveryRules.due`:** claimable deliveries only (due and within budget, or an expired lease with budget left), oldest first and stable, using persisted owners.
  - **Delivery semantics:** at-least-once; an expired attempt may already have reached its target, and exactly-once is not claimed.
  - **`LocalNotificationPlan.forClaimed`:** one collapsed device notification (tag `phms-monitoring`, generic text) covering only claimed owner-notification attempts across accounts. Designee attempts never produce a device notification.
- `AlertPresentation.kt`:
  - `AlertListItem` (title, reason, time, unread/dismissed/urgent, state and content descriptions).
  - **Reasons name the alert kind**, and for vitals only the vital type label (for example "A Heart rate reading was outside your limits."). They show no values, units, limits, ids, source ids or medicine details.
  - Times are formatted in a given zone; historical and epoch-zero readings are supported.
- `Mon004Recording.kt`: **the single MON-004 integration point** (defined, not yet called).
  - **What it does:** checks that the writer and reading owner match, converts the existing `VitalOutOfLimitEvent` (dropping values), builds the `EventDeliveryPlan` (owner notification; designees only when authorized for that owner), and records it through the transaction-bound writer.
  - **Its result:** `wakeDelivery` is true only for a newly recorded alert.
  - **Phase 2 wiring:** call it inside `VitalSignsRepository.inTransaction` when the existing in→out rule fires, so the alert and deliveries commit or roll back with the reading. The final in-transaction session check stays authoritative, and database unique keys reject duplicates. After commit, an optional worker wake-up is a latency optimization only; the periodic worker is the delivery guarantee.
- `AlertsList.kt`: a stateless Compose list.
  - **Behaviour:** shows items in the given order, with an empty state ("No alerts"). Status is written out as text ("Unread", "Seen", "Dismissed", "Urgent"), not colour alone, and also set as the state description.
  - **Actions:** "Mark as seen" for unread alerts and "Dismiss" for any alert not yet dismissed. Their accessibility labels include that alert's reason and time, so cards with the same title are distinguishable (fixed after review: they were identical).
  - **Not connected** to Room, `SessionDisplay` or navigation.

**Tests.**
- JVM: `AlertStateAndPresentationTest` (7) and `DeliveryAndMon004Test` (10), plus the Phase 1 Monitoring tests (23). They cover:
  - ordering and owner separation; read transitions, including replays and real changes after clock rollback;
  - stale, duplicate and unmatched attempt results; claims, leases and recovery;
  - budget exhaustion and lowered budgets; counts near `Int.MAX_VALUE`; malformed states;
  - due selection; notification privacy; MON-004 recording idempotency and ownership.
- Compose: `AlertsListTest` (4), standalone with in-memory data. Its dismiss test targets one specific card and checks that the other alerts are unchanged.

**Phase 2B database responsibilities (required; not implemented).**
1. **Claiming:** atomically claim a due delivery with one conditional update that sets the next attempt generation and a lease expiry (for example `UPDATE … SET state='IN_FLIGHT', generation=generation+1, leaseUntil=? WHERE id=? AND (state='PENDING' AND nextAttemptAt<=? OR state='IN_FLIGHT' AND leaseUntil<=?) AND attempts<?`), so two workers cannot both claim the same attempt.
2. **Completing:** accept a result only with a conditional update matching the current generation and in-flight state (the holder of the current generation).
3. **Recovery:** reclaim expired leases (the expired attempt counts as made).
4. **Concurrency tests:** prove that two concurrent claims yield exactly one winner.
5. **Validation at the Room boundary:** revalidate state consistency and channel/outcome compatibility when reading or updating rows, and treat hydrated rows as untrusted until validated.
6. **Read state:** apply seen/dismissed as conditional, owner-scoped updates (`WHERE id=? AND userId=? AND state=…`).
7. **Designees at creation:** validate ownership and consent through an authoritative account-scoped database query before creating delivery rows.
8. **Designees at delivery:** recheck eligibility (still owned, still opted in, address present) immediately before each delayed designee attempt; skip with a structured code if not.
9. **WorkManager:** provides retry and recovery opportunities, not guaranteed delivery timing.
10. **Handoff is not receipt:** keep a successful handoff (`HandedOff`) distinct from confirmed recipient receipt, which PHMS cannot observe.

**Remaining for Room v10 (Phase 2B, after Prabin and Mark confirm the version and ownership).**
- `alerts` and `alert_deliveries` entities, DAOs and `MIGRATION_9_10` with migration tests.
- A private transaction-bound `MonitoringEventWriter` inside `VitalSignsRepository`.
- Calling `Mon004Recording` from `VitalSignsService` inside the transaction.
- An owner-scoped alerts query through `SessionDisplay`, read-state writes, and the Alerts screen in navigation.
- The rollback, concurrency, mismatch, unauthorized-designee and escaped-writer instrumentation tests listed in Phase 1.

**Remaining for notifications and Communication.**
- WorkManager (dependency approval).
- `POST_NOTIFICATIONS` and the notification channel (manifest approval).
- Draining due deliveries with `DeliveryRules`/`LocalNotificationPlan`.
- Designees and `AlertSender` (Communication); the COMM-005 e-mail/SMS approach.

## Monitoring Phase 2B, durable MON-004 on a PROPOSED Room v10 (`feature/monitoring-room-v10`, from `5a81580`)

**Provisional version.** Room **v10** here is a proposal developed on an isolated branch. Prabin and Mark have not confirmed the next migration number, so it is **not reserved**, must not be merged as-is, and will be renumbered or combined with their schema changes when the sequence is coordinated. Before this work every local and remote branch was at v9 (migrations through `MIGRATION_8_9`); no conflicting v10 existed.

**Schema (`MIGRATION_9_10`, additive only; SQL identical to the exported `10.json`; all v9 tables unchanged):**
- **`alerts`:**
  - Columns: `id`; `userId` (FK `users` CASCADE); `type`; `eventKey`; `sourceId`; `sourceRevision`; `sourceCode`; `occurredAt` (signed); `detectedAt`; `urgency`; `seenAt`/`dismissedAt` (nullable).
  - Indexes: unique (`userId`, `eventKey`), plus (`userId`, `detectedAt`).
- **`alert_deliveries`:**
  - Columns: `id`; `alertId` (FK `alerts` CASCADE); `channel`; `recipientKey`; `state` (PENDING, IN_FLIGHT, COMPLETED, SKIPPED, EXHAUSTED, QUARANTINED); `attempts` (attempts made, or the attempt's generation); `nextAttemptAt`; `claimedAt`/`leaseUntil`; `lastFailureCode`; `resultCode`; `finishedAt`; `rowVersion`.
  - **No `userId` column.** A delivery's owner is always its parent alert's `userId`. A delivery therefore cannot belong to a different account than its alert: a "Bob-owned delivery of Alice's alert" cannot be written at all. Deleting an account cascades users → alerts → alert_deliveries.
  - Indexes: unique (`alertId`, `channel`, `recipientKey`), plus (`state`, `nextAttemptAt`) and (`state`, `leaseUntil`).
- **No health details:** only owner ids, opaque source ids, timestamps and structured codes. No values, units, limits, names or free text.

**Implemented.**
- **MON-004 recording in the reading's transaction.** `VitalSignsRepository.VitalsTransaction` gains a private `monitoring: MonitoringEventWriter` with the same guards as the other operations (open flag, owning thread, active Room transaction, session check).
  - `VitalSignsService.record` (new out-of-limit reading) and `edit` (only an in→out transition) call `Mon004Recording.recordInTransaction` inside `inTransaction`. The alert and its owner-notification delivery commit or roll back with the reading, and the final in-transaction session check stays the authorization point.
  - Insert-or-ignore on the unique (owner, event key) index is the deduplication authority; deliveries are inserted only with a new alert.
  - An alert persistence failure rolls back the reading (the save reports `Failed`).
  - The post-commit `VitalAlertHandoff` is now only a wake-up hint: production passes `VitalAlertHandoff.NoDeliveryWorker` because no worker exists yet.
- **`MonitoringRowMapper`:** validating, untrusted-row mapping. Malformed rows map to null, so they are never shown or claimed. These include:
  - bad state combinations, unknown codes and rows that do not round-trip;
  - an event key that does not match its source;
  - read-state inconsistencies.

  Deliveries are always read joined to their **whole parent alert** (columns prefixed `alert_`). The mapper first requires the joined alert to be the row that `alertId` names and to be a valid alert itself. Only then does it take the owner and event identity from that parent, so a delivery of a malformed alert is itself malformed. Only MON-004 vital events are persistable so far.
- **`MonitoringRepository`** (Alerts screen; session-bound like Vital Signs):
  - Owner-scoped, newest-first observation as session-tagged snapshots.
  - `markSeen`/`dismiss` use the Phase 2A reducer and a **conditional, owner-scoped update** (it writes only if `seenAt`/`dismissedAt` still match what was read), with session checks before the write and at the end of its transaction.
- **`AlertsScreen`** (dashboard **Alerts** card and drawer entry, in place of "Monitoring · Coming soon"):
  - Renders only `SessionDisplay.displayed()` via the Phase 2A `AlertsList`, with a "Show dismissed" toggle.
  - A render-time gate shows only "Your session ended" after logout, expiry, an account switch or a re-login.
  - Read state persists across restarts.
  - On-screen note: alerts to contacts are not sent yet.
- **`AlertDeliveryStore`** (background-ready; no worker runs yet):
  - Uses persisted owners only (the parent alert's `userId`); each `Claimed` result carries that `ownerId`.
  - **Claim:** the pure `DeliveryRules.claim` decision, saved as a **compare-and-set on `rowVersion`** inside a transaction, so concurrent claims yield exactly one winner, including across separate Room instances on one file. It recovers expired leases (the expired attempt counts as made) and persists budget exhaustion.
  - **Complete:** accepted only from the current generation's token (stale, unmatched and duplicate results write nothing), then saved as a compare-and-set. It schedules retries and records completed, skipped and exhausted states durably.

**Delivery queue (`claimDue`).**
- **Selection:** candidates are PENDING rows with `nextAttemptAt <= now`, and IN_FLIGHT rows with `leaseUntil <= now` (or a missing lease, which is malformed), **whatever their attempt budget**.
- **Order and paging:** rows are ordered by due time (`readyAt`: the retry time for PENDING, the lease expiry for IN_FLIGHT), then by `id`. Pages come through a keyset cursor (`readyAt`, `id`), and the cursor only moves forward. A scan stops when `limit` rows are claimed, a page is empty, or `maxScan` candidates have been examined (default 1,000, in pages of 50), so it always terminates. Later scans resume naturally, because resolved rows leave the queue.
- **Resolution:** every candidate is resolved as it is met, so no class of row can starve the queue:
  - **claimed;**
  - **finalized as `EXHAUSTED`** when its budget is used: a PENDING row at `maxAttempts`, or an **expired final attempt**;
  - **`QUARANTINED`** when it does not validate, including a malformed parent alert. A compare-and-set takes it out of the queue with its other columns kept for diagnosis. It is never decoded into a delivery, claimed or sent.
- The result is a `ClaimBatch`: the claims plus counts of exhausted, quarantined, lost-race and scanned rows.

**Leases and clocks.**
- **Pre-send check:** a worker must call `isLeaseCurrent(deliveryId, token, now)` (pure rule `DeliveryRules.mayStartSend`) immediately before any external send, and must not send when it returns false. It is true only for the current in-flight generation, with `claimedAt <= now < leaseUntil`. The check narrows, but cannot close, the window in which a lease expires mid-send.
- **Late results:** a result that arrives after its lease expired but **before** any reclaim is still accepted, because the attempt may have reached its target, so recording what happened beats a blind retry. Once another attempt has been claimed, the older result is rejected as `STALE_ATTEMPT`.
- **Clock rollback:** a completion time earlier than the claim is clamped to the claim time. A final state is never recorded before its attempt began, and retry times are computed from the clamped time.
- **Overflow:** lease and retry arithmetic saturates at `Long.MAX_VALUE`. A claim at exactly `Long.MAX_VALUE` is rejected, because no lease could end after it.
- **No exactly-once claim:** processing is at-least-once. A target can occasionally receive a duplicate, and no delivery timing is guaranteed.

**Tests (instrumented).**
- `MonitoringDeliveryQueueTest` (raw SQL and two Room instances):
  - **Ownership:** there is no owner column, so an Alice alert with a Bob-owned delivery cannot be written; Bob's owner-scoped query cannot reach it; claims carry the parent's owner.
  - **Integrity:** orphan inserts and updates are rejected by the foreign key; a valid owner-matched raw insert still works; deletion cascades with `foreign_key_check` clean.
  - **Malformed parents:** deliveries of alerts with a bad urgency, unknown type, inconsistent read state or a mismatched key are quarantined, never claimed.
  - **Queue:** a full page of malformed rows followed by valid due rows; over-budget rows finalized with valid rows behind them claimed; an expired final attempt recovered as exhausted; due-time-then-id ordering independent of insertion order; a bounded, resumable scan; 4 competing scanners with no duplicate successful claims.
  - **Leases:** a late result accepted until a reclaim, then rejected as stale; the pre-send check; completion clamped to the claim time; `Long.MAX_VALUE` lease saturation and the rejected last instant; exactly one winner per attempt across two Room instances on one file.
- `MonitoringPersistenceTest` covers, through the real service and repository path:
  - success committing the reading, the alert and its delivery together; a failure at the **delivery** write committing none of the three; a logout landing **after the delivery insert** but before the final authorization committing none of the three;
  - v9→v10 migration preserving users, a 1900 reading and limits, with no retroactive alerts; fresh v10 cascade foreign keys;
  - an alert created in the reading transaction with one owner delivery; a historical reading's alert time;
  - alert-table failure rolling back the reading; an ended session saving nothing;
  - in→out→out→in→out producing two alerts; 8 concurrent edits producing one alert; duplicate keys rejected by the database (including raw SQL);
  - writer owner binding and escape (after its transaction and inside another);
  - owner-scoped, persistent and conditional read state; a logged-out repository blocked; account deletion cascades;
  - competing claims with one winner; lease expiry and stale results; retry and exhaustion persistence; malformed rows never claimed.
- `AlertsScreenTest`: persisted alerts, mark seen and dismiss persisted, show dismissed, the empty state, and logout, account switch and re-login clearing the screen.
- `AlertsNavigationTest`: Vital Signs out-of-limit reading → dashboard Alerts card → mark seen → drawer Alerts → logout.
- The existing migration and Vital Signs tests were updated for v10 and the extra statements in the reading transaction. Tests whose names still said "Version9" were renamed to "CurrentVersion".
- JVM `DeliveryLeaseBoundaryTest`: covers the pre-send rule, late results, completion clamping and the `Long.MAX_VALUE` boundary.

**Authentic v9 → v10 upgrade (`docs/verification/v9-to-v10-upgrade/`).**
- **Baseline:** the unmodified `5a81580` app (Room v9), built from `git archive` with only the fixture tests added.
- **Populate:** on a clean emulator, it filled its real `phms.db` through its own production classes, covering all eleven v9 tables for two accounts, including vital readings and custom limits.
- **Upgrade:** this branch's app was then installed over it with `adb install -r` (no uninstall, no data deletion). The production open path migrated the file.
- **Results:**
  - every v9 row and definition is unchanged (same row SHA-256);
  - only the two Monitoring tables and their five indexes were added, empty;
  - both accounts sign in with their original passwords;
  - vitals and custom limits are served by the v10 classes;
  - a new out-of-limit reading records an alert with its delivery;
  - deleting an account cascades through vitals, limits, alerts and deliveries.
- **Retained:** command outputs and non-sensitive evidence (counts, hashes, flags) only. No database copies or credential bytes are kept.
- **Limits:** one emulator run with fixture data. Migration time on large databases was not measured, and the run must be repeated if v10 is renumbered.

**Still incomplete. MON-004 is NOT complete:** its SRA post-condition requires the alert to be "shown to the user **and sent to designees through Communication**".
- No designee delivery: Communication, emergency contacts and `AlertSender` don't exist.
- No device notification: no WorkManager worker, `POST_NOTIFICATIONS` permission or notification channel. Owner deliveries stay `PENDING` in the database.
- MON-001, MON-002 and MON-003 are not implemented (they depend on Mark's Medication data).

**Dependencies.**
- **Prabin and Mark:** the final migration number and order (and any combined schema change).
- **Mark:** medication ids, `dose_events` and the missed-dose operation for MON-002/003.
- **Communication:** designees, the account-scoped designee query and `AlertSender`.
- **Team:** approval for the WorkManager dependency and the notification permission.

## Monitoring Phase 2C, owner-local notifications and background delivery (`feature/monitoring-notifications`, from `f0a23e4`)

**Status.** MON-004 alerts are now also offered to their owner as a device notification, on a best-effort basis. **MON-004 remains incomplete:** its SRA post-condition also requires sending the alert to designees through Communication, which does not exist. MON-001 to MON-003 are not built. Room v10 is still **PROVISIONAL**. This phase changes neither the schema nor the migration (the `10.json` identity hash is unchanged). It adds DAO queries and three enum values stored in existing TEXT columns: `FailureCode.NOTIFICATIONS_BLOCKED`, `SkipCode.ALREADY_VIEWED` and `SkipCode.EXPIRED`.

**Components (one queue, one database, no SessionManager).**
- **`OwnerNotificationProcessor` (`data`)** drives the existing `AlertDeliveryStore`, so no second queue exists. Each run:
  - applies the 24-hour expiry;
  - processes up to 50 deliveries **one at a time**;
  - cancels stale notifications.

  It returns counts only.
- **`MonitoringDeliveryWorker` (`CoroutineWorker`)** runs the processor. It takes **no input data**: nothing about an alert, owner or reading passes through WorkManager. It returns `success` (delivery retries use the queue's own backoff), or `retry` only when storage is unavailable.
- **`MonitoringWork`** handles scheduling:
  - **Periodic:** unique `phms-monitoring-delivery-periodic` (KEEP), every **15 minutes**, Android's minimum and often later (Doze, App Standby, battery saver). WorkManager keeps it across reboots. It recovers expired leases, retries due failures, resumes deliveries that waited while notifications were blocked, applies expiry, cleans up notifications, and catches any missed wake-up.
  - **Wake-up:** unique one-time `phms-monitoring-delivery-wake` (KEEP), so duplicate requests coalesce into one pending run. A request that arrives while a run is in progress is dropped, and the periodic run covers it. Wake-ups are requested:
    - by the Vital Signs post-commit handoff (only after the reading's transaction has committed; it ignores the event's contents);
    - at app start;
    - on every foreground resume when needed (see recovery below);
    - after a seen or dismiss change has committed;
    - after an account deletion.
  - **Startup (`MonitoringWork.start`):** registers the periodic work, creates the channel and requests one wake-up, as independent steps. A notification-service error can never prevent periodic recovery from being registered.
- **`AndroidOwnerNotifier` / `OwnerNotifier`:** the injectable Android boundary for availability, posting, listing active notifications and cancelling.

**Channel restriction.** `AlertDeliveryStore.claimDue` requires a channel, and the DAO filters on it. Only `LOCAL_NOTIFICATION` rows are claimed, expired, posted or completed by this worker. `DESIGNEE_SMS`/`DESIGNEE_EMAIL` rows are never touched, and no SMS or e-mail code exists.

**One delivery at a time (mid-run permission changes).**
- **Re-check before every claim:** availability (permission, app setting, channel) is re-read before **every** claim, and only one delivery is claimed at a time. A run that finds notifications blocked claims nothing more, so no claimed batch can be stranded and no attempts are spent on deliveries that were never attempted.
- **Release:** a claim that is not attempted is returned with `AlertDeliveryStore.release` (`DeliveryRules.release`), a compare-and-set on the claimed generation, so it can never undo another worker's claim. This covers notifications blocked during the lookup, a stopped worker, a cancelled coroutine (released under `NonCancellable`) and a lease that expired before posting. The release restores the previous attempt count. The previous failure code is not stored with an in-flight row, so a restored count above zero records `NOTIFICATIONS_BLOCKED`; this is a diagnostic approximation only.
- **Blocked during the post itself:** if Android refuses inside the post call (`SecurityException`), that one attempt is recorded as `PENDING / NOTIFICATIONS_BLOCKED` with backoff, and the run stops.
- **No busy loop:** while notifications are blocked, nothing is claimed. Runs happen only on wake-ups and the periodic schedule.

**Pre-send validation.**
- **Final lookup:** after the claim, the processor does one fresh lookup (`AlertDeliveryStore.current`: the delivery together with its parent alert). Then, synchronously and immediately before `NotificationManager.notify`, it checks that:
  1. the coroutine is not cancelled and the worker is not stopped;
  2. the delivery and its account still exist;
  3. it is still the claimed generation, with an unexpired lease at a **newly sampled** clock value (`DeliveryRules.mayStartSend`);
  4. the alert is still unread and not dismissed;
  5. the alert is still under 24 hours old;
  6. notifications are still available (permission, app setting, channel).
- **Outcome when a check fails:** nothing is posted. The claim is released, or the delivery is finalized as `SKIPPED / ALREADY_VIEWED` or `SKIPPED / EXPIRED`.
- **The unavoidable race:** the final database check and Android's notification side effect are not atomic. In the milliseconds between them the owner may view the alert, the account may be deleted, settings may change, or the lease may lapse. The next run's reconciliation then cancels such a notification, and a late result from a reclaimed attempt is rejected as `STALE_ATTEMPT`. Delivery is **at-least-once and best effort**: a post means "handed to Android", never "seen by the user", and a duplicate is possible (it replaces itself, see identity).

**24-hour expiry (approved product rule).**
- **Rule:** an owner-local notification is offered only for an alert **detected** less than 24 hours ago (`OwnerNotificationExpiry`, `MAX_AGE_MILLIS = 86 400 000`). Age is measured from `alerts.detectedAt` (save time), never from the reading's measurement time, so a historical reading saved now is still notified. **Exactly 24 hours old is expired.**
- **Future detection times:** a detection time in the future (the clock moved back) counts as age 0, so it is never expired early. Under the Phase 2A rule, its delivery becomes due at that time.
- **How expiry runs:** at the start of **every** run, before the availability check, so it also runs while notifications are blocked. Re-enabling notifications after several days therefore releases no backlog. Matching PENDING deliveries, and IN_FLIGHT deliveries with expired leases, are finalized as `SKIPPED / EXPIRED`:
  - without an attempt (the attempt count is kept, and may be 0);
  - with the alert kept and still visible in the app;
  - with live leases and other channels untouched.

  The same check runs again just before posting. The arithmetic cannot overflow (both times are non-negative epoch milliseconds).

**Delivery semantics.**

| Situation | Result |
| --- | --- |
| Posted to Android | `COMPLETED / POSTED_LOCALLY`: handed to Android, **not** proof the user saw it |
| Blocked before claiming | Nothing claimed; stays `PENDING`; resumes on a later run once allowed |
| Blocked, stopped, cancelled or lease lapsed after claiming but before posting | Released: back to `PENDING` with no attempt spent |
| Blocked inside Android's post | `PENDING / NOTIFICATIONS_BLOCKED` with backoff (one attempt); run stops |
| Temporary notification-service failure | `PENDING / TRANSIENT` with backoff; `EXHAUSTED` after the retry budget |
| Owner already viewed the alert | `SKIPPED / ALREADY_VIEWED`; nothing posted |
| Alert detected 24 hours ago or more | `SKIPPED / EXPIRED`, attempt count unchanged; alert kept |
| Process death after claiming | `IN_FLIGHT` until the lease (5 min) expires, then reclaimed by a later run (that attempt counts as made) |
| Late result after another worker reclaimed | Rejected as `STALE_ATTEMPT`; the newer attempt is untouched |
| Malformed row | `QUARANTINED`; never posted |

**Notification identity (lossless).**
- **Tag and id:** each delivery has its own notification, with tag `phms-monitoring:{full delivery id}` and the fixed id `OwnerNotifications.NOTIFICATION_ID` (1).
- **One identity everywhere:** the same identity is used for posting, listing (`activeDeliveryIds`), reconciliation and cancellation, and `deliveryIdOf` is the exact inverse of `tag`. Distinct deliveries, for example ids 1 and 2 147 483 648, can never collide.
- **Consequences:**
  - cancelling one never touches another (or another account's);
  - the identity is stable across process restarts (it comes from the persisted row);
  - a duplicate attempt replaces its own notification instead of stacking.
- **Privacy:** the tag holds only the opaque delivery row id (never displayed): no owner, alert type or health data. Notifications are grouped and use `setOnlyAlertOnce`.

**Notification permission, channel and recovery.**
- **Channel:** `monitoring_alerts` ("PHMS alerts", default importance), created at app start and before every availability check. Android keeps the user's channel settings.
- **Availability** is evaluated in this order: Android 13+ without `POST_NOTIFICATIONS` → `PERMISSION_DENIED`; app notifications off → `APP_NOTIFICATIONS_OFF`; channel importance NONE → `CHANNEL_BLOCKED`. Android 8 to 12 has no runtime permission.
- **Request:** made only when the user taps "Turn on notifications" on the Alerts screen; PHMS never asks at startup. After a denial, which is remembered across restarts in a one-flag preference with no health data, PHMS only offers "Open notification settings" (app settings, or the channel's settings when it is blocked).
- **Recovery:**
  - `MainActivity.onResume` calls `MonitoringWork.resumeIfAllowed` on every foreground resume, including the return from Android's notification settings. If notifications are available and an owner delivery is waiting, or a PHMS notification is showing (cleanup), it requests one coalesced wake-up.
  - It does not depend on the Alerts screen being composed or on observing a transition. The periodic run still recovers anything missed.

**Notification cleanup and accounts.**
- **Which notifications are cancelled:** each run cancels PHMS notifications whose delivery no longer exists (account deleted, cascading users → alerts → alert_deliveries) or whose alert the owner has seen or dismissed. It matches by full delivery id, so another account's notification is never cancelled.
- **Seen or dismiss:** after one of these changes **commits**, the Alerts screen requests a coalesced wake-up, so the cancellation normally happens within seconds. Android scheduling may delay it; the periodic run is the fallback, and nothing is cancelled before the change commits.
- **Deletion:** account deletion also requests a wake-up. Deliveries cannot be orphaned (foreign-key cascade).
- **Ownership:** comes only from the parent alert, and a token for one delivery cannot complete another (`WRONG_DELIVERY`). Processing needs no login, because the deliveries were authorized when the owner saved the reading and the notification reveals nothing. Logout, re-login and account switching therefore do not affect it, and it never touches any session.

**Privacy.**
- **Text:** always the generic `MonitoringNotificationText` (title "PHMS", body "You have a new PHMS alert. Sign in to view it."), with `VISIBILITY_PRIVATE` and an identical public version. No readings, units, limits, vital or medicine names, contacts or user ids appear in the text, intent, tag, WorkManager data or `RunSummary`, and nothing is logged.
- **Tap:** opens `MainActivity` exactly as the launcher does, through an immutable `PendingIntent` with no extras or data. The app shows sign-in, or the signed-in account's own dashboard. A tap never shows another account's alerts and never bypasses the session checks.

**Best effort.** Android may delay or batch background work, and user or system settings may suppress notifications. PHMS guarantees neither delivery time nor visibility. The alert itself is always durable and visible in the app.

**Tests.**
- **JVM `OwnerNotificationRulesTest` (6):**
  - availability by SDK and settings;
  - lossless tag identity (1, Int.MAX_VALUE, Int.MAX_VALUE + 1, Long.MAX_VALUE, malformed tags);
  - the 24-hour boundary (1 h, 23 h 59 min, exactly 24 h, over 24 h, future, overflow);
  - release and expire transitions;
  - the new codes.
- **`OwnerNotificationProcessorTest` (26, real Room, deterministic notifier):**
  - **Posting:** posting with no session; the post-commit handoff.
  - **Mid-run blocking:** notifications **blocked after the first of five posts**, where the remaining four stay `PENDING(0)` with an unchanged row version and are later posted as attempt 1; blocked before claiming, during the lookup (released), and inside the post.
  - **Pre-send checks:** cancellation, stop, seen, lease expiry and account deletion during the suspended claim-to-post window; deletion while posting; a late result after reclaim.
  - **Retries and recovery:** backoff and exhaustion; process death after posting (same identity, no stacking); two competing workers; quarantine.
  - **Identity:** ids 1 and Int.MAX_VALUE + 1 for two owners, with restart simulation and deletion.
  - **Accounts and privacy:** SMS rows untouched; another account's login irrelevant; cross-account token rejected; already-viewed skip and cleanup; deletion cleanup; summary privacy.
  - **Expiry:** 1 h, 23 h 59 min, exactly 24 h, over 24 h, a historical measurement saved recently, a future detection, many stale with one fresh, restored after three days, expiry while blocked with attempts kept and e-mail untouched, and expiry during the lookup.
- **`OwnerNotifierAndroidTest` (8):**
  - a real post (generic content, private visibility, immutable intent, tag), then cancellation;
  - real ids 1 and Int.MAX_VALUE + 1 as distinct notifications across a simulated restart;
  - denied, disabled and blocked settings never posting;
  - the resume-recovery decision;
  - **`MainActivity` registering periodic work and requesting recovery again on a later resume;**
  - WorkManager executing the production one-time request, and the periodic request via `TestDriver`;
  - worker `success` and `retry`;
  - the tap opening only sign-in.
- **`NotificationTapSessionTest`:** a tap while another account is signed in never shows the owner's alert.
- **`AlertNotificationCardTest`:** each card state.
- **Real lifecycle (`docs/verification/phase2c-workmanager/`):** on the emulator, with the real WorkManager and NotificationManager:
  - a claim held by a dead process is not spent while permission is denied;
  - after permission is granted and the warm app is resumed, it is recovered as generation 2 and posted once;
  - periodic work stays registered at 15 minutes;
  - account deletion cancels the real notification.

  Android 8 to 12 was not verified on a device; only API 37 images are available here.

**Remaining for MON-004 and team decisions.**
- **Communication:** designee delivery, `AlertSender`, emergency contacts and the account-scoped designee query.
- **Prabin and Mark:** the final migration number.
- **Team:**
  - whether a tap should open Alerts directly after sign-in;
  - whether one notification per delivery (current) should become one per account or per run.

## Integration: Monitoring with Medication and Communication (`integration/monitoring-medication`)

**Branch.** Merge commit `6dedc3a` joins `165c14e` (Monitoring Phase 2C) and `d81ba78` (Mark's Medication and Communication) over their common ancestor `f0a23e4`. The fixes below are integration work on this branch only; neither feature branch was changed. **Room v10 and v11 remain PROPOSED** until Prabin confirms the numbering.

**Room v11.**
- **Schema:** `MIGRATION_10_11` adds `care_records` (owner foreign key with cascade delete, `userId` index) and nothing else. All 13 v10 tables are byte-identical in `11.json` (identity `9f3d93bf…`), which is now committed.
- **Migration SQL:** aligned with the exported `11.json`, as every other migration is. The previous statement was structurally equivalent and differed only in quoting and spacing.
- **Tests:** `PhmsDatabaseMigrationTest` checks that v11 only adds `care_records`. Both manual upgrade verifiers (v8 → current, v9 → current) now expect the v11 identity and objects.
- **Authentic upgrade:** an install-over from the committed `165c14e` v10 app is recorded in `docs/verification/v10-to-v11-upgrade/`.

**Missed doses (MON-003 / MED-005): the confirmed defect and its fix.**
- **Defect:** Mark's missed-dose path inserted an alert directly through `MonitoringDao`. `MonitoringRowMapper.alertEntity` accepted only vital events, so it threw, the whole transaction rolled back (the status stayed "Recorded"), and the exception escaped uncaught from both the screen and the reminder receiver. Even if the insert had succeeded, the mapper could not decode a missed-dose alert, so it would have been hidden from Alerts and its delivery quarantined.
- **Mapper:** `MonitoringRowMapper` now persists and decodes `MISSED_DOSE` alerts in the existing columns:
  - `sourceId` = the dose's `care_records` id;
  - `sourceRevision` = 0;
  - `sourceCode` = the structured token `DOSE`;
  - `occurredAt` = the scheduled time; `detectedAt` = when the dose was recorded missed;
  - event key `v1:missed-dose:{id}`.

  No medicine name, dosage or free text enters Monitoring, and no schema change was needed. Medication conflicts remain non-persistable, because no approved interaction source exists.
- **Recording:** `MonitoringRecorder.recordInTransaction` is the one Monitoring-owned recording path. It must run inside the source change's transaction and inserts the alert plus its initial deliveries, deduplicated by the unique (owner, event key) index. The Vital Signs writer now delegates to it as well.
- **The transition:** `MedicationDoses.finish` commits atomically:
  - the status compare-and-set (`Recorded` → final);
  - the taken acknowledgement time;
  - the missed-dose event;
  - the next dose (with a fresh reminder count).

  A failed alert or delivery insert rolls everything back. Duplicate or concurrent callbacks, including a taken/missed race, change the dose exactly once and create one alert.
- **Callers:**
  - **Interactive:** `MedicationRepository.markTaken`/`markMissed` re-check the session inside the transaction, so a logout before commit commits nothing.
  - **Background:** reminders take the owner from the stored row.
  - **Failure handling:** failures are shown to the user ("Could not update this dose") or retried by the receiver; never treated as success.
- **Result:** missed-dose alerts appear in Alerts ("Missed dose", "A scheduled dose was recorded as missed.") and are posted by the owner-notification worker like any other owner delivery, under the same 24-hour expiry.
- **Stable references:** the dose reference is the `care_records` row id. There is **no medication-series id** in v11, because each dose row copies the medicine's title. A series id needs a schema decision (see below).

**Medication reminders (MED-003 / MED-005).** AlarmManager (`setAndAllowWhileIdle`, inexact) is kept; there is no second scheduler and no second Monitoring queue. **Room is authoritative:** `MedicationReminderEngine` decides from the stored row only, with the owner taken from the persisted `userId`.

- **Scheduling recovery (Codex HIGH 1).**
  - **Idempotent re-arm:** `rearmAll` gives every open dose of every account exactly one alarm (one PendingIntent per dose, replaced, never duplicated), at a wake time computed from the row: the dose time, the end of a live reservation, or the next reminder time.
  - **When it runs:** at app start, after `BOOT_COMPLETED`, after an account deletion, and **in the existing 15-minute WorkManager job** (`MonitoringDeliveryWorker` maintenance). Recovery therefore never depends on the Medication screen.
  - **What it recovers:** a first dose or successor dose committed when the process died, or AlarmManager failed, before its alarm was armed.
  - **In the UI:** a saved dose whose alarm fails reports "Schedule saved. Its reminder could not be set right now; PHMS will set it automatically. Do not add it again." The form closes, so the dose is not saved twice. A recorded dose whose successor alarm fails reports "Dose recorded…" in the same way.
- **Reservation, post and finalize (Codex HIGH 2).** The database update and Android's post cannot be atomic. Each reminder is therefore four steps, and the persisted count (`reminders`) means reminders **accepted by Android**, not reminders seen.
  1. **Reserve:** a compare-and-set writes a reservation (`reservation`, `reservedAt`) into the dose, so only one callback may post. The next attempt's alarm is armed immediately.
  2. **Recheck** immediately before posting: the dose still exists and is still open, its account still exists, and the reservation is still this callback's. Otherwise nothing is posted (a dose taken, missed or deleted meanwhile is never reminded).
  3. **Post:** `ReminderNotifier.show` returns `Posted`, `Blocked` or `Failed`.
  4. **Finalize:** a compare-and-set on the reservation. Only `Posted` increments the count and sets `lastReminder`. `Blocked` or `Failed` releases the reservation and counts nothing (blocked is re-checked after 15 min; failed is retried at the armed alarm). If the dose changed during the post, the posted notification is cancelled.
- **Interruptions:**
  - after (1): the reservation expires after 60 s and is retaken;
  - after (3): the reminder was accepted but not counted; the next attempt re-posts under the same tag and counts it.

  The count can therefore be low by one, never falsely exhausted.
- **Duplicates:** simultaneous duplicates lose the reservation. A late duplicate within the interval sees `lastReminder` and only re-arms.
- **The unavoidable race:** the last database check and Android's post are separate steps, so a dose finished in between may briefly show a reminder; finalization or reconciliation then cancels it.
- **Missed, overdue and blocked are distinct.** MED-005's pre-condition is "Reminder was sent and not answered".
  - **Overdue:** a scheduled dose becoming overdue is not by itself a missed dose.
  - **Missed (`Missed (unacknowledged)`):** only after **five reminders accepted by Android** have gone unanswered (the interval after the fifth has passed). Only this, or a user-recorded `Missed (self-reported)`, records a MON-003 Monitoring event.
  - **Blocked:** a reminder that could not be posted is never counted. While notifications are blocked, the dose stays open and is re-checked.
  - **Overdue limit:** a dose still open **24 hours** after its time with fewer than five reminders delivered becomes `Overdue (reminders could not be delivered)`. This is **not** missed: no Monitoring event, no escalation, and its time and counts are kept for later policy decisions. Its successor is created.
  - The overdue limit and any escalation of undelivered reminders are **team decisions**: the SRA does not define them.
- **Daily recurrence.** The successor of a dose scheduled at T and finished at N is the first daily occurrence after T whose reminder window (5 × 5 min) has not already passed (≥ N − window), within the date range.
  - Normal or hours-late finishes give the next day.
  - A finish days late (device off) skips occurrences whose window passed, giving one successor and no backlog of overdue doses or missed alerts.
  - Skipped occurrences are not recorded; whether to record them is a **team decision**.
  - Concurrent finishes create one successor. Reboot recovery re-arms the open dose from Room.
- **Other cases:**
  - early alarms re-arm to the dose time;
  - finished doses clear their reminder;
  - receiver failures are retried and never crash the process or count as success;
  - after an account deletion its doses are gone, a leftover alarm fires once as a no-op, and reminder notifications are reconciled.
- **Interval:** 5 minutes (Mark's prototype used 60 s), a team decision; the SRA sets none.
- **Privacy:** generic text (title "PHMS", body "You have a medication reminder. Open PHMS to review it."), `VISIBILITY_PRIVATE`, the launcher's tap intent, and only the dose id in the alarm's data URI. **SRA conflict (team decision):** MED-003 says the notification "shows the user's name". It is omitted here, as directed, under the project's notification privacy rule.
- **Device evidence:** `docs/verification/medication-reminder-recovery/`, on the emulator with the real AlarmManager:
  - a committed dose with no alarm is re-armed at app start (0 → 1), stays at one alarm on repeated starts, and is recovered after a force-stop;
  - it then fires and posts a counted reminder.

  An actual device reboot was **not** tested; boot recovery is covered by simulated tests only.

**Session security (Medication and Communication screens).**
- **Repositories:** both screens now use session-bound repositories (`MedicationRepository`, `CommunicationRepository`) created per login with `SessionBinding.of(login, userId)`, like Vital Signs and Alerts.
- **Rendering:** records render only from `SessionDisplay.displayed()`. A render gate shows only "Your session ended" after logout, idle expiry, an account switch or a new login to the same account.
- **Writes:** every write re-checks the session at the end of its transaction.
- **Communication alerts:** Communication lists only alerts that validate through the shared mapper, by their generic title; database ids are no longer shown.

**Communication boundaries (unchanged functionality, accurately described).**
- **No sending:** it opens the device's e-mail, SMS or phone app (`ACTION_SENDTO` / `ACTION_DIAL`). This is a manual **hand-off**: PHMS sends nothing and cannot observe whether a message was sent or delivered. Opening an e-mail composer is recorded as `Composer opened (not confirmed sent)`. Text messages and calls are not recorded.
- **Replies:** recorded by hand; nothing is received.
- **Contacts:** the user's **doctors**. They are not designated emergency contacts, and no designee opt-in or consent exists, so `AuthorizedDesignees` stays `none` and no `DESIGNEE_SMS`/`DESIGNEE_EMAIL` delivery is ever created.
- **Alert forwarding:** manual only, with generic text.
- **History:** e-mail and SMS hand-offs are recorded as `Composer opened (not confirmed sent)`. The write starts before the screen can be left and finishes even if it is; a failed write is reported ("could not be added to the history") instead of hidden.

**Schema decisions required (not implemented).**
- **Designees:** account-scoped emergency contacts with per-channel opt-in and consent (for example `emergency_contacts`: owner foreign key with cascade, name, phone, e-mail, SMS and e-mail opt-in flags, consent time). This is needed before designee deliveries can be created.
- **Durable outgoing delivery:** the existing `alert_deliveries` rows (channels `DESIGNEE_SMS`/`DESIGNEE_EMAIL`, outcome `HandedOff`) already support it, once designees exist. Automatic SMS would also need the `SEND_SMS` permission and a policy decision; an e-mail sender would need a service.
- **Medication series:** a medication-series id (or a `medications` table) so doses of one prescription share a stable reference, MED-004 "medicine complete" can be determined, and MON-002 can compare medicines.

**Tests.**
- **Codex review follow-up (added):** `MedicationMonitoringTest` now has 25 tests. The additions cover:
  - five accepted reminders then missed, across a simulated reboot;
  - refused (permission lost after reservation), failed and blocked posts never counting;
  - simultaneous and late duplicates;
  - a crash after reservation and after posting, recovered without false counts;
  - a dose taken or an account deleted between reservation and post, and a dose finished during the post (notification cancelled);
  - blocked reminders never becoming missed, and the overdue limit with no Monitoring event;
  - first-dose and successor-dose recovery with idempotent re-arming;
  - an AlarmManager failure after commit;
  - the periodic worker re-arming with no screen or session;
  - bounded daily recurrence (normal, hours late, a day late, days late, boundary, end date) and one successor for concurrent late finishes;
  - composer history as a session-bound hand-off.

  `MedicationCommunicationScreenTest` adds a dose saved whose alarm fails, reported as saved and not offered for re-saving.
- **`MedicationMonitoringTest` (original 16):**
  - atomic status + alert + delivery;
  - **the confirmed rollback regression** (a failed alert insert, and a failed delivery insert, leave the dose "Recorded" with no next dose);
  - the old mapper defect and recording outside a transaction;
  - 8 concurrent taken/missed callbacks (one transition, one alert, one next dose);
  - the daily next dose;
  - Alerts decoding and generic presentation; owner-notification processing; malformed missed-dose rows quarantined;
  - account isolation; ended and replaced sessions; a logout inside the transaction committing nothing;
  - a reminder count persisted across a reboot and missed after 5;
  - duplicate alarms, simultaneous and late within the interval; blocked notifications missing at the window end; early and taken doses;
  - account deletion with reminder reconciliation;
  - old schedule rows decoding.
- **`MedicationCommunicationScreenTest` (3):** owner-only doses, cleared on logout, an account switch and a same-account re-login; a storage failure shown and the dose kept open, then a missed dose shown in Alerts without the medicine name; Communication listing validated alerts generically, without other accounts' doctors, and cleared on logout.
- **Migration:** `PhmsDatabaseMigrationTest` checks v11; the authentic v10 → v11 upgrade is recorded.

## Increment 2 acceptance tests (`feature/integration-acceptance`, from `0372c14`)

- **Matrix:** `docs/acceptance/increment2-acceptance-matrix.md`, mapping each Vital Signs, Monitoring, Medication and Communication requirement to its implementation, its tests and an honest status. No row is ticked.
- **Demo:** `docs/acceptance/emulator-demo-checklist.md`, a reproducible emulator walkthrough with fictional data. It also lists what the demo does **not** show.
- **Journeys:** two app-level journeys run in one `MainActivity` session, on real screens, the app's single login session and the real database. A holding WorkManager and recording notifiers keep them deterministic.
  - **`VitalSignsMonitoringAcceptanceTest`:** an out-of-limit reading on the Vital Signs screen; reading, alert and delivery committed together; the alert on Alerts; posted by the real processor; dismissed and persisted; invisible to another account; removed by account deletion from Settings.
  - **`MedicationMonitoringAcceptanceTest`:** a dose created on the Medication screen; its reminder fired and counted; taken (no alert, reminders stop); a second dose missed (exactly one alert, shown and posted); duplicate callbacks change nothing; invisible to another account; removed by account deletion.
- **Defect fixed:** the dashboard's Alerts card still read "Out-of-limit readings" although it also lists missed-dose alerts since the Medication integration. It now reads "Vital and medication alerts"; the two tests that navigate by that label were updated.
- **Test isolation, not a product defect:** the app's login session is process-wide. A test that ended while signed in, followed by out-of-band deletion of its account, left the next test signed in as a deleted account (its first reading failed a foreign-key check). The acceptance helpers now end any inherited session first and wait for the expected account. In the app, deleting an account signs out first.

## Drug interactions, Stage 1: demonstration engine (`feature/drug-interactions`, from `7504e0b`)

**Status.** A reusable, tested interaction-checking engine only. **Nothing is wired in:** scheduling is unchanged, there is no Verify/Cancel flow and no dose-time check, no conflict alert is recorded, and no designee is notified. MED-002, MON-001 and MON-002 stay incomplete and unticked. Room v11 is unchanged (no entity, migration or `11.json` change).

**SRA check.** The 10/29/2026 SRA Increment 2 document (`CSE 3310 SRA - Increment 2 - PHMS(new).docx`) matches `requirements.md` for MED-001, MED-002, MON-001 and MON-003, with one difference:
- **MON-002:** the SRA says "sends an immediate alert and notifies the individual **or** designees", where `requirements.md` has "to the user **and** designees". Stage 2 designee semantics must follow the SRA wording; confirm with the team.
- **Signature:** that document's approval table lists names but contains no signature text, so its signed status could not be confirmed from the file.
- **Data source:** neither the SRA nor the term project specification names an interaction data source.

**Data: PHMS demo interactions v1 (`DemoInteractionSource`).**
- **Contents:** an in-code fixture of exactly the four entries this contract lists under `drug_interactions` (§3.2), with their written severities:
  - `pdi-1` aspirin + warfarin (life-threatening);
  - `pdi-2` nitroglycerin + sildenafil (life-threatening);
  - `pdi-3` clarithromycin + simvastatin (life-threatening);
  - `pdi-4` ibuprofen + lisinopril (moderate).
- **Identity:** source `phms-demo-interactions`, version `1`; entry ids are opaque and stable.
- **Vocabulary:** the eight starter names.
- **Wording:** display wording names the dataset and its classification only, plus "Demonstration data only. Not a medical reference and not a safety check." No mechanism, dosage or advice.
- **Not clinically validated.** A pair it does not list is never "safe".
- **Design difference (team approval pending):** §3.2 describes a Room `drug_interactions` table. This in-code source is a proposed alternative that avoids a v12 migration; **it does not implement that table**. The engine depends only on `InteractionSource`, so a table-backed or other source can replace it unchanged.

**Explicit results (minimal contract extension).**
- **`InteractionSource.check(pair)`** returns `InteractionLookup`. Its default implementation comes from the existing `lookup()`, so existing sources still compile. The four results:
  - `Listed` (source-stated report);
  - `NotListed` (both medicines known, no entry);
  - `UnknownMedication` (a name outside the source's vocabulary);
  - `Unavailable` (the source cannot answer; `UnavailableInteractionSource` models it).
- **`InteractionMatcher.check(candidate, others)`** returns `InteractionCheck`: the listed findings plus the ids that were not listed, unknown, same-named, or unavailable.
- **Outcomes**, in this order:
  - `LIFE_THREATENING_LISTED`;
  - `LISTED`;
  - `UNAVAILABLE`;
  - `INCOMPLETE` (an unknown medicine was involved);
  - `NONE_LISTED` (every pair checked, none listed; **not** a statement of safety).
- **`conflicts()`** remains, documented as findings-only; callers that decide anything must use `check()`.

**Stable medication-series identity (no schema change).**
- **Definition:** a series is identified by its **first dose's `care_records` row id**. A first dose stores nothing. Every successor created by `MedicationDoses.finish` stores the series it continues in its schedule JSON (`series`), so doses of one recurring medication share one id.
- **Compatibility:** rows written before this field existed decode with the deterministic fallback "series = own row id". A recurring medication that pre-dates the field therefore starts a new series at each such dose, after which its successors keep it.
- **Uniqueness:** row ids are unique across accounts; two medications with the same name are separate series.
- **Scheduling:** unaffected.

**Comparison (`MedicationInteractionChecker`, `ActiveMedications`).**
- **What is compared:** one candidate series against the **same owner's** other active series. Only that owner's rows count, of kind `medication`, status `Recorded`, with a decodable schedule.
- **Rules:**
  - several open doses of one series count once;
  - same-named series are reported as `sameName`, not as an interaction;
  - a candidate is never compared with itself;
  - another owner's dose is rejected;
  - findings are sorted by (lower id, higher id).
- **Privacy:** findings identify pairs by series ids and the source's classification only; names never enter event keys, `toString` output or logs.

**Stage 2 integration plan (not implemented; needs the decisions below).**
1. **MED-002 at scheduling:** in `MedicationRepository`, inside its authorized transaction, read the owner's open doses, run `MedicationInteractionChecker.check` for the new medication, and present the outcome.
   - If a conflict is listed, show the conflict and the demo disclosure with Verify/Cancel. Verify re-runs the check inside the save transaction (the active set may have changed) and saves; Cancel saves nothing.
   - A listed life-threatening conflict becomes `MonitoringEvent.MedicationConflict(trigger = AtScheduling(series))`, recorded through `MonitoringRecorder.recordInTransaction` in the same transaction.
   - `UNAVAILABLE` / `INCOMPLETE` are shown as "could not be fully checked", never as safe.
2. **MON-001 / MON-002 at dose time:** in `MedicationReminderEngine.fire`, once a dose is due, check its series in one transaction and record `MedicationConflict(trigger = AtDoseTime(doseId))` for a listed life-threatening pair.
   - The event key and unique index make repeated alarms idempotent.
   - It runs even while notifications are blocked.
   - Reminders continue (`phases.md`: conflict checks must not suppress missed-dose handling).
3. **Mapper:** `MonitoringRowMapper` gains `MEDICATION_CONFLICT` decoding in the existing columns:
   - `sourceId` = the trigger id, `sourceRevision` = 0, `sourceCode` = the entry id;
   - pair and trigger from the event key; the life-threatening flag from urgency;
   - the source must be the known demo source, otherwise the row is malformed.

   Owner delivery then flows through the existing worker, generic text and 24-hour expiry.
4. **Designees (MON-002 / COMM-005):** depend on Communication (emergency contacts, opt-in, `AlertSender`). Until then the plan's designees stay `none`, and no automatic SMS or e-mail exists.

**Decisions requiring team approval.**
- the in-code demo source versus the §3.2 table;
- the four fixtures and their "life-threatening" labels as demonstration data, and the user-facing wording;
- the series id in the schedule JSON;
- which conflicts require Verify (any, or only life-threatening);
- what "Verify" means (acknowledgement, not medical clearance);
- behavior when the source is unavailable or a medicine is unknown;
- whether names must be chosen from the catalog for checking;
- whether reminders continue after a dose-time conflict;
- the MON-002 "or" versus "and" designee wording.

**Tests.**
- **JVM `DemoInteractionSourceTest` (7):**
  - identity and the four entries;
  - every pair in both orders, with its id, classification and disclosure;
  - normalization;
  - not listed versus unknown versus unavailable;
  - matcher bookkeeping and ordering;
  - outcomes that never become `NONE_LISTED` when incomplete;
  - event keys and logs without names.
- **JVM `MedicationInteractionCheckerTest` (6):** series fallback and validation; duplicate doses of one series; same-named distinct series; account separation; checking an existing dose; an unavailable source; redaction.
- **Instrumented `MedicationSeriesTest` (3):** JSON round trip and compatibility with Mark's and the integration formats; series propagation through real successor doses, including a pre-existing row; active series read from real rows (finished, malformed and other accounts' rows excluded).

## Drug interactions, Stage 2: scheduling and dose-time integration (`feature/drug-interactions-stage2`, from `99b17c7`)

**Status.** The Stage 1 demonstration engine is now wired into MED-002 scheduling and MON-001 / MON-002 dose time. **This is not clinical decision support.** The only data is "PHMS demo interactions v1", the four example pairs of §3.2 (demonstration fixtures, not a medical reference). MED-002, MON-001 and MON-002 remain **incomplete and unticked**:
- the Verify policy and data source still await team approval;
- MON-002 / COMM-005 designee delivery does not exist.

Room v11 is unchanged (no entity, migration or `11.json` change; one DAO query, `CareDao.openDoses`, was added).

**Scheduling (MED-002).**
1. **Review:** "Review and save" calls `MedicationRepository.reviewInteractions(name)`, an authorized read. It compares the proposed medicine with the account's other active series (`openDoses`, Stage 1 series identity) through the demo source, and writes nothing.
2. **Dialog:** "Interaction check (demonstration only)" names the source and its disclosure, then shows:
   - each listed pair with the owner's other medicine name (in-app only) and its demo classification (LIFE-THREATENING or moderate);
   - medicines the data cannot assess;
   - same-named schedules;
   - "No interaction is listed in the demonstration data … This does not mean the combination is safe." when nothing is listed;
   - when the check could not be completed, a message and no save button.
3. **Choices:** **Cancel saves nothing.** The confirm button is "Save schedule" (nothing listed) or "Verify and save" (acknowledgment required), with the line "Verify only acknowledges this PHMS demonstration warning. It is not medical clearance…".
4. **Save:** `MedicationRepository.scheduleDose(…, review, acknowledged)` runs in one authorized transaction:
   - **revalidates:** it re-runs the check on current data; if anything the owner decided on changed (another series, a result, the source entry, or the candidate name), nothing is saved and `InteractionsChanged` returns the new review;
   - **applies `InteractionPolicy`** (provisional, below);
   - **saves the medicine**, recording `interactionAck` in its schedule JSON when acknowledged;
   - **records alerts:** each listed **life-threatening** pair becomes `MedicationConflict(AtScheduling(new series))`, recorded through `MonitoringRecorder` (alert plus owner delivery) in the same transaction;
   - **authorizes last:** the final session check remains the authorization point. A failure or late logout rolls the medicine and its alerts back.
5. **After commit:** alarm scheduling and its recovery work as before, and the Monitoring worker is woken if an alert was recorded.

**Provisional `InteractionPolicy` (team decision pending; one place to change).**

| Outcome | Decision |
| --- | --- |
| `NONE_LISTED` | Save |
| `LISTED` (moderate), `LIFE_THREATENING_LISTED`, `INCOMPLETE` (unknown medicine) | Save only after Verify |
| `UNAVAILABLE` | Do not save; never bypassed, even when acknowledged |

**Verify** is the SRA's button ("the user must verify the medicine (clear the issue)"). In PHMS it means only that the owner acknowledged a demonstration warning: never medical clearance, and PHMS never calls a medicine safe. Moderate pairs need Verify but are not sent to Monitoring (MED-002 sends life-threatening conflicts only).

**Dose time (MON-001 → MON-002).**
- **When:** `MedicationReminderEngine.fire` runs `recordDoseTimeConflicts` once a dose is due (at or after its time), before and independent of any notification logic, so it also runs while notifications are blocked.
- **How:** in one transaction it re-reads the dose and the owner's open doses (owner from the stored row; no session), compares the dose's series with the owner's other series, and records each listed life-threatening pair as `MedicationConflict(AtDoseTime(dose))` through `MonitoringRecorder`.
- **Idempotent:** the key `v1:conflict:dose:{dose}:pair:{low}-{high}` and the unique (owner, event key) index make repeated, concurrent or restarted callbacks record each pair once per dose.
- **Reminders continue:** a failure is logged (no ids or names) and retried on the next callback, and the reminder lifecycle continues, including the five-accepted-reminder accounting (`phases.md`: conflict checks must not suppress missed-dose handling).
- **Frequency:** per the SRA, a persistent life-threatening pair is alerted at each dose of each series. Whether to limit repeats is a team decision.

**Persistence and display (existing tables).**
- **Columns:** `MonitoringRowMapper` persists `MEDICATION_CONFLICT` with:
  - `sourceId` = the trigger id (series id at scheduling, dose id at dose time), `sourceRevision` = 0;
  - `sourceCode` = `source/version/entry` (`/` cannot occur in a token);
  - pair and trigger in the event key; the life-threatening flag as urgency (`URGENT`).
- **Strict decoding:** the source must be known (the demo source), the entry must exist with the same classification, urgency must match, the trigger id must match the key, the pair must be canonical, and the key must round-trip. Anything else is malformed: hidden, its delivery quarantined, never sent.
- **Alerts screen:** "Medication conflict: PHMS demo interactions v1 (demonstration data, not a medical reference) reported a conflict between two of your medications when a medicine was scheduled / at a scheduled dose time. The source classifies it as life-threatening." No medicine names.
- **Notification:** owner-local delivery uses the existing worker, generic text, permission handling and 24-hour expiry.

**Designees.** MON-002 says the system "notifies the individual **or** designees" (SRA wording; `requirements.md` says "and"). No designee delivery exists: plans use `AuthorizedDesignees.none`, and no SMS or e-mail is sent.

**Tests.**
- **JVM `ConflictAlertMapperTest` (3):** round trip for both triggers with stable ids only; 12 malformed or unverifiable rows rejected and foreign sources not persistable; Alerts wording naming the demo source.
- **Instrumented `MedicationInteractionIntegrationTest` (13):**
  - every demo pair in both orders at scheduling;
  - Verify saving life-threatening pairs atomically with an alert and delivery; no save without acknowledgment, and none on Cancel;
  - moderate pairs needing Verify without an alert;
  - none-listed saved directly;
  - unknown medicines needing acknowledgment, and an unavailable source never saving;
  - revalidation when medicines change while the dialog is open;
  - rollback on a failed alert insert and on a late logout;
  - account separation, ended and replaced sessions;
  - the dose-time event with the reminder still posting and counting;
  - idempotence over concurrent and repeated callbacks;
  - the dose-time check while notifications are blocked, with owner isolation;
  - conflict deliveries waiting while permission is denied, then posted generically;
  - account-deletion cleanup.
- **`MedicationInteractionScreenTest` (2):** the review on the real screen (classification, source, Verify meaning; Cancel saves nothing; Verify saves and alerts; the Alerts screen without names); an unavailable check offering no save button.
- **Existing tests:** they now schedule through the checked path (`scheduleAcknowledged` test helper; production has no unchecked save).

**Team decisions outstanding.**
- the Verify policy, including for moderate pairs and unknown medicines;
- whether an unavailable source should block;
- the in-code demo source versus the §3.2 table;
- the four fixtures and their labels;
- repeated dose-time alerts for persistent pairs;
- MON-002 "or" versus "and" designees;
- whether names must be chosen from the catalog for checking.

### Stage 2 corrections after the Codex review

- **Unavailable always wins (HIGH 1).**
  - **Precedence:** `InteractionCheck.Outcome` precedence is now explicit: `UNAVAILABLE` > `LIFE_THREATENING_LISTED` > `LISTED` > `INCOMPLETE` > `NONE_LISTED`. A single unavailable comparison makes the whole check unavailable, whatever else was found.
  - **Dialog:** it still shows the findings obtained and lists "Could not be checked right now: …", with the demonstration disclaimer. It offers **no** "Save schedule" or "Verify and save", only Cancel and "Check again" (a fresh review).
  - **Enforcement:** `scheduleDose` enforces the same rule inside the authorized transaction, independently of the UI (`CheckUnavailable`, even when acknowledged).
- **One authoritative evaluation in the save (HIGH 2).**
  - **One lookup round:** `scheduleDose` performs exactly one interaction evaluation inside the transaction and compares it with the displayed review: every other series' result, the source entries and classifications, the unavailable and unknown sets, and the candidate name. A stale approval returns `InteractionsChanged` and saves nothing.
  - **Same findings for alerts:** after the insert, the validated findings are re-keyed to the new series id (`InteractionReview.lifeThreateningFindingsFor`, canonical pair order) and recorded through `MonitoringRecorder` in the same transaction. **The source is not queried again.**
- **Durable dose-time checks (HIGH 3), no schema change.**
  - **State:** each dose's MON-001 / MON-002 check lives in its schedule JSON (`DoseCheck`):
    - `pending` (required, not yet performed);
    - `failed` (attempts, last attempt, retry time: some comparison was unavailable);
    - `checked` (every comparison answered; **not** a safety statement).

    "Not yet due" is derived from the dose time.
  - **Why it can't be lost:** the JSON outlives the reminder status, because finishing a dose changes only `status`, and dose rows are deleted only with their account.
  - **Writes:** the check changes only through a compare-and-set that, unlike reminder writes, does not require `Recorded` (`CareDao.updateDoseCheck`). It changes in the same transaction as the conflict events it records, so an alert-write failure rolls back and leaves the check pending, and a check is never marked done without its alerts.
  - **New doses:** first doses and successors start `pending`.
  - **Legacy rows:** rows without the field are pending if open, and not required if already finished (they pre-date checks).
  - **Strict decoding:** unknown states or missing fields make the schedule malformed.
- **Recovery.**
  - **The runner:** `DoseInteractionChecks.run` is used by the reminder engine on every callback, in any dose status, before the reminder logic, which then re-reads the row.
  - **The sweep:** `sweep` (paged by id, so waiting retries never hide due rows) runs at app start, after `BOOT_COMPLETED` and from the existing 15-minute WorkManager maintenance. A dose taken or missed before its first alarm is therefore still checked when due.
  - **Retries:** unavailable results retry with backoff of 15 min doubling to 24 h, never a tight loop. Repeats are idempotent (event key dose + pair, unique index; the compare-and-set loser rolls back).
  - **No new events after completion:** a `checked` dose is never checked again, so even a medicine added later produces no further event for that dose.
  - **Lifecycle unchanged:** reminder counts, overdue handling and taken/missed transitions are unchanged.
- **Writer and reader share one validation (MEDIUM).**
  - **Shared check:** `MonitoringRowMapper.verifiedClassification` (known source, existing entry, the entry's own classification) is used by both the conflict writer and the decoder.
  - **Before insert:** the writer rejects an unknown entry or a mismatched classification before any alert or delivery is inserted, and urgency is derived from the validated classification.
  - **Result:** nothing malformed is committed and then quarantined.
- **Device evidence:** `docs/verification/dose-check-recovery/`. Two conflicting demo doses were committed (one taken before its time) with no alarm; a later app start's sweep completed both checks with one dose-time alert, and a restart added nothing. A real reboot was not tested.

**Current policies, unchanged and awaiting team agreement.**
- **Active series:** the owner's medication series that have an **open** (`Recorded`) dose at the moment a check runs. Several open doses of one series count once.
  - **Future scheduled medicines:** a medicine whose next dose is in the future is active (its series has an open dose).
  - **Completed series:** a series with no open dose (taken, missed or overdue, and no successor) is not active.
  - **Dose time:** a dose's check compares against the series active **when the check runs**. A delayed check (for example after a dose was taken early, or when the device was off) uses the active set at that later time.
- **Demonstration only:** the classifications are the four §3.2 demo fixtures, not clinical facts. "Checked" and "no interaction listed" never mean safe.
- **Verify:** it acknowledges a demonstration warning; it is not medical clearance.
- **MON-002 wording:** "notifies the individual **or** designees" (SRA) versus "and" (`requirements.md`) is unresolved.
- **Data source:** the in-code demo source versus the planned `drug_interactions` table (§3.2) is unresolved.
- **Designees:** automatic designee delivery (SMS, e-mail, `AlertSender`) is not implemented.

**Tests added.**
- **JVM `InteractionPrecedenceTest` (2):** life-threatening, moderate or unknown plus unavailable, and a fully unavailable source, all `UNAVAILABLE` with findings kept; the explicit precedence order.
- **JVM `ConflictAlertMapperTest` (+2):** the writer rejecting unknown entries and mismatched classifications; every entry round-tripping with the right urgency; bounded backoff.
- **`MedicationInteractionIntegrationTest` (+3):**
  - partly unavailable checks never scheduling, with nothing written and findings kept;
  - a retried review after the source returns;
  - a changing source: a conflict introduced or removed between review and save is never accepted; exactly one lookup round inside the save; exactly the expected alert with the real series id.
- **`DoseTimeCheckTest` (8):**
  - pending → checked with no repeat;
  - unavailable at dose time with backoff, then checked;
  - an alert-write failure in the terminal (missed) callback leaving the check pending and the missed dose intact, then recovered;
  - doses taken or missed before their first callback;
  - interruption before and after the check, simulated reboot and the periodic worker;
  - concurrent runners;
  - ownership, legacy rows, strict decoding and account deletion;
  - reminder accounting unchanged.
- **`MedicationInteractionScreenTest` (+1):** a partly unavailable review showing the finding and the unchecked medicine, no save button, and saveable only after "Check again" succeeds.

## Designee Delivery Stage 1: planning and handoff logic (`feature/designee-delivery`, from `95c73a8`)

Reusable, schema-free logic for delivering Monitoring alerts to designees (emergency contacts). **Nothing is connected to a screen, no contact is stored, and nothing is sent.** Production callers still pass `AuthorizedDesignees.none`, so behavior in the app is unchanged. Room v11 is unchanged and still provisional. No dependency, permission or migration was added.

**What the SRA requires, and what it allows.**
- **The requirements:**
  - MON-002 says the system "notifies the individual **or** designees".
  - MON-003 ("notifies the designees"), MON-004 ("sent to designees through Communication") and COMM-005 ("to the user's designees through e-mail and text message … The alert is delivered to the designees") say "and" or name designees directly.
  - `requirements.md` says "and" for MON-002 too. The discrepancy is still open for the team.
- **The device-app constraint:** Objective 4 says the device's own e-mail, SMS and phone apps are used. The constraints say the emulator "cannot place real phone calls or send real text messages, so these are demonstrated by opening the correct app with the information filled in". Stage 1 therefore implements a **user-initiated handoff** to those apps, not automatic sending.
- **Consent:** designees having "agreed to receive alert messages" is an SRA *assumption*. The per-channel consent and revocation modeled here are our proposal.

**Four different things.** PHMS can truthfully claim only the first:

| Term | Meaning | Observable by PHMS? |
| --- | --- | --- |
| Composer opened (`HANDED_OFF`) | Android started an SMS or e-mail app, or asked the user to choose one, with the message filled in | Yes: the only state recorded |
| Sent | The user pressed Send in that app | No |
| Delivered | The carrier or mail server accepted it for the recipient | No |
| Received / read | The designee saw it | No |

`DeliveryOutcome.HandedOff` now documents exactly the first row. If automatic SMS (`SEND_SMS`) is ever approved, "accepted by the SMS service" would need its own outcome. There is no "sent", "delivered" or "received" state anywhere.

**Per-designee planning (`AuthorizedDesignees`, `EventDeliveryPlan`).**
- **Per-contact channels:** `AuthorizedDesignees` now carries the channels each contact may receive (`channelsByContact`), so SMS and e-mail are independent per contact. The old `fromOwnerScopedQuery(ownerId, ids)` factory and the shared channel set are removed. **No factory accepts bare contact ids:** an in-memory id is never proof of ownership.
- **The only constructor:** the only non-empty constructor is `AuthorizedDesignees.resolve(directory, event, policy, missedDoseCause)`. It reads the event's **persisted owner's** contacts from an owner-scoped `DesigneeDirectory`, never the session, and keeps a channel only if `DesigneeEligibility` allows it.
- **Exclusions:**
  - a contact returned for another owner;
  - an invalid id;
  - the same id returned with different values (fail closed).

  Two contacts sharing a number or address (case-insensitively for e-mail) give that channel only to the lowest contact id, so one address gets one delivery.
- **The plan:** `EventDeliveryPlan.forEvent(event, designees)` keeps the owner's `LOCAL_NOTIFICATION|owner` first and unchanged, then one delivery per contact channel (`DESIGNEE_SMS|contact:{id}`, `DESIGNEE_EMAIL|contact:{id}`). Identities and rows contain only the opaque contact id, never a number or address.
- **Recording:** `MonitoringRecorder.recordInTransaction(database, event, directory, …)` resolves designees inside the event's own transaction and records everything through the existing path. It has no production caller yet. A directory failure rolls the source change back, to be retried.

**Eligibility (`DesigneeEligibility`, `DesigneeAlertPolicy`).** One rule is used both at planning and again immediately before a handoff. It fails closed, in this order:
1. **Ownership:** the contact exists for the persisted owner under that id. Otherwise `DESIGNEE_NOT_AUTHORIZED`.
2. **Revocation:** the contact is not revoked. Otherwise `DESIGNEE_OPTED_OUT`.
3. **Consent:** the channel's consent was recorded **at or before the alert's detection time**. Otherwise `DESIGNEE_OPTED_OUT`, so there is **no historical backfill**, even for a contact who is re-consented later.
4. **Destination:** a valid destination exists. Otherwise `NO_ADDRESS_FOR_CHANNEL`.
   - **SMS:** canonical E.164 that is valid under libphonenumber, with no extension.
   - **E-mail:** the app's existing e-mail rule, one `@`, at most 254 characters.

Which events reach designees:

| Event | Designees? |
| --- | --- |
| Vital out-of-limit | Yes |
| Life-threatening (demonstration) conflict | Yes |
| Moderate demonstration conflict | **No** |
| Missed dose, reminders unanswered (`NOT_ACKNOWLEDGED`) | Yes |
| Missed dose, self-reported | Only if `DesigneeAlertPolicy(selfReportedMissedDoses = true)`: **off, a team decision** |
| Missed dose, cause unknown | No |

Deliveries are planned only when an alert is first recorded: adding a designee never creates deliveries for earlier alerts.

**Handoff (`DesigneeHandoffProcessor`).** It works on the one Monitoring outbox through `DesigneeDeliveryAttempts`. The Room implementation, `RoomDesigneeDeliveryAttempts`, is a thin adapter over `AlertDeliveryStore` with the same generation, lease, compare-and-set and completion rules. **There is no second queue.** Steps:
1. **Read:** the delivery must be a designee delivery whose persisted owner is the viewer. Otherwise `NOT_FOUND`, with no claim. Owner notifications are never claimed here, and the adapter returns one unspent if asked.
2. **Claim:** with a 60-second lease. A second tap gets `IN_PROGRESS`.
3. **Final checks**, after the last suspending reads:
   - the coroutine is still active;
   - this is still the current attempt, with an unexpired lease at a freshly sampled time;
   - the contact is re-read from the directory with the persisted owner, and eligibility is re-applied.
4. **Launch:** the injected `ComposerLauncher` is called synchronously. `AndroidComposerLauncher` needs a resumed `Activity` and uses `ACTION_SENDTO` with `smsto:` or `mailto:`, one URI-encoded recipient and the generic text. It cannot run from WorkManager, and nothing is opened in the background.

| Result | Delivery row afterwards |
| --- | --- |
| `ComposerOpened` | `COMPLETED / HANDED_OFF` (recorded even if the caller is cancelled after the launch) |
| `ComposerOpenedNotRecorded` | Still `IN_FLIGHT`; offered again after the lease expires (at-least-once) |
| `NoCompatibleApp` | Released to `PENDING`, **no attempt spent**; can be retried |
| `NotStarted` (screen not resumed, launcher threw, or cancelled before the launch) | Released to `PENDING`, no attempt spent |
| `NotAuthorized(DESIGNEE_NOT_AUTHORIZED / DESIGNEE_OPTED_OUT)` | `SKIPPED` with that code; nothing opened |
| `InvalidDestination` | `SKIPPED / NO_ADDRESS_FOR_CHANNEL`; nothing opened |
| `Unavailable(NOT_FOUND / IN_PROGRESS / ALREADY_FINISHED / NOT_DUE / LEASE_LOST)` | Unchanged (a lost lease is released if still ours) |
| `StorageFailure` | Nothing opened. A claim already made is released if possible, otherwise bounded by the lease |

- **No indefinite claim:** cancellation or a storage failure before the launch releases the claim, and a process death leaves it to the 60-second lease. As the existing rules already require, an expired lease counts as an attempt made (its outcome is unknown), so repeated abandonment ends in `EXHAUSTED` under the retry policy.
- **The small extension:** `DeliveryRules.release` and `AlertDeliveryStore.release` take a `restoredFailure`. Designee handoffs record `TIMEOUT` (their only earlier attempts are expired leases). Owner notifications keep `NOTIFICATIONS_BLOCKED`, and their behavior is unchanged.
- **Storage failures:** reported as `MonitoringStorageUnavailable`, which the adapter translates from SQLite exceptions. They are distinct from failed handoffs.

**Message text (`DesigneeMessageText`).**
- **Content:** identical for every alert, account and contact. It is written in the first person, because the user sends it from their own phone or mail account and the recipient can see who it is from.
- **What it leaves out:**
  - the alert type;
  - any medicine, dosage, measurement, unit or threshold;
  - any time, account or id;
  - any digits, other contacts, or a claim that an interaction was verified.
- **What it says:** that it contains no health details, and (by e-mail) that PHMS is a student demonstration app, not a medical service, and does not contact emergency services.
- **Logging:** `DesigneeContact`, `ComposerRequest` and eligibility decisions print no destination or text, and nothing logs them.
- **Team decisions:** the wording, and whether the user's name or the alert category may appear.

**Tests.**
- **JVM `DesigneePlanningTest` (10):**
  - SMS-only, e-mail-only, both and neither;
  - revoked, foreign (including a leaky directory) and invalid-id contacts;
  - invalid and missing numbers and addresses, per channel;
  - duplicate rows, inconsistent duplicates and shared destinations;
  - every eligible and ineligible event type, including the self-reported switch;
  - consent after the event (no backfill, per channel);
  - the owner plan unchanged, and no destination in identities;
  - directory failures propagating;
  - redacted `toString`.
- **JVM `DesigneeHandoffProcessorTest` (12)**, against an in-memory outbox applying the same `DeliveryRules`:
  - opened → `HANDED_OFF` (never sent), with the request content and repeat processing;
  - no compatible app, not started and a throwing launcher spending nothing;
  - revocation, a withdrawn channel, an edited address, re-consent after the event, and deletion between planning and handoff;
  - a foreign contact under the right owner, including with a leaky directory;
  - another viewer, and an owner notification, untouched;
  - a second tap;
  - an expired lease, a reclaimed lease and a stale-generation result;
  - process death bounded by the lease and the budget;
  - cancellation before the launch, and completion after a post-launch cancellation;
  - storage failures in each phase;
  - account deletion before the final check.
- **JVM `DesigneeMessageTextTest` (2):** the privacy word and digit checks, and the disclaimers.
- **Existing JVM tests:** updated to the new factory. Their assertions are unchanged.
- **Instrumented `DesigneeHandoffRoomTest` (7, real Room, in-memory):**
  - per-channel rows with `contact:{id}` and no destination stored;
  - duplicate recording and a contact added later adding nothing;
  - a directory failure rolling the recording back;
  - a handoff completing `HANDED_OFF`, while the owner worker posts only the owner notification and leaves designee rows untouched;
  - revocation recorded as `SKIPPED / DESIGNEE_OPTED_OUT`;
  - a renamed-table storage failure opening nothing, then recovering;
  - no compatible app leaving the row `PENDING` with 0 attempts;
  - the composer intents (`ACTION_SENDTO`, one encoded recipient, the generic text).

**Still missing (COMM-005 and the designee parts of MON-002/003/004 stay unticked).**
- **Contact storage:** an emergency-contact table or `care_records` rows implementing `DesigneeDirectory`. **Pending a decision with Prabin (schema) and Mark (`care_records` and Communication).**
- **Contact screens:** emergency-contact management, with consent capture and revocation.
- **Wiring the callers:** Vital Signs, missed doses with their cause, and conflicts must pass a real directory to `MonitoringRecorder`.
- **The Alerts-screen handoff:** listing pending designee handoffs, the tap → `AndroidComposerLauncher`, and showing results honestly ("Opened your messaging app. PHMS cannot confirm it was sent.").
- **A relevance window:** whether pending designee deliveries expire, like the owner's 24-hour rule.
- **Automatic delivery:** none, by design under the SRA's device-app constraint. Automatic SMS would need `SEND_SMS`, explicit approval and a new outcome; backend e-mail is out of scope (secrets, cost).

## Designee Delivery Stage 2: emergency contacts (`feature/designee-delivery`, over `a42c6c1`)

Emergency contacts (designees) are stored, managed on an Emergency Contacts screen, and served to Monitoring through `RoomDesigneeDirectory`. **No Monitoring event producer uses the directory yet and there is no Alerts-screen handoff, so no alert ever reaches a contact. Contact management alone does not demonstrate alert delivery.** Room v11 is unchanged (no schema, migration or exported-schema change). The only DAO change is new owner-scoped queries. No dependency or permission was added.

**Why `care_records` is safe for this.** I checked every reader of the table before using it:
- **Ownership:** rows already have an owner `userId` with a foreign key that cascades on account deletion.
- **Stable ids:** the id is `AUTOINCREMENT`, so it is **never reused**. A pending `contact:{id}` delivery can therefore never be redirected to a contact created later.
- **No interference:** every Medication query filters `kind = 'medication'`, Communication reads only its own kinds, and the background reminder paths check `kind` before acting. A `designee` row is invisible to all of them, and a test proves medication status and detail writes cannot touch one, even by id.
- **Other modules:** Data Maintenance backup and restore and Search do not read `care_records`. Contacts are therefore **not** in the encrypted backup, a known limitation and a decision for Prabin.
- **Doctors:** they stay in their own table and are never designees.

**Storage format (kind `designee`, format 1).**
- **Columns:** `title` is the fixed text "Emergency contact", so no name sits in a generic column. `status` is `Active` or `Revoked`, mirroring the JSON.
- **The `details` JSON:** exactly these keys: `v`, `name`, `phone` (canonical E.164 or null), `email` (or null), `smsConsentAt`, `emailConsentAt`, `revokedAt`, `revision`.
- **Strict decoding**, which fails closed:
  - an unknown or missing key, a wrong type or an unsupported version;
  - an invalid name, number or address, or no destination at all;
  - consent without its destination, or a revoked contact that still has consent;
  - a status mismatch, or text that is not exactly the canonical encoding.

  A malformed row is never in the directory, so it is never used for delivery. The screen lists it as unreadable and offers only Delete.
- **Concurrent edits:** every write is an owner-scoped compare-and-set on the stored text and status, with a `revision` the screen must echo back. A concurrent edit is reported as "changed", and nothing is written.
- **What Monitoring stores:** event keys and delivery rows still hold only `contact:{id}`. Destinations are never stored there.

**Validation (`DesigneeValidation`, pure).**
- **Name:** required, at most 80 characters, no control characters.
- **Destinations:** at least one of phone or e-mail.
  - **Phone:** the app's existing per-region phone rule, stored as E.164; an extension is rejected for SMS.
  - **E-mail:** the existing e-mail rule plus Stage 1's single-`@` and length checks.
- **Consent:** a channel's consent needs a valid destination for it.
- **Duplicates:** another contact of the same account with the same number, or the same address ignoring case, is refused. Revoked contacts count too, so the owner edits or deletes that one instead. Accounts are independent.
- **Limit:** at most 20 contacts.

**Consent and revocation.** Consent is the owner's confirmation that the person agreed. PHMS records the time and **does not verify the agreement**, and the screen says so.

| Action | Effect |
| --- | --- |
| Add with a box checked | That channel's consent starts now |
| Edit, name only | Consent times kept |
| Edit to a new number or address | That channel's consent restarts now (if re-confirmed) or ends |
| Uncheck a channel | That channel is withdrawn |
| Revoke | `revokedAt` set, both consents cleared; the contact is kept |
| Edit a revoked contact with a box checked | Restores it, with consent starting now; without any box it stays revoked |
| Delete | The row is removed; its id is never reused |

Under Stage 1's rule (consent must predate the alert, and the contact is re-checked just before a handoff), **deliveries created before** a revocation, an address change, a restoration or a deletion are skipped, not handed to the new state:
- revoked or re-consented: `DESIGNEE_OPTED_OUT`;
- deleted: `DESIGNEE_NOT_AUTHORIZED`.

A rename does not affect them. New alerts use the contacts as they are when recorded, and there is no backfill.

**Session and account isolation.**
- **The repository:** `DesigneeRepository` is bound to one login (`SessionBinding`, recreated per login in `MainActivity`). Reads are session-tagged snapshots shown through `SessionDisplay`, so after logout or an account switch nothing is rendered and a stale login observes nothing.
- **Writes:** every write checks the session before and at the end of its Room transaction. A session that ends inside the transaction rolls the write back.
- **Owner scoping:** every query has `userId` and `kind` predicates. Another account's id is "not found" for edit, revoke and delete.
- **The directory:** `RoomDesigneeDirectory` has no session. It is meant for the recording transaction and the handoff re-check, and always uses the alert's persisted owner.

**Screen.** The drawer's "Emergency Contacts · Coming soon" item is now a working destination. It provides:
- a list of contacts (name, number, address, per-channel status, revoked state) and an empty state;
- add and edit forms using the shared phone field, with field errors;
- two per-channel consent checkboxes, each with an explanation that PHMS does not verify the agreement;
- Revoke and Delete confirmation dialogs.

It states that saving a contact sends nothing, and it opens no app.

**Tests.**
- **JVM `DesigneeValidationTest` (5):**
  - SMS-only, e-mail-only, both, and no consent;
  - every field error, including consent without a destination;
  - the consent-time rules;
  - redacted `toString`;
  - phone fields shown back for editing.
- **Instrumented `DesigneeStorageTest` (8):**
  - add, list, edit, revoke, restore and delete with consent times, and stale revisions;
  - invalid input, duplicates (per account, including revoked contacts) and the 20-contact limit;
  - 19 malformed or unsupported JSON variants plus status, title and kind mismatches; unreadable rows listed but never in the directory;
  - cross-account and stale-session isolation, and a final-check rollback;
  - account deletion cascading, with Medication, Communication and doctor data unaffected;
  - pending deliveries after a rename, an address change, revocation and deletion, plus new alerts and no id reuse;
  - directory storage failures;
  - a v11 file built from `11.json` opening without migration with contacts added and persisted, and a v10 file upgrading and storing contacts.
- **Instrumented `EmergencyContactsScreenTest` (3):** the empty state, validation and consent errors, e-mail-only save; add, edit, revoke and delete through the dialogs; a duplicate refused; nothing shown after logout.
- **Instrumented `EmergencyContactsNavigationTest` (1):** the drawer opens the screen, a contact is saved, and logout hides it.

**Blockers before alerts reach contacts (Stage 3).**
- **Producers:** pass `RoomDesigneeDirectory` to `MonitoringRecorder` from Vital Signs (Sabik), missed doses with their `MissedDoseCause`, and conflicts. The Medication call sites are Mark's code, and the self-reported policy needs a team decision.
- **Alerts screen:** list pending designee handoffs, launch `AndroidComposerLauncher` on tap, and word the results honestly.
- **Open decisions:**
  - whether contacts belong in the encrypted backup (Prabin);
  - whether Communication should list emergency contacts for manual text and call (Mark, COMM-003);
  - a relevance window for pending designee deliveries;
  - the final message wording;
  - MON-002 "or" versus "and".

## Designee Delivery Stage 3: Monitoring producers create designee deliveries (`feature/designee-delivery`, over `28190ca`)

Every production Monitoring producer now plans designee deliveries from the real `RoomDesigneeDirectory`. **The rows are PENDING handoffs in the existing `alert_deliveries` outbox. Nothing opens, sends or delivers them yet:** the Alerts-screen handoff is the next stage, and the owner worker never touches designee rows. An outbox row is not a sent message. Room v11 is unchanged, and no dependency or permission was added.

**Which events create designee deliveries:**

| Producer (all call sites) | Designee rows? |
| --- | --- |
| Vital Signs: a new out-of-limit reading (`VitalSignsService.record`) and an edit that enters the out-of-limit state (`edit`) | Yes |
| Vital Signs: a normal reading, or an edit that stays out of limits | No (no event, as before) |
| Missed dose after five accepted, unanswered reminders (`MISSED_UNACKNOWLEDGED`, reminder engine → `MedicationDoses.finish`) | Yes |
| Missed dose recorded by the user (`markMissed`, `MISSED_SELF_REPORTED`) | No: owner alert only, until the team approves `DesigneeAlertPolicy(selfReportedMissedDoses = true)` |
| Overdue dose (fewer than five reminders delivered) | No (no Monitoring event at all, unchanged) |
| Life-threatening demonstration conflict at scheduling (`scheduleDose`) | Yes |
| Life-threatening demonstration conflict at dose time (`DoseInteractionChecks.run`, also used by the sweep and the reminder engine) | Yes |
| Moderate demonstration conflicts | No (never recorded as alerts) |

The conflict classifications are still PHMS's four demonstration pairs, not clinical facts. A designee row for a conflict means "a demonstration warning was recorded", nothing more.

**How it is wired.**
- **Vital Signs:** the transaction-bound writer gains `MonitoringEventWriter.designeesFor(event)`. The default is none, for writers without a directory. In `VitalSignsRepository` it resolves through its injected directory (default `RoomDesigneeDirectory`), with the writer's guard (thread, open transaction, current session) before and after. `Mon004Recording` uses the writer's designees unless given some explicitly.
- **Medication:** `MedicationDoses.finish`, `MedicationRepository` and `DoseInteractionChecks` take a `DesigneeDirectory` (default `RoomDesigneeDirectory`). They record through `MonitoringRecorder.recordInTransaction(database, event, directory, missedDoseCause = …)`. `finish` derives the cause from the stored status (`MISSED_UNACKNOWLEDGED` → `NOT_ACKNOWLEDGED`, otherwise `SELF_REPORTED`).
- **Unchanged:** reminder counting, overdue handling, dose-check state and the interaction logic.
- **One queue:** no production path builds an owner-only plan any more, and there is still one queue.

**Guarantees.**
- **Persisted owner:** contacts are resolved for the event's owner. That is the stored row's `userId` for background reminders and dose checks, which use no login, and the authorized session's account for interactive saves, whose final session check still guards the transaction.
- **Same transaction, consistent snapshot:** contacts are read inside the transaction that records the alert and its deliveries. Room write transactions are serialized, so a concurrent contact edit commits entirely before or after and cannot interleave.
- **Atomic:**
  - a directory failure (`MonitoringStorageUnavailable`) or a delivery-insert failure rolls back the reading, dose status, successor dose, new medicine or dose-check state together with the alert;
  - Vital Signs reports it as `Failed` (newly mapped), and Medication callers already treat it as a storage failure;
  - a logout after the designee rows are written still rolls everything back.
- **Eligibility:** Stage 1's rule at the event's detection time:
  - per-channel consent recorded at or before detection;
  - revoked, deleted, foreign and malformed contacts excluded;
  - one delivery per contact and channel, and one per shared address.
- **No backfill:** contacts added later never receive earlier alerts. Later revocation, deletion, address change or re-consent is enforced again at handoff (Stage 2).
- **Deduplication:** unchanged (owner + event key; event + channel + recipient). Repeated callbacks, duplicate finalization, the sweep and repeated dose checks add no rows.
- **Privacy:** rows contain only `contact:{id}`, never a number, address or name.
- **Owner notifications:** unchanged; the worker posts exactly the owner rows, and designee rows stay untouched.
- **Account deletion:** cascades contacts, alerts and deliveries.

**Tests.** Instrumented `DesigneeProducersTest` (10, real in-memory Room, real directory):
- **Vital Signs:**
  - normal versus out-of-limit;
  - SMS-only, e-mail-only and both, with revoked, malformed and foreign contacts excluded and no contact data in Monitoring rows;
  - edit transitions;
  - no contacts, and the owner worker unchanged;
  - rollback on a directory failure, a delivery-insert failure and a logout after the designee inserts, plus a stale login after an account switch.
- **Missed doses:**
  - five unanswered reminders, then missed, with repeated callbacks and duplicate finalization adding nothing;
  - self-reported and overdue doses excluded;
  - a missed transition rolled back by a directory failure, then recovered.
- **Conflicts:**
  - a life-threatening scheduling conflict included, a moderate one excluded, and a failed lookup saving neither the medicine nor its alert;
  - a life-threatening dose-time conflict, with the check left pending on failure, then checked once with no duplicates from repeat runs or the sweep.
- **Accounts and timing:** consent after detection not planned; no backfill; accounts never share contacts; deletion cascades.

**Still not done:** the Alerts-screen handoff (listing pending designee rows, opening the composer, honest result wording). COMM-005 and the designee parts of MON-002 to MON-004 stay unticked.

### Stage 3 corrections after the Codex review

**HIGH: an old delivery could reach a replacement address.**
- **The gap:** with timestamps only, an address changed and re-consented at the alert's own detection millisecond, or after the clock moved back, still satisfied "consent at or before detection". The old `contact:{id}` delivery would then have been handed to the new address.
- **The fix, durable invalidation in Room v11:**
  - Every contact mutation in `DesigneeRepository` finalizes, **in its own transaction**, that contact's outstanding (PENDING or IN_FLIGHT) designee deliveries (`AlertDeliveryStore.invalidateDesignee`, `DeliveryRules.invalidate`).
  - It does so only on the affected channels: a channel counts as affected when its destination, consent time or the revocation changed. A rename affects none and rewrites nothing.
  - **Codes:** revocation, consent change and address change give `SKIPPED / DESIGNEE_OPTED_OUT`; deletion gives `SKIPPED / DESIGNEE_NOT_AUTHORIZED`. These are existing skip codes; the only rule change is that they may now be recorded without an attempt (generation 0), as `EXPIRED` already could. There is no new state or column.
  - **Unchanged rows:** completed handoffs and owner notifications are never touched, and identities are unchanged. Deliveries are scoped through the parent alert's owner, so another account's rows are never affected.
- **The timestamp rule remains** as a second check, but correctness no longer depends on the clock: revocation followed by re-consent, at any time, never revives an earlier delivery.

**Concurrent edit and handoff: the synchronization boundary.** The database alone cannot order a contact edit against an external Android activity launch, so there is an explicit in-process gate (`DesigneeMutationGate`, one `Mutex`):
- **The handoff** claims first, outside the gate, so a second tap still returns `IN_PROGRESS` immediately. It then holds the gate from its final reads (contact, then delivery) through the synchronous launch and the recorded result.
- **Contact mutations** hold the same gate around their whole transaction, including the invalidation.

A handoff requested for a row already invalidated this way reports `NotAuthorized(code)` (the contact changed, was revoked or was deleted), not "already finished", so the Stage 4 screen can say why.

So exactly one of two orders happens:
1. **The edit commits first.** The handoff's final delivery read sees the row invalidated and opens nothing (`NotAuthorized`). This holds even for an IN_FLIGHT claim: the edit finalizes it.
2. **The handoff runs first.** It opens the composer with the earlier, still-consented destination and records `HANDED_OFF` before the edit can begin. The edit then leaves that completed row as it happened.

**Remaining limits, stated rather than claimed away:**
- The gate is per process. PHMS is the only writer of contacts and has one process, so this covers every path today.
- The gate cannot stop what the user does *inside* an already-opened composer (that is outside PHMS).
- A crash after the launch but before the result is recorded leaves an IN_FLIGHT row that a later edit invalidates. That is at-least-once and truthful: nothing is ever recorded as sent.

**MEDIUM: Medication rollback tested at the designee-insert boundary.** A real SQLite trigger aborts the first *designee* `alert_deliveries` insert, after the alert and the owner delivery were inserted. The tests prove:
- **Missed dose** (reminder engine, daily schedule): the dose status, alert, owner and designee rows, and successor dose all roll back, and the reminder count is kept. The retry records exactly one event, one set of three deliveries and one successor; repeats add nothing.
- **Dose-time conflict:** the alert and its rows roll back and the check stays `pending`. After the dose is finalized (taken), the production sweep (`MedicationReminderEngine.sweepDoseChecks`) records it once and marks it checked, with no duplicate on a second sweep.
- **A contact edit racing a missed-dose transaction** waits for it (Room serializes the writes). The alert is planned from the pre-edit snapshot, and the edit then invalidates only the changed channel.
- **An account switch during a Medication save,** after its designee rows were written, commits nothing. A stale login's self-reported miss is refused.

**LOW:** the emulator checklist now states consistently that Stage 3 creates PENDING designee SMS and email handoff rows, exposes no composer action, sends or confirms nothing, and that Stage 4 makes them actionable.

**Tests added for the review:**
- **JVM `DesigneePlanningTest` (+1):** the invalidation rule.
- **JVM `DesigneeHandoffProcessorTest` (+2):** an invalidated in-flight delivery is never opened; the gate is held through the launch and the result.
- **Instrumented `DesigneeInvalidationTest` (7):** see the scenarios above.
- **Instrumented `DesigneeProducersTest` (+4):** the Medication insert-failure, recovery, race and account-switch tests.

## Designee Delivery Stage 4: Alerts-screen composer handoffs (`feature/designee-delivery`, over `d404420`)

The owner can now hand each pending designee delivery to the device's own Messages or e-mail app from the Alerts screen. **PHMS never sends anything.** A successful handoff means only that the composer opened with the recipient and the generic PHMS message filled in, recorded as `HANDED_OFF`. "Sent", "delivered" and "received" are never claimed and cannot be observed. Nothing launches automatically, from a notification or from WorkManager. Room v11 is unchanged, no dependency or permission was added, and there is no new queue.

**Screen.** The Alerts screen has an "Emergency contact messages" section, from `DesigneeHandoffRepository` through a `SessionDisplay`:
- **Rows:** one per designee delivery of this account, showing the channel and the contact's current name ("Text message to …", "Email to …"), the alert's generic title and time, and a truthful status.
- **Action:** only a fresh PENDING row whose contact still exists offers a button ("Open messaging app" / "Open email app").
- **Statuses:**
  - "Not opened yet."
  - "Opened your … app with the prepared message. PHMS cannot confirm it was sent."
  - not offered because the consent or details changed, the contact was removed, there is no valid address, or the alert is more than 24 hours old;
  - interrupted too many times.
- **Dismissed alerts:** finished rows of a dismissed alert are hidden unless "Show dismissed" is selected. A row that can still be opened is always shown.
- **The note:** PHMS never sends by itself, the user decides whether to send, and nothing can be confirmed.

**Tap flow.**
1. **Login check:** the current login is required. The repository refuses a stale login.
2. **One at a time:** the button is disabled while a request runs, and the processor's claim makes any second request `IN_PROGRESS`.
3. **Ownership:** `DesigneeHandoffProcessor` checks that the alert's persisted owner is the viewer, and refuses another account's delivery as `NOT_FOUND`.
4. **Expiry:** a handoff 24 hours old or more is finalized as `SKIPPED / EXPIRED` and nothing opens.
5. **Claim and gate:** the processor claims (60-second lease), then holds `DesigneeMutationGate`. It re-reads the contact (ownership, revocation, channel consent, destination) and the delivery, which may have been invalidated by a contact edit.
6. **Login check at the last instant:** the launcher wrapper re-checks that this login is still current immediately before the launch. If not, the result is `NOT_STARTED`, the claim is released and no attempt is spent.
7. **Launch:** `AndroidComposerLauncher` needs a resumed Activity and uses `ACTION_SENDTO` (`smsto:` / `mailto:`, one URI-encoded recipient, the generic text).
8. **Results:**
   - opened: `HANDED_OFF`;
   - no app installed: released, retryable, with "No … app is installed";
   - storage failure: nothing opened, "Could not open it right now".

**Expiration (24 hours, documented and conservative).** `DesigneeHandoffExpiry` reuses `OwnerNotificationExpiry`'s window and rule: age is measured from detection, exactly 24 hours is expired, and a future detection time counts as age 0.
- **Rule:** `DeliveryRules.expireHandoff` finalizes PENDING rows, and IN_FLIGHT rows only after their lease expires, as `SKIPPED / EXPIRED` without an attempt. The owner's notification keeps its own rule.
- **When it runs:** expiry is applied on every tap and, owner-scoped, whenever the Alerts screen is shown (`expireStale`). The worker never touches designee rows.
- **The alert itself** stays in the app.

**Recovery.**
- A claim interrupted before the launch is released, or bounded by the lease.
- "Opened but not recorded" is reported as such and may be offered again (at-least-once).
- Missing apps and storage failures spend nothing.
- Contact edits, revocation and deletion skip outstanding rows (Stage 3).

**Tests.**
- **JVM:**
  - `DesigneeHandoffPresentationTest` (3): which rows can be opened; every state's wording; that no message or status claims sent, delivered or received (whole-word check); that rows contain no destination.
  - `DesigneeHandoffProcessorTest` (+1): the 24-hour boundary; expiry while claimed; that it stays expired.
- **Instrumented `DesigneeHandoffScreenTest` (5, real Room, recording launcher):**
  - listing and a tap opening the composer once with the right recipient and generic text, recorded `HANDED_OFF`, not offered again;
  - a missing app (row PENDING, 0 attempts), an expired alert (finalized when the screen opens) and a revoked contact;
  - dismissal hiding finished rows only, with the owner's notification untouched;
  - logout hiding everything and refusing a stale login;
  - five concurrent requests giving one launch; another account refused; a logout between claim and launch spending nothing; storage failure and recovery.
- **Instrumented `DesigneeHandoffJourneyTest` (1, the full emulator journey with the REAL launcher):**
  1. a new account adds an emergency contact on the screen (both consents);
  2. records an out-of-limit heart rate in Vital Signs;
  3. opens Alerts, which shows "Text message to …" and "Email to …";
  4. taps "Open messaging app", and `dumpsys` shows `com.google.android.apps.messaging` on top;
  5. taps "Open email app", and `com.google.android.gm` is on top.

  Both rows end `COMPLETED / HANDED_OFF` with one attempt. Send is never pressed. See `docs/verification/designee-handoff/`.

**Remaining SRA gaps (still unticked).**
- **COMM-005:** "delivered to the designees" can't be observed, and PHMS does not send automatically. The SRA's emulator constraint ("opening the correct app with the information filled in") is what is demonstrated.
- **MON-002 to MON-004:** the designee parts exist only through this user-initiated handoff.
- **Open decisions:**
  - MON-002 "or" versus "and";
  - self-reported misses (off);
  - the message wording and whether to include the user's name;
  - automatic SMS (not planned);
  - emergency contacts in Communication (COMM-003);
  - contacts in the encrypted backup.

### Stage 4 corrections after the Codex review

**HIGH: interrupted handoffs are recoverable in the UI.**
- **Two IN_FLIGHT states:** the screen now tells a live claim from an abandoned one.
  - lease live: "Opening… Please wait.", with no button;
  - lease expired, the alert inside 24 hours and the contact still present: "Opening was interrupted. Nothing is recorded as opened; you can try again.", with a button.
- **Lease expiry is never shown as success.** The processor stays the authority: a tap reclaims the delivery as a new generation, under the existing rules.
- **Refreshing:**
  - on every resume (`LocalLifecycleOwner`, `ON_RESUME`): rows are re-evaluated and `expireStale` runs;
  - while the screen stays visible: a ticker wakes at the next time-based change (`DesigneeHandoffPresentation.nextChangeAt`: a lease end or the 24-hour boundary), re-checking at most once a second, and only while some row can still change.

**HIGH: a live handoff can no longer lose its generation.**
- **The cause:** the claim used to be taken before `DesigneeMutationGate`. A request paused after its launch could outlive its lease, and a second request could then reclaim and open a second composer.
- **The fix:**
  - `DesigneeHandoffProcessor.handOff` now does read-only pre-checks, then acquires the gate, then (still holding it) re-reads, expires or claims, runs the final checks, launches and records the result.
  - A second request waits at most `gateWaitMillis` (5 s, by polling `tryLock`, so no lock leaks on cancellation and no thread is blocked). If the first is still running, it reports `IN_PROGRESS` without claiming.
  - `DesigneeHandoffRepository.expireStale` also holds the gate, so expiry never finalizes a row a live handoff is completing.
  - Contact edits already held it.
- **Bounds and authority:** the gate is held only for the claim, two reads, a synchronous launch and one write. Generation, lease and compare-and-set stay the durable authority across processes.
- **Process death:** exactly-once launch of an external app **cannot** be guaranteed across it. If PHMS dies after Android accepted the launch but before `HANDED_OFF` was written, the lease later expires and the handoff is offered again ("Opening was interrupted"). That is at-least-once and truthful: nothing is ever recorded as opened that was not, and nothing as sent.

**MEDIUM: the session authorization point is the launch itself.**
- **Main-thread section:** the final checks and the launch run as one synchronous block on the main thread (`launchContext`, `Dispatchers.Main.immediate`). This also fixes a latent off-main launch when a coroutine resumed on Room's thread.
- **`AndroidComposerLauncher.launchAuthorized`:**
  1. refuses off the main thread, and when the Activity is finishing or not RESUMED (paused or stopped);
  2. then calls `startActivity` inside `SessionBinding.runIfCurrent`.
- **The session lock:** `runIfCurrent` is a new additive method on `SessionManager` and `LoginViewModel`. It holds the session manager's lock while checking the stamp (account plus login generation) and the idle deadline, and while `startActivity` runs. So a logout, account switch or idle expiry either takes effect first (`NOT_STARTED`, claim released unspent) or waits until the launch has returned.
- **No extension:** nothing in the handoff calls `recordInteraction`, so a handoff never extends the session. The app's existing touch handling still counts a tap as activity, as for every screen.
- **Remaining boundary:** this covers PHMS's own session. What the other app does after `startActivity` is outside it.

**MEDIUM: evidence.**
- **Automated, for SMS:** the journey reads the real Google Messages composer through `UiAutomation`'s accessibility tree (not OCR). It shows the recipient and has exactly the generic SMS text in its field; the test then clears the field, so no draft is retained.
- **Email:** Gmail on this emulator has no account and closes its composer, so the email prefill is proven at the intent level (`DesigneeHandoffRoomTest`), plus Gmail having been started. A manual procedure with a test-only account is documented. `docs/verification/designee-handoff/README.md` separates what is automated from what is manual.

**Tests added for the review.**
- **JVM:**
  - `DesigneeHandoffPresentationTest` (+1): live versus expired lease, the 24-hour boundary, `nextChangeAt`.
  - `DesigneeHandoffProcessorTest` (+1, 1 rewritten): authorization refused at the launch; a second request during a live handoff past its lease gets `IN_PROGRESS` and never steals it; abandoned-claim recovery.
- **`DesigneeHandoffConcurrencyTest` (3, real Room, latches):**
  - A holds after Android accepted its launch; the clock passes its lease; B gets `IN_PROGRESS` and the row stays generation 1; A completes `HANDED_OFF`; one launch in total;
  - an expiry sweep waits for a live completion and does not overwrite it;
  - an abandoned claim is recovered after its lease, and its stale result is rejected.
- **`DesigneeHandoffLifecycleTest` (7, real `ComponentActivity`):**
  - an interrupted handoff waits for its lease, then becomes retryable on screen, and a double tap opens one composer (generation 2);
  - reopening Alerts after the lease offers the retry;
  - resuming after 24 hours finalizes durably;
  - logout, account switch and idle expiry at the last moment refused at the launch, and off-main refused;
  - a paused Activity never even asks for authorization;
  - a logout from another thread waits for the authorized section;
  - a valid launch, and an idle expiry while a request is pending, opening nothing and spending nothing.
- **Rewritten (the old scenario is now impossible by design):**
  - `DesigneeInvalidationTest`: an edit during a live claim waits, and an abandoned claim is invalidated;
  - `DesigneeHandoffScreenTest`: the logout-while-pending case.
- **`DesigneeHandoffJourneyTest`:** now verifies the Messages prefill.
