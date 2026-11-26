# PHMS Implementation Phases and Milestones

**Project:** Personal Health Monitoring System (PHMS) | CSE 3310, Fall 2026 | Team 13\
**Document date:** November 10, 2026\
**Planning baseline:** PHMS SRA Increment 2, version 1.0, Section 7; `requirements.md`; `engineering.md` Section 10; `techstack.md`\
**Document status:** Implementation plan, not evidence that any code is complete; Kotlin/Compose implementation decision recorded November 10, 2026

## 1. How to use this plan

This plan converts the nine steps of `engineering.md` Section 10 into phases with owners, dependencies, acceptance gates, requirement checklists, and deliverables. It preserves the dates and **TBC** status recorded in the signed PHMS SRA Section 7. The phases are a **dependency/build sequence**, not nine consecutive, non-overlapping calendar blocks: multiple developers must work in parallel to meet the SRA schedule. A phase may begin once its required interfaces or stubs are available, while its full entry gate remains tracked.

- **Scope authority:** Signed PHMS SRA governs scope and dates. `requirements.md` supplies IDs and traceability; `engineering.md` supplies proposed implementation contracts. Do not silently change a signed requirement.
- **Language deviation:** The signed SRA says Java, but the team selected Kotlin/Jetpack Compose and GitHub `main` contains that scaffold. Obtain instructor/GTA sign-off and a recorded SRA revision or exception; this plan does not assert approval.
- **Status convention:** `[ ]` means not verified as done. Do not mark work complete without merged code and passing evidence. The SRA's *Complete* entries for UML and SRA are historical statuses, not implementation completion.
- **Owner convention:** Module owners are accountable for implementation and module tests. **Shared** means all four team members coordinate shared infrastructure and integration; it does not assign a single lead.
- **Gate evidence:** Use a PR/commit, build or test output, emulator screenshot or demo record, and updated requirement tracker. Record blockers explicitly.
- **Calendar warning:** As of November 10, homepage and Registration/Login deadlines have passed; Vital Signs and Notes are due November 10. Their SRA status remains TBC until the team verifies actual completion. No deadlines have been silently moved.

## 2. Ownership

| Workstream | Accountable owner | Requirement IDs |
| --- | --- | --- |
| Registration and Login | Prabin Uprety | REG-001 to REG-004 |
| Vital Signs | Sabik Ghimire | VIT-001 to VIT-004 |
| Medication | Mark Raj | MED-001 to MED-005 |
| Diet | Isankumar Ghetiya | DIET-001 to DIET-004 |
| Notes | Isankumar Ghetiya | NOTE-001 to NOTE-004 |
| Search | Isankumar Ghetiya | SRCH-001 to SRCH-004 |
| Monitoring System | Sabik Ghimire | MON-001 to MON-004 |
| Communication | Mark Raj | COMM-001 to COMM-005 |
| Data Maintenance | Prabin Uprety | DM-001 to DM-007 |
| Shared setup, Room, integration | Shared (Sabik proposed as implementation lead for database/session; team review required) | Cross-cutting infrastructure; no additional SRA requirement IDs |

**Cross-owner integration:** Mark and Sabik jointly integrate dose reminders and missed-dose monitoring; Sabik and Mark integrate vital/conflict alerts with `AlertSender`; Prabin makes doctor, contact, medicine-type, and appointment tables available to Mark, Sabik, and Isankumar; Isankumar depends on those appointments and Mark's dose history for Search.

## 3. Official Section 7 milestone baseline

These dates are transcribed from the **PHMS** SRA Section 7, not from a course template. **TBC** is the SRA's recorded status, not a claim of progress.

