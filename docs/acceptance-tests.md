# PHMS acceptance and integration gates — November 19, 2026

This checklist is for disposable accounts and test records only. It is **not** an assertion that tests have passed. Run Android Studio Gradle build before doing any interactive testing.

## Build and migrations

- [ ] `./gradlew :app:assembleDebug` completes with no Kotlin/KSP/Room errors.
- [ ] `./gradlew :app:testDebugUnitTest` executes existing and added unit tests.
- [ ] `./gradlew :app:connectedDebugAndroidTest` executes on an emulator.
- [ ] Upgrading a populated Room v7 database to v8 preserves users, doctors, medicine types, login logs and private records without destructive migration.
- [ ] Verify new Food, Daily Plans, Weight, Notes and Note Details tables/foreign keys. Note details cascade on parent note deletion.
- [ ] Verify no separate `phms_features.db` is created by the integrated app. Existing unrelated teammate-device DB data is not silently imported or deleted.

## Authentication and navigation — §4.1

- [ ] Registration requires all mandatory fields, validates international phone, confirms persistence before success and returns to Login.
- [ ] Login checks username/email, correct password and the approved failed-attempt policy.
- [ ] Recovery validates security answer, password and lock policy without inventing Forgot Username.
- [ ] Logout and ten-minute inactivity revoke protected navigation and data access.
- [ ] Back after logout or account deletion cannot reopen protected content.
- [ ] Dashboard, drawer, Settings and available routes work in light/dark modes and with a screen reader.
- [ ] Large fonts, small screens, keyboard, card hover/press and drawer animation remain usable.

## Data Maintenance — §4.9

- [ ] Add Doctor validates, saves and persists contact details for the owner only.
- [ ] Medicine Type add: duplicate policy, shared catalog visibility and stable IDs.
- [ ] Edit Doctor/Medicine Type prefills; Submit saves; Cancel/Exit discard; wrong-account updates fail.
- [ ] CSV exports account contact, Doctors, Medicine Types, Food, Daily Plans, Weight, Notes and note details, with escaped quotes/commas/newlines and no credential material.
- [ ] PDF exports the same included records, opens in a PDF viewer and paginates long content; investigate earlier reported save-but-cannot-open issue.
- [ ] Saving, opening, sharing, failed destinations and file-picker cancellation produce accurate feedback.
- [ ] Delete Account wrong password does not delete; correct password deletes the original owner's linked local records in one transaction; another owner remains.
- [ ] Logout, expiry and account switching during async operations cannot write data to another account.

## Imported Diet — §4.4/001–004

- [ ] Food Tracker lists today's foods/current diet; saves name/calories/type and updates sum.
- [ ] Exceeding configured daily target asks Yes/No. No leaves data unchanged; Yes saves exactly once.
- [ ] Calorie Tracker saves target/intake/burned and shows daily summary on reopen.
- [ ] Weight Tracker persists dated weights, history and gain/loss summary.
- [ ] Invalid, empty, out-of-range, cancelled and exited drafts do not change saved records.

## Imported Notes — §4.5/001–004

- [ ] General note create/edit/display/delete, type and priority changes, auto author/date/ID.
- [ ] Recipe fields, rating and favorite flag persist, with note relationship retained.
- [ ] Diet description fields, goal and foods to avoid persist and can be edited/deleted.
- [ ] Health articles save/display/search and appear in the documented saved-article recommendation view.
- [ ] Delete confirmation Cancel retains the note. Edit Cancel/Exit does not persist draft changes.
- [ ] Test only approved priority/rating ranges and article recommendation policy; these are not specified precisely in SRA.

## Imported Search — §4.6/001–004

- [ ] Category and case-insensitive keyword find only the signed-in owner's Diet and Notes data.
- [ ] No Results displays exact text "No results found", and a new search can succeed.
- [ ] Cancel resets query/results; Exit/Back navigate without stale results.
- [ ] Last/next appointment returns actual recorded doctor and date once owner-scoped appointment provider is integrated.
- [ ] Medication History returns actual taken medicines with date/time once dose provider is integrated.
- [ ] Vital Signs and remaining categories do not claim results while providers are missing.

## Encrypted Cloud Backup and Restore — §4.9/004–005

- [ ] Configure Google Drive API + correct Android OAuth signing identity and consent test user.
- [ ] Serialize **all** deployed owner-owned records; encrypt on device with AndroidKeyStore AES-GCM.
- [ ] Verify real Drive upload and returned file ID; update last backup time only on confirmed success.
- [ ] List actual remote backups; select and confirm. Reject wrong owner/key/version/tampered data.
- [ ] Restore all included tables atomically; preserve originals on failure or collision.
- [ ] Verify original-installation restore only. Installation-bound key does not survive uninstall/new device; do not claim cross-device restore.
- [ ] Decide and document how remote backups are retained/deleted on account deletion.
- [ ] No mock/local-only upload may be accepted as cloud backup.

## External dependencies and release gate

- [ ] Integrate actual Medication, Vital Signs and Appointment repositories, with owned relationships and their own non-destructive migrations, before claiming full Search/Backup/Restore.
- [ ] Connect Doctor and Medicine Type consumers to Communication and Medication as those teammates deliver them.
- [ ] Review diff for secrets, unrelated work, generated files and regressions.
- [ ] Do not merge into `main` before build/tests and user review. Teammate source branch remains unchanged.


## November 19 Google Drive implementation update (not yet executed)

The earlier checklist item “configure Google Drive” remains an external prerequisite, but this branch now contains actual `DriveBackupTransport`, `CloudBackupScreen`, Google Identity scope authorization, resumable ciphertext upload with read-back verification, backup listing, confirmation-based restore, and last-success timestamp recording. Do not claim that they work until Google Cloud OAuth is registered and they pass the following acceptance checks:

- [ ] `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest` succeeds with Google Play Services dependency.
- [ ] Google test user authorizes **drive.appdata** and backup completes with a verified success message and timestamp.
- [ ] Denied consent, network failure or missing OAuth configuration yields an error without a timestamp change.
- [ ] Reopen screen and list actual cloud backups; choose one and cancel confirmation without changing records.
- [ ] Confirm restore: the appropriate owner's Doctors, Medicine Types, Diet, Weight, Notes and Note Details return to the backed-up snapshot; other accounts are unchanged.
- [ ] Corrupt downloaded data, lost installation key, expired session, foreign account payload and constraint collision all reject the restore without data loss.
- [ ] Retry works after authorization and network failures.
- [ ] Account deletion remote-retention policy is explicitly reviewed; no automatic remote deletion is currently implemented.

See `docs/google-drive-backup-setup.md` for the required project, SHA-1 and OAuth instructions.