| Official task / milestone | Start | End / due | SRA status | Assigned execution owner |
| --- | --- | --- | --- | --- |
| Prepare UML diagrams | 2026-09-10 | 2026-09-24 | Complete | Team |
| Create official SRA document | 2026-09-27 | 2026-10-29 | Complete | Team |
| Application Homepage design | 2026-10-30 | 2026-11-04 | TBC | Shared |
| Registration and Login | 2026-10-30 | 2026-11-06 | TBC | Prabin Uprety |
| Vital Signs | 2026-11-02 | 2026-11-10 | TBC | Sabik Ghimire |
| Medication | 2026-11-02 | 2026-11-12 | TBC | Mark Raj |
| Diet | 2026-11-04 | 2026-11-12 | TBC | Isankumar Ghetiya |
| Notes | 2026-11-04 | 2026-11-10 | TBC | Isankumar Ghetiya |
| Search | 2026-11-09 | 2026-11-16 | TBC | Isankumar Ghetiya |
| Monitoring System | 2026-11-09 | 2026-11-18 | TBC | Sabik Ghimire |
| Communication | 2026-11-09 | 2026-11-16 | TBC | Mark Raj |
| Data Maintenance | 2026-11-11 | 2026-11-18 | TBC | Prabin Uprety |
| Test Plan Delivery | 2026-11-01 | 2026-11-24 | TBC | Team |
| External Documentation (User Manual) | 2026-11-26 | 2026-12-01 | TBC | Team |
| Final Project Delivery and Team Presentation | 2026-11-26 | 2026-12-01 | TBC | Team |

**Scheduling interpretation:** Although Data Maintenance has an official November 11 start, its doctors/contacts/medicine-types/appointments foundation must be available earlier as a dependency for Medication, Communication, Monitoring, and Search. Treat foundation work in Phase 2 as enabling infrastructure and track DM-001 to DM-003 against the official November 18 milestone. This is an implementation dependency, **not** a revision of the signed schedule. Similarly, Medication implementation needs to start early even though its full reminder flow depends on shared background and communication services.

## 4. Phase gates and work packages

### Phase 0: Shared project foundation

**Build-order step:** 1\
**Owner:** Shared; Sabik proposes to implement the Room/session foundation on `feature/database-session` with Prabin reviewing authentication interfaces\
**Status note (2026-11-26):** Prabin's `feature/registration-login` implements the canonical `PhmsDatabase`, authentication and `SessionManager`. The local integration branch `integration/vital-signs-db` adds Vital Signs tables as Room version 9 (see `engineering.md`, "November 26, 2026 integration"). Checkboxes are not ticked here until the team reviews and verifies them.\
**Official milestones supported:** Application Homepage design (October 30 to November 4); every later module.

**Entry criteria**
- [ ] Team can access the GitHub repository and agreed Android Studio project.
- [ ] All developers have the signed SRA, `requirements.md`, `engineering.md`, and `techstack.md`.
- [ ] Team has agreed how shared Room entities and DAO contract changes will be reviewed.

**Implementation work**
- [ ] **Reuse** the existing Kotlin/Jetpack Compose Android app module, `com.phms.app`, minSdk 26. Do not scaffold a second app or overwrite Prabin's registration screen. Request course approval for the SRA Java deviation.
- [ ] Add Room + KSP dependencies to existing Gradle version catalog, then implement the shared Room database (canonical: `PhmsDatabase`, `phms.db`; the separate `AppDatabase` proposal was retired on 2026-11-26), initial agreed entities/DAOs, migrations/seed hooks, and coroutine/Flow repositories. Seed shared medicine types, drug-interaction demo entries, and articles where specified; do not claim all tables exist before implementing them.
- [ ] Implement Kotlin `SessionManager` with process-memory-only active user and ten-minute inactivity handling; protect Compose routes from the existing Activity host and clear the protected navigation stack on logout.
- [ ] Set up notification channels, permissions/manifest entries, WorkManager startup, AlarmManager/boot receiver registration, and navigation placeholders.
- [ ] Add JUnit4, Room in-memory test setup, Git ignore rules, and basic build instructions.
- [ ] Define cross-module contracts for user IDs, contact/doctor IDs, appointments, dose events, monitoring alerts, and notification content.

**Exit criteria / evidence**
- [ ] Clean checkout opens and builds in Android Studio and launches on the standard emulator.
- [ ] Room database can be created, seeded, and queried through suspend/Flow DAOs without main-thread blocking; cross-user read/update/delete attempts fail.
- [ ] No dashboard or health-data Compose destination is accessible without a valid session; fresh app process requires login.
- [ ] A shared contract is documented and every module owner can compile against it.

**Requirement checklist:** No standalone SRA requirement is fully delivered in this phase. Foundational dependencies for REG-001 to REG-004; DM-001 to DM-003; MED-001 to MED-005; MON-001 to MON-004; COMM-001 to COMM-005; SRCH-001 to SRCH-004.

**Deliverables:** Launchable skeleton, Room/schema and seed code, session shell, common navigation, build/test baseline, integration contract.

### Phase 1: Registration, Login, Logout, Dashboard

**Build-order step:** 2\
**Owner:** Prabin Uprety\
**Official milestone:** Registration and Login, October 30 to November 6 (TBC); homepage October 30 to November 4 (TBC).

**Entry criteria**
- [ ] Phase 0 session, user entity/DAO, hashing utilities, and dashboard shell are available.
- [ ] Login/reset lock behavior not specified by the SRA has a tracked decision (do not hardcode an unapproved duration).

**Requirement checklist**
- [ ] **REG-001:** Register unique user with specified personal information, username/password validation, security question, secure storage, and registration success/error feedback.
- [ ] **REG-002:** Log in via user ID or e-mail; enforce three attempts, log successful login timestamp, isolate dashboard to active user.
- [ ] **REG-003:** Verify reset inputs/security answer, permit valid password change, enforce three reset attempts and team-approved lock policy.
- [ ] **REG-004:** Manual logout, no protected-data visibility after logout, ten-minute inactivity logout, another user can sign in.

**Exit criteria / evidence**
- [ ] Each requirement has a successful and failing-path test; username and password edge cases are tested.
- [ ] Two registered users cannot view one another's data or use stale navigation after logout.
- [ ] Cold app launch, login, logout, reset, and inactivity behavior work on emulator.
- [ ] Exact specified user messages are shown; no secrets stored in plain text or logged.

**Deliverables:** Registration/login/forgot-password Compose screens, session enforcement, dashboard, auth JUnit/Room tests, screenshots.

### Phase 2: Data Maintenance foundation

**Build-order step:** 3\
**Owner:** Prabin Uprety; shared schema changes reviewed by Shared\
**Official milestone:** Data Maintenance, November 11 to November 18 (TBC). The early foundation is a dependency, not an altered SRA date.

**Entry criteria**
- [ ] Room entity and DAO contracts from Phase 0 are stable.
- [ ] At least a session-protected test path exists for maintenance forms.

**Requirement checklist**
- [ ] **DM-001:** Add saved doctor with valid contact info; contact is selectable by Communication.
- [ ] **DM-002:** Add new medicine type without code changes; type becomes selectable in Medication.
- [ ] **DM-003:** Edit stored doctor/medicine-type/contact records and related appointment/profile data as supported by the engineering contract; validate and persist changes.
- [ ] Implement owner-scoped `doctors`, `emergency_contacts`, `appointments`, and `medicine_types` DAOs and simple edit/list screens.

**Exit criteria / evidence**
- [ ] Add/edit persists after app restart, validates required inputs, and cannot cross user boundaries.
- [ ] Search can read a user's dated appointments; Medication can read medicine types; Communication and Monitoring can read doctors/designees.
- [ ] Shared schema and IDs are integrated and tested before downstream teams rely on them.

**Deliverables:** Doctor, contact, appointment, and medicine-type CRUD foundation and DAO integration tests. **DM-004 to DM-007 remain open until Phase 7.**

### Phase 3: Independent record modules in parallel

**Build-order step:** 4\
**Owners:** Sabik Ghimire (Vital Signs); Isankumar Ghetiya (Diet and Notes)\
**Official milestones:** Vital Signs November 2 to November 10; Notes November 4 to November 10; Diet November 4 to November 12 (all TBC).

**Entry criteria**
- [ ] Phase 0 Room, session, navigation, and test harness are usable.
- [ ] Per-user DAO filtering and module-specific screen shells are available.

**Vital Signs, Sabik**
- [ ] **VIT-001:** Save dated blood pressure, glucose, cholesterol, and heart-rate readings with correct units.
- [ ] **VIT-002:** Reject missing, nonnumeric, and impossible values before persistence.
- [ ] **VIT-003:** Edit existing reading, revalidate, and persist edits.
- [ ] **VIT-004:** Compare readings to configurable safe limits and create out-of-limit alert for Monitoring.

**Diet, Isankumar**
- [ ] **DIET-001:** Log food and its calories; display saved entries.
- [ ] **DIET-002:** Warn when a food entry exceeds daily calorie goal; implement Yes/No save choice.
- [ ] **DIET-003:** Display daily calorie goal, consumed/burned/net/remaining totals and supported updates.
- [ ] **DIET-004:** Record and summarize weight measurements and changes.

**Notes, Isankumar**
- [ ] **NOTE-001:** Create, view, edit, prioritize, and delete a general note as specified.
- [ ] **NOTE-002:** Create, view, edit, and delete recipe notes and their detail records.
- [ ] **NOTE-003:** Create, view, edit, and delete diet-description notes.
- [ ] **NOTE-004:** Create, view, edit, and delete health-article notes, with recommended-article handling per approved data plan.

**Exit criteria / evidence**
- [ ] All twelve requirement paths persist locally, validate input, and respect `userId` separation.
- [ ] Vital limit violations create an event consumable by Sabik's Monitoring module; user-configurable limits persist.
- [ ] Diet calculation boundary tests and Notes detail-row transaction/delete tests pass.
- [ ] Module owners provide screenshots, unit/in-memory Room results, and merged integration branches.

**Deliverables:** Vital, Diet, and Notes screens/data/logic/tests. Alert delivery itself is finalized in Phase 5.

### Phase 4: Medication, reminders, Monitoring

**Build-order step:** 5\
**Owners:** Mark Raj (Medication, MED requirements); Sabik Ghimire (Monitoring, MON requirements). Both share end-to-end dose-event integration.\
**Official milestones:** Medication November 2 to November 12; Monitoring November 9 to November 18 (TBC).

**Entry criteria**
- [ ] Phase 2 medicine types and emergency contacts are queryable.
- [ ] Shared `medications`, `dose_events`, `drug_interactions`, and `alerts` contracts exist.
- [ ] Alarm/notification infrastructure is available; emulator notification and exact-alarm behavior can be tested.
- [ ] Team decisions on reminder repeat interval and rolling dose-window length are tracked; proposed values are not silently treated as approved.

**Medication, Mark**
- [ ] **MED-001:** Add validated medicine, schedule/dates/dosage and its planned dose events.
- [ ] **MED-002:** Check interactions before scheduling; unverified conflicts block scheduling; life-threatening conflicts feed Monitoring.
- [ ] **MED-003:** Deliver privacy-safe scheduled reminders, up to five alerts; cancel repeats when resolved.
- [ ] **MED-004:** Confirm a dose as taken only through a logged-in in-app screen and save timestamp/history.
- [ ] **MED-005:** Record unanswered dose as missed and notify user; invoke the **single shared missed-dose handler**.

**Monitoring, Sabik**
- [ ] **MON-001:** Check schedules in the background for all registered users even while logged out; recover missed/rescheduled alarms after reboot.
- [ ] **MON-002:** Recheck dangerous medicine combinations at dose time and create immediate alert routed to Communication.
- [ ] **MON-003:** Check dose-consumption outcome; reuse **the same missed-dose event/handler as MED-005**, with escalation to opted-in designees. Do not create another missed-dose record or independent five-alert counter.
- [ ] **MON-004:** Handle out-of-limit Vital Signs events and route alerts to the user/designees.

**Single implementation boundary for MED-005 + MON-003**

1. Mark owns `DoseAlarmReceiver` reminder count and the `dose_events` transition from `PENDING` to `TAKEN` or `MISSED`; Sabik owns `MonitoringWorker` recovery and monitoring/escalation checks.
2. Both invoke a **single idempotent missed-dose transition** (shared contract): only the first successful `PENDING -> MISSED` update may produce the user notification and one `MISSED_DOSE` alert. Duplicate alarm/worker execution must not generate duplicate rows or alerts.
3. Sabik routes that `MISSED_DOSE` alert to the designees through Mark's Phase 5 `AlertSender`. MED-005 verifies dose status and user notice; MON-003 verifies monitoring outcome and escalation. **Two requirement IDs, one event/feature, separate test assertions.**
4. A `TAKEN` dose never becomes `MISSED`; a `MISSED` dose never becomes `TAKEN` without a separately approved correction feature. No requirement is removed or merged from the tracker.

**Exit criteria / evidence**
- [ ] Schedule -> reminder -> taken and schedule -> five unanswered alerts -> missed both work on emulator.
- [ ] Reminder contains first name only, no medicine name or dosage, and requires login before confirmation.
- [ ] Logged-out/background reminders, reboot rescheduling, and cross-user separation pass.
- [ ] Life-threatening conflict and out-of-range vital alerts reach the shared alert queue; full outbound delivery gate is Phase 5.
- [ ] Concurrent alarm/worker test yields a single missed event and single escalation event.

**Deliverables:** Medication CRUD/history, alarm scheduler/receivers, monitoring worker, boot recovery, alerts, conflict and dose-schedule tests, integration recordings/screenshots.

### Phase 5: Communication and alert dispatch

**Build-order step:** 6\
**Owner:** Mark Raj; integration with Sabik Ghimire for MON alerts\
**Official milestone:** Communication November 9 to November 16 (TBC).

**Entry criteria**
- [ ] Phase 2 doctors and emergency contacts are accessible per logged-in user.
- [ ] Phase 4 emits standardized `MISSED_DOSE`, `CONFLICT`, and `VITAL_OUT_OF_LIMIT` events.
- [ ] Team has reviewed differences between SRA wording and emulator/offline limitations, especially COMM-002 and COMM-005.

**Requirement checklist**
- [ ] **COMM-001:** Validate saved doctor/contact recipient, save outbound message and launch e-mail app with recipient/subject/body.
- [ ] **COMM-002:** Support SRA-required doctor-reply save, unread notification and mark-read behavior. The engineering proposal to **manually record** the reply remains **unapproved** until team/SRA decision; do not claim a true inbox exists.
- [ ] **COMM-003:** Launch SMS composer for an allowed saved contact with number/content filled.
- [ ] **COMM-004:** Open phone dialer with saved contact's number.
- [ ] **COMM-005:** Send Monitoring alerts to configured designees via required channels. Engineering proposes automatic SMS and prompted e-mail, but this departs from automatic e-mail delivery stated in the requirement; resolve and document before sign-off.

**Exit criteria / evidence**
- [ ] Recipient validation and user ownership checks prevent cross-user messages.
- [ ] E-mail, SMS, and dialer intents launch on standard emulator with correct populated values.
- [ ] Every Monitoring alert type maps to correct opt-in designees, avoids sensitive detail, and records delivery/prompt state.
- [ ] COMM-002 and COMM-005 actual behavior, limits, and any approved SRA change are recorded; unfinished or noncompliant behavior remains open.

**Deliverables:** Communication screens, intent helpers, `AlertSender`, integration tests/screenshots, documented external-app/emulator limitations.

### Phase 6: Search and historical views

**Build-order step:** 7\
**Owner:** Isankumar Ghetiya\
**Official milestone:** Search November 9 to November 16 (TBC).

**Entry criteria**
- [ ] Phases 2 to 4 expose owner-scoped records through stable DAOs.
- [ ] Appointments seeded/entered through REG-001 and/or maintained through DM-003 are queryable.

**Requirement checklist**
- [ ] **SRCH-001:** Search supported stored record categories, filtered strictly to active `userId`.
- [ ] **SRCH-002:** Show exact text `No results found` with another-search option on zero matches.
- [ ] **SRCH-003:** Show last and next doctor appointments, with doctor/date. **Correct dependency: REG-001 and DM-003, not REG-004.** REG-004 is Logout.
- [ ] **SRCH-004:** Show medicine taken history and timestamps from medication/dose-event records.

**Exit criteria / evidence**
- [ ] Empty, matching, and cross-user searches are tested.
- [ ] Last appointment uses latest past date; next uses nearest future date; missing entries are handled safely.
- [ ] Medication history matches taken-dose data and does not expose another user's records.
- [ ] Tests and traceability cite the corrected SRCH-003 precondition.

**Deliverables:** Search screen, scoped DAO queries, appointment/history actions, JUnit/Room tests, screenshots.

### Phase 7: Backup, restore, export, delete account

**Build-order step:** 8\
**Owner:** Prabin Uprety; integration of per-module data tables with Shared\
**Official milestone:** Data Maintenance November 11 to November 18 (TBC).

**Entry criteria**
- [ ] Phase 2 CRUD foundation and all other module data schemas are integrated.
- [ ] Ownership, encryption and restore-key strategy are documented; team has evaluated SRA cloud backup requirement against the proposed file-picker implementation.

**Requirement checklist**
- [ ] **DM-004:** Export logged-in user's records as encrypted backup, track last backup time, handle Retry/Cancel. **SRA requires cloud upload; a chosen Drive location through file picker is an engineering proposal requiring approval.**
- [ ] **DM-005:** Select backup, confirm and restore own records transactionally; validate errors and replacement semantics. **SRA calls for a backup list; file picker is a proposed alternative.**
- [ ] **DM-006:** Export logged-in user's records in PDF or CSV for download/sharing.
- [ ] **DM-007:** Warn, require password, delete that user's data and related alarms, log out, preserve other users.
- [ ] Reverify **DM-001**, **DM-002**, **DM-003** integrated from Phase 2.

**Exit criteria / evidence**
- [ ] Backup files are encrypted, no other user's records are included, and corrupted/wrong file restore is rejected safely.
- [ ] Restore consistency is checked; key constraints and same-device/install limitations are documented if Keystore strategy is used.
- [ ] PDF/CSV content matches only the active user's data.
- [ ] Account deletion removes user's records/alarms without harming another registered user.
- [ ] Any cloud/list-of-backups SRA deviation has explicit approval and is reflected in the signed requirement change process; otherwise leave it as an open requirement.

**Deliverables:** Backup/restore/export/delete screens, encryption and transaction code, recovery tests, sample exports, updated user-manual limitations.

### Phase 8: Verification, delivery, and demonstration

**Build-order step:** 9\
**Owner:** Shared, with each module owner writing/executing their module's tests\
**Official milestones:** Test Plan November 1 to November 24; User Manual November 26 to December 1; final binder/demo November 26 to December 1 (TBC).

**Entry criteria**
- [ ] Each owner submits build status, open issues, and test evidence for their module.
- [ ] All nine modules compile together on the standard emulator.
- [ ] All proposed implementation defaults affecting requirement compliance have been decided or logged as blockers.

**Verification checklist**
- [ ] Trace all **41** SRA requirements to owner, implementing code, positive/negative test cases, and outcomes. No requirement disappears because of shared implementation.
- [ ] Create a class-format Test Plan table per module (at least five cases per module) with preconditions, steps, inputs, expected and actual results, and blank unexecuted outcomes.
- [ ] Run JUnit rule/logic tests, Room in-memory tests, and emulator manual end-to-end tests; note any failures and reruns.
- [ ] Prove user isolation, secure registration/password reset, ten-minute auto logout, and no private content on lock screen/notifications.
- [ ] Prove reminder five-alert flow, logged-out/background behavior, reboot recovery, no duplicate missed-dose event, and conflict/vital alert routing.
- [ ] Demonstrate call/text/e-mail app opening, search/no-results, backup/restore/export, and account deletion.
- [ ] Capture **actual** emulator screenshots for final User Manual; do not invent screenshots or mark untested functionality passed.
- [ ] Complete peer review and fix or document all blockers before presentation.

**Exit criteria / evidence**
- [ ] Test Plan is delivered by **November 24, 2026**, with actual outcomes accurately distinguished from not-run cases.
- [ ] User Manual, final binder, and rehearsed integrated emulator demo are ready by **December 1, 2026**.
- [ ] Requirement tracker, final ownership, test evidence, and known limitations match the delivered APK/repository.

**Deliverables:** `testplan.md`, test artifacts, peer-review notes, `user-manual.md` and screenshots, binder inputs, final demo script/rehearsal notes.

## 5. Requirement-to-phase coverage audit

**Every SRA requirement is assigned to exactly one primary implementation phase; dependent integrations can appear in later phases.**

| Primary phase | Requirements | Owner | Count |
| --- | --- | --- | ---: |
| 1 | REG-001, REG-002, REG-003, REG-004 | Prabin Uprety | 4 |
| 2 | DM-001, DM-002, DM-003 | Prabin Uprety | 3 |
| 3 | VIT-001, VIT-002, VIT-003, VIT-004 | Sabik Ghimire | 4 |
| 3 | DIET-001, DIET-002, DIET-003, DIET-004 | Isankumar Ghetiya | 4 |
| 3 | NOTE-001, NOTE-002, NOTE-003, NOTE-004 | Isankumar Ghetiya | 4 |
| 4 | MED-001, MED-002, MED-003, MED-004, MED-005 | Mark Raj | 5 |
| 4 | MON-001, MON-002, MON-003, MON-004 | Sabik Ghimire | 4 |
| 5 | COMM-001, COMM-002, COMM-003, COMM-004, COMM-005 | Mark Raj | 5 |
| 6 | SRCH-001, SRCH-002, SRCH-003, SRCH-004 | Isankumar Ghetiya | 4 |
| 7 | DM-004, DM-005, DM-006, DM-007 | Prabin Uprety | 4 |
| **Total** | **41 requirements / 9 functional modules** | | **41** |

**Primary requirement ownership does not change for an integration:** MED-005 remains Mark's; MON-003 remains Sabik's; both test one shared missed-dose transition. VIT-004 and MON-004 use the same underlying vital threshold event, with Sabik accountable for both checks. MON alert generation and COMM-005 delivery remain separate requirements.

## 6. Integration checkpoints and handoffs

| Producer -> consumer | Required handoff | Acceptance check |
| --- | --- | --- |
| Shared -> all owners | Room schema/DAOs, Kotlin `SessionManager`, Compose navigation guard, notification contracts | Clean project builds, user-scoped DAO test passes |
| Prabin -> Mark | `medicine_types`, doctors, contacts, profile identifiers | Mark can add a medication using stored type and access designee data |
| Prabin -> Isankumar | appointments with doctor references, edit behavior | Last/next appointment queries return correct owner's rows |
| Sabik -> Mark | standard vital/conflict/missed alert payload | `AlertSender` accepts alert by type and owner/designee IDs |
| Mark -> Sabik | dose-event IDs, single `PENDING -> MISSED` transition API, reminder status | Alarm and Worker cannot double-mark or double-alert |
| Mark -> Isankumar | medication/dose-event history query | SRCH-004 returns correct taken-dose timestamps |
| All owners -> Prabin | complete per-user table inventories | Backup/export/delete includes each module and excludes other users |
| All owners -> Shared | tests, screenshot evidence, build notes | Integrated emulator demo follows expected paths |

## 7. Corrections and unresolved decisions

### Corrections applied in this implementation plan

1. **SRCH-003 dependency reference:** The SRA's reference to Registration and Login 004 is incorrect because **REG-004 is Logout**. Appointment dates are entered in **REG-001** and may be maintained via **DM-003**. The corrected dependency is used in Phase 6, implementation notes, and future test traceability. The signed SRA itself is not edited by this plan.
2. **MED-005 / MON-003 overlap:** Both remain independent SRA IDs, but share a **single, idempotent missed-dose transition and alert event**. Mark Raj owns the Medication status/reminder side; Sabik Ghimire owns Monitoring follow-up/escalation. Phase 4 explicitly assigns separate acceptance tests to avoid double-counting or dropped coverage.

### Still needing an explicit team/SRA decision

| Item | Reason / decision needed | Impacted phase |
| --- | --- | --- |
| REG-003 reset lock duration | SRA says lock after three tries, but not for how long; 15 minutes is only a proposed default | 1 |
| MED-003 repeat interval | SRA says up to five alerts but not the interval; five minutes is proposed | 4 |
| Rolling dose-event window | Seven days ahead is an engineering default, not SRA scope | 4 |
| Vital safe limits and daily calorie default | Engineering tables/2000 calories are proposed; users must be able to change appropriate limits | 3 |
| MON-002 conflict handling | Ensure monitoring conflict checks do not silently suppress required missed-dose handling or designee alerts | 4-5 |
| COMM-002 reply intake | A manually entered reply does not automatically receive e-mail; SRA intent must be resolved | 5 |
| COMM-005 e-mail delivery | Prompting an e-mail app is not guaranteed automatic delivery required by SRA | 5 |
| DM-004 cloud upload | File picker to Drive is proposed instead of built-in cloud upload | 7 |
| DM-005 backup list and key lifetime | File picker differs from SRA list; Android Keystore same-install constraint limits restore | 7 |
| DM-002 medicine types shared across users | Shared catalog is proposed in engineering; confirm intended data isolation policy | 2 |
| Other `engineering.md` Section 11.2 proposed defaults | Navigation, minimum password length, recommended articles, charts also await confirmation | Relevant phases |

**Change control:** For any departure from signed SRA behavior, document the question, team decision, affected requirement IDs, SRA revision/approval if required, code change, and revised test. A proposed workaround is not an approved specification.

## 8. Per-module completion sign-off

| Module | Owner | Built | Tests passed | Integrated | Evidence / blocking issue |
| --- | --- | :---: | :---: | :---: | --- |
| Registration and Login | Prabin Uprety | [ ] | [ ] | [ ] | |
| Vital Signs | Sabik Ghimire | [ ] | [ ] | [ ] | |
| Medication | Mark Raj | [ ] | [ ] | [ ] | |
| Diet | Isankumar Ghetiya | [ ] | [ ] | [ ] | |
| Notes | Isankumar Ghetiya | [ ] | [ ] | [ ] | |
| Search | Isankumar Ghetiya | [ ] | [ ] | [ ] | |
| Monitoring System | Sabik Ghimire | [ ] | [ ] | [ ] | |
| Communication | Mark Raj | [ ] | [ ] | [ ] | |
| Data Maintenance | Prabin Uprety | [ ] | [ ] | [ ] | |
| Shared project integration | Shared | [ ] | [ ] | [ ] | |

**Next document dependencies:** `design.md` should name the shared dose-event transition and corrected appointment source; `testplan.md` should contain distinct MED-005 and MON-003 test cases targeting the same handler and SRCH-003 cases sourced from REG-001/DM-003; `user-manual.md` should only explain the behaviors actually implemented and verified.


## 10. Immediate GitHub Foundation Plan (November 10, 2026)

**Repository inspected:** `Prabin321/PHMS` (`main` is a Kotlin/Compose starter; `feature/registration-login` adds `RegistrationScreen.kt`). This is a point-in-time inspection, not a guarantee of the local clone's state. **Do not mark the app foundation complete until the branch is built and tested.**

**Suggested PR sequence (approval needed for shared ownership):**

- [ ] Confirm team branch convention and get instructor/GTA clearance for Kotlin versus Java in the signed SRA.
- [ ] Synchronize local `main` using `git status`, `git fetch origin`, `git switch main`, `git pull --ff-only origin main`; do not discard local edits.
- [ ] Create `feature/database-session` from updated `main` (avoid an unprefixed `database-session` branch unless the team prefers it).
- [ ] Add `docs/requirements.md`, `docs/techstack.md`, `docs/engineering.md`, `docs/phases.md` in this feature branch. Include a brief root README so the team can find the docs. Do not add FPS reference files to the PHMS repository.
- [ ] Implement reviewed Kotlin Room/UserDAO/UserRepository and SessionManager contracts; add password hashing and isolated multi-user tests.
- [ ] Review the PR with Prabin before merging; integrate the foundation into his registration/login work.
- [ ] Start `feature/vital-signs` from the merged integration branch, then `feature/monitoring` with Mark's reminder/dose status interfaces.

**Current known blockers:** Kotlin/Java SRA deviation; auth session API handshake; confirmed field names and DAO interfaces; Android automatic-backup privacy configuration; team approval of proposed Sabik infrastructure lead.
