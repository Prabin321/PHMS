# PHMS Requirements (Team 13)

Personal Health Monitoring System, CSE 3310 Fall 2026.
Source: SRA Increment 2, Version 1.0 (10/29/2026). Requirements are frozen once the SRA is signed (Waterfall).

**How to use this file**
- Every requirement has an ID (e.g. `REG-001`). Use these IDs in code comments, commit messages, and the Test Plan so everything traces back to the SRA.
- Tick the box in the tracker when a requirement is built and tested.
- **Final audit:** See [`docs/acceptance/final-sra-gap-audit-2026-11-28.md`](acceptance/final-sra-gap-audit-2026-11-28.md). The checkboxes below are an older implementation tracker and are **not** a current certification of completion. The live Nov 28 Google Drive test is recorded there and in the acceptance matrix; detailed communication/monitoring requirements remain partial.

---

## Requirement Tracker

| ID | Requirement | Built | Tested | Owner |
|---|---|:-:|:-:|---|
| REG-001 | Register New User | [ ] | [ ] | |
| REG-002 | Login Existing User | [ ] | [ ] | |
| REG-003 | Forgot Password | [ ] | [ ] | |
| REG-004 | Logout | [ ] | [ ] | |
| VIT-001 | Record Vital Sign | [x] | [ ] | Sabik Ghimire |
| VIT-002 | Validate Reading | [x] | [ ] | Sabik Ghimire |
| VIT-003 | Edit Reading | [x] | [ ] | Sabik Ghimire |
| VIT-004 | Check Reading Limits | [ ] | [ ] | Sabik Ghimire |
| MED-001 | Add Medicine | [ ] | [ ] | |
| MED-002 | Check Medicine Safety | [ ] | [ ] | |
| MED-003 | Medicine Reminder | [ ] | [ ] | |
| MED-004 | Mark Medicine Taken | [ ] | [ ] | |
| MED-005 | Missed Medicine | [ ] | [ ] | |
| DIET-001 | Food Tracker | [ ] | [ ] | |
| DIET-002 | Daily Calorie Warning | [ ] | [ ] | |
| DIET-003 | Calorie Tracker | [ ] | [ ] | |
| DIET-004 | Weight Tracker | [ ] | [ ] | |
| NOTE-001 | General Note | [ ] | [ ] | |
| NOTE-002 | Recipe | [ ] | [ ] | |
| NOTE-003 | Diet Description | [ ] | [ ] | |
| NOTE-004 | Health Article | [ ] | [ ] | |
| SRCH-001 | Search Stored Records | [ ] | [ ] | |
| SRCH-002 | No Results | [ ] | [ ] | |
| SRCH-003 | Last and Next Doctor Appointment | [ ] | [ ] | |
| SRCH-004 | Medication History | [ ] | [ ] | |
| MON-001 | Check Medication Time | [ ] | [ ] | Sabik Ghimire |
| MON-002 | Life-Threatening Conflict Alert | [ ] | [ ] | Sabik Ghimire |
| MON-003 | Medicine Not Consumed | [ ] | [ ] | Sabik Ghimire |
| MON-004 | Check Vital Limits | [ ] | [ ] | Sabik Ghimire |
| COMM-001 | Send Message to Doctor | [ ] | [ ] | |
| COMM-002 | Receive Reply from Doctor | [ ] | [ ] | |
| COMM-003 | Send Text Message | [ ] | [ ] | |
| COMM-004 | Make Call | [ ] | [ ] | |
| COMM-005 | Send Alerts | [ ] | [ ] | |
| DM-001 | Add Doctor | [ ] | [ ] | |
| DM-002 | Add Medicine Type | [ ] | [ ] | |
| DM-003 | Edit Record | [ ] | [ ] | |
| DM-004 | Backup Data | [ ] | [ ] | |
| DM-005 | Restore Data | [ ] | [ ] | |
| DM-006 | Export Data | [ ] | [ ] | |
| DM-007 | Delete Account | [ ] | [ ] | |

**Vital Signs status (2026-11-26, `feature/vital-signs-ui`, not yet merged; revised after independent review).**
- **VIT-001 to VIT-003:** Built is ticked because they are implemented, including unit entry and correction limited to the one documented unit per type (see `engineering.md`, "Unit policy"), and their automated JVM, Room and Compose tests pass on the emulator.
- **VIT-004:** not ticked. Limit checking, default and customizable limits, and the out-of-limit user notice are implemented and tested, but its post-condition "triggers a Monitoring alert (MON-004)" only reaches a handoff interface until Monitoring exists.
- **Tested** stays unticked for all four until the team's formal Test Plan is executed.

**Monitoring status (`feature/monitoring`, Phase 1).** MON-001 to MON-004 are **not built**, and no alert delivery is operational. Only pure Kotlin domain groundwork exists, tested on the JVM: id-based event identity, deduplication and retry rules, generic notification text, a persistence contract that no code implements yet, and an interaction-matching abstraction with no data. Phase 2A (`feature/monitoring-phase2`) adds pure MON-004 alert-state, delivery-state, presentation and recording logic, plus a standalone Alerts list component, none of it wired into the app. Persistence, background work, notifications, and Medication (stable medication ids from Mark) and Communication integration are planned. Phase 2B (`feature/monitoring-room-v10`, **proposed, unmerged Room v10**) records MON-004 alerts durably in the reading's transaction and shows them on an Alerts screen; designee delivery and device notifications are still missing, so MON-004 stays unticked. Its delivery queue (ownership derived from the parent alert, quarantine of malformed rows, lease checks) has no worker yet, and an install-over upgrade from the real v9 app is recorded in `docs/verification/v9-to-v10-upgrade/`; version 10 remains provisional. Phase 2C (`feature/monitoring-notifications`) adds best-effort owner-local device notifications through WorkManager: generic text only, offered only for alerts detected within the last 24 hours, with the Android 13+ permission requested from the Alerts screen and no timing or visibility guarantee. Designee delivery through Communication is still missing, so MON-004 stays unticked; MON-001 to MON-003 are not built. See `engineering.md`, "Monitoring Phase 1", "Monitoring Phase 2A", "Monitoring Phase 2B" and "Monitoring Phase 2C". See `engineering.md`, "Vital Signs module, VIT-001 to VIT-004".

**Integration status (`integration/monitoring-medication`, Monitoring + Mark's Medication and Communication, proposed Room v11).** None of MED-001 to MED-005, MON-001 to MON-004 or COMM-001 to COMM-005 is ticked.
- **Medication:** doses can be recorded, reminded (up to 5 reminders accepted by Android, persisted, re-armed from the database) and marked taken or missed. A dose whose reminders could not be delivered becomes "overdue", not missed (MED-005 requires a reminder that "was sent and not answered"). A missed dose records a MON-003 alert atomically with its status, shown in Alerts and notified to the owner on a best-effort basis. Interaction checking uses demonstration data only (see the drug-interactions note below). Designees are never notified (MON-002, MON-003, MON-004).
- **Drug interactions (`feature/drug-interactions-stage2`):** a demonstration-only interaction check ("PHMS demo interactions v1", the four example pairs of `engineering.md` §3.2, not a medical reference) now runs when a medicine is scheduled and at each dose time. Listed pairs need a provisional Verify, which acknowledges a demo warning and is not medical clearance. Life-threatening demo pairs are recorded as Monitoring alerts and notified to the owner on a best-effort basis. MED-002, MON-001 and MON-002 remain **unticked**: the Verify policy and data source await team approval, and designees are never notified.
- **Transcription note:** the 10/29/2026 SRA document words MON-002 as "notifies the individual **or** designees"; this file's MON-002 section says "user and designees". The team must confirm which wording governs.
- **Communication:** only opens the device's e-mail, SMS or phone app; nothing is sent automatically or confirmed, so the "sent" and "delivered" post-conditions of COMM-001 and COMM-005 are not met. Doctors are not designated emergency contacts, and no opt-in exists.
- **Designee delivery, Stage 1 (`feature/designee-delivery`):** planning and handoff logic only, with no contact storage and no caller. Contacts get per-channel consent, revocation, an owner check and no backfill, and a user-initiated handoff opens the device's SMS or e-mail app (SRA device-app constraint), recorded as "handed off", never sent or delivered. COMM-005 and the designee parts of MON-002 to MON-004 stay **unticked**. See `engineering.md`, "Designee Delivery Stage 1".
- **Designee delivery, Stage 2:** emergency contacts can now be added, edited, revoked and deleted (Emergency Contacts screen; Room v11 `care_records`, no schema change). No alert is delivered or handed off to them yet, so COMM-003 (emergency contacts), COMM-005 and the designee parts of MON-002 to MON-004 stay **unticked**. See `engineering.md`, "Designee Delivery Stage 2".
- **Designee delivery, Stage 3:** vital out-of-limit, unanswered-reminder missed-dose and life-threatening demo conflict alerts now also create PENDING designee rows in the Monitoring outbox for consented contacts. Nothing is opened, sent or delivered yet, so COMM-005 and MON-002 to MON-004 stay **unticked**. See `engineering.md`, "Designee Delivery Stage 3".
- **Designee delivery, Stage 4:** the Alerts screen lists those handoffs and, on the owner's tap, opens the device's own messaging or email app with the recipient and a generic message filled in (the SRA's emulator demonstration), recorded only as "handed off". PHMS never sends anything and cannot confirm delivery, so COMM-005 and the designee parts of MON-002 to MON-004 stay **unticked**. See `engineering.md`, "Designee Delivery Stage 4".
- See `engineering.md`, "Integration: Monitoring with Medication and Communication".

---

## System Objectives (technical ground rules)

1. Android app built in **Android Studio with Java**, runs on the **standard Android emulator**.
   - **Implementation deviation tracked (November 10, 2026):** The team has chosen Kotlin + Jetpack Compose and the existing GitHub app is Kotlin/Compose. This does **not** change the signed SRA requirement; instructor/GTA approval and formal revision/exception are needed. See `techstack.md` and `engineering.md`.
2. **SQLite** stores data on the device.
3. **Android notifications** for medicine reminders, missed-medicine alerts, and Monitoring alerts.
4. The device's **e-mail, SMS, and phone apps** are used for communication.
5. A **cloud storage service** (e.g. Google Drive) stores **encrypted backups**.
6. **Passwords and security answers stored securely**; no health data shown without a successful login.

**Platform:** Android 8.0 (API 26) or higher. Version control on GitHub. UML in StarUML.

---

## 1. Registration and Login
UML: Figure 5.2.2 (State transition diagram)

### REG-001: Register New User
- **Description:** New users must register before accessing the app.
- **Fields:**
  - First name, Last name
  - E-mail address
  - Phone number
  - User ID: at least 8 characters, alphanumeric only, no wild (special) characters
  - Password: must include letters, at least one number, at least one capital letter, and one wild (special) character
  - Security question and answer (used for Forgot Password)
  - Personal info (from Business Objective 1): gender, age, weight, height, doctor's name, doctor visit dates, annual checkup date
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** App is loaded. Duplicate registration is not allowed.
- **Post-conditions:** Saved data is kept permanently. On success, return to Login screen with "Registration successful".
- **Other:** If registration fails, show "Operation failed, please try again".

### REG-002: Login Existing User
- **Description:** User enters User ID or e-mail and password, presses Submit. System validates. If valid, show the dashboard.
- **Buttons:** Submit, Forgot ID or Password, Cancel, Exit screen
- **Pre-conditions:** User is already registered.
- **Post-conditions:** Log the date and time of login. Reset login attempt count to 0. Only the logged-in user's data is shown.
- **Other:** Maximum of **3 tries** (count < 3 returns to Login). After the third failed try, the operation fails and the user is told to use Forgot Password.

### REG-003: Forgot Password
- **Description:** Ask for User ID, e-mail, and the security question answer. If verified, user enters a new password, which is validated and saved.
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** User is registered. E-mail and security question are validated.
- **Post-conditions:** On success, login count resets to 0 and user returns to Login. On failure, show "Operation failed, please try again".
- **Other:** Lock the system after 3 tries. Consider adding more than one security question.

### REG-004: Logout
- **Description:** User can log out at any time from the dashboard.
- **Buttons:** Logout, Cancel
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Session ends and Login screen shows. No health data visible until login. Another registered user can log in on the same device.
- **Other:** **Auto logout after 10 minutes of inactivity.**

---

## 2. Vital Signs
UML: Figure 5.2.3 (Activity diagram)

### VIT-001: Record Vital Sign
- **Description:** User selects a vital-sign type, then enters the reading, unit, and date/time.
- **Types:** Blood pressure, Glucose level, Cholesterol, Heart rate
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Reading is saved to the user's record and displayed.
- **Other:** If saving fails, show a save error.

### VIT-002: Validate Reading
- **Description:** Before saving, validate input. If empty, not a number, or outside possible values, show an input error and let the user re-enter.
- **Pre-conditions:** User pressed Submit on a reading.
- **Post-conditions:** Only valid readings are saved.

### VIT-003: Edit Reading
- **Description:** User selects a saved reading and corrects its value, unit, or date/time.
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** Reading already exists.
- **Post-conditions:** Edited reading is validated (VIT-002) and saved.

### VIT-004: Check Reading Limits
- **Description:** System checks each saved reading against safe limits for its type. Out-of-limit readings go to the Monitoring System.
- **Pre-conditions:** A reading has been saved.
- **Post-conditions:** Out-of-limit reading triggers a Monitoring alert (MON-004).
- **Other:** **User can change the default limits.**

---

## 3. Medication
UML: Figure 5.2.4 (State transition diagram)

### MED-001: Add Medicine
- **Fields:** Medicine name, Dosage, Frequency, Intake time, Start date, End date
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Medicine is added to the list and its safety is checked (MED-002) before scheduling.
- **Other:** When a prescription ends, the user can add the next prescription.

### MED-002: Check Medicine Safety
- **Description:** Before scheduling, check for conflicts with the user's other medicines. Safe = scheduled. Not safe = alert the user, who must **Verify** (clear the issue) before it can be scheduled.
- **Buttons:** Verify, Cancel
- **Pre-conditions:** A medicine was added (MED-001).
- **Post-conditions:** Safe or verified medicine moves to Scheduled. Unverified medicine is not scheduled.
- **Other:** Life-threatening conflicts are also sent to the Monitoring System.

### MED-003: Medicine Reminder
- **Description:** At intake time, alert the user. If no response, repeat the alert.
- **Pre-conditions:** Medicine is scheduled.
- **Post-conditions:** Alert count goes up each time an alert is sent, up to 5.
- **Other:**
  - Repeat while alert count < 5, stop after 5 alerts.
  - Reminders fire **even if the user is logged out or another user is logged in**.
  - Notification shows the **user's name but NOT the medicine name or dose** (privacy).

### MED-004: Mark Medicine Taken
- **Description:** User confirms they took the medicine. System records date and time.
- **Buttons:** Taken, Cancel
- **Pre-conditions:** A reminder was sent (MED-003).
- **Post-conditions:** Dose recorded as taken. When the last dose of the prescription is taken, the medicine is complete.
- **Other:** Medicine history is available to Search (SRCH-004).

### MED-005: Missed Medicine
- **Description:** If the user doesn't respond to the reminder, mark the dose as missed and alert the user they missed it.
- **Pre-conditions:** Reminder was sent and not answered.
- **Post-conditions:** Missed dose is recorded; medicine returns to Scheduled for the next dose. Monitoring System is told about the missed dose.

---

## 4. Diet
UML: Figure 5.2.5 (Activity diagram)

### DIET-001: Food Tracker
- **Description:** Shows foods eaten today and the current diet. User can keep adding entries; system shows total food summary.
- **Fields:** Food name, Calorie count, Diet type
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Food added to daily list. Total summary displayed.

### DIET-002: Daily Calorie Warning
- **Description:** If a new entry would exceed the daily calorie count, warn the user and ask whether to still add it.
- **Buttons:** Yes (add food), No (discard entry)
- **Pre-conditions:** A food entry is being added (DIET-001).
- **Post-conditions:** Food added only if user picks Yes.

### DIET-003: Calorie Tracker
- **Description:** Shows current calories and diet plan. User can manually update calories. Shows calories burned and the daily summary.
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Updated calories saved. Daily summary displayed.

### DIET-004: Weight Tracker
- **Description:** Shows previous weights. User enters a new weight and date. Shows weight loss/gain summary.
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** User is logged in.
- **Post-conditions:** New weight saved to weight history.

---

## 5. Notes
UML: Figure 5.2.6 (Class diagram)

### NOTE-001: General Note
- **Description:** Create, change, show, and delete a note. User can raise/lower priority and change type.
- **Fields (user):** Title, Message, Type, Priority
- **Fields (system):** Date written, Author, Note number
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Saved changes are kept permanently.
- **Other:** **Deleting a note requires confirmation.**

### NOTE-002: Recipe
- **Description:** Save, delete, and rate recipes; mark as favorite.
- **Fields:** Recipe name, Ingredients, Steps, Calories, Cook time, Rating
- **Buttons:** Submit, Cancel, Exit screen
- **Post-conditions:** Recipe saved and linked to its note.

### NOTE-003: Diet Description
- **Description:** Save, change, and delete diet descriptions; update diet goal; add foods to avoid.
- **Fields:** Diet name, Type of diet, Description, Goal, Calories, Foods to avoid
- **Buttons:** Submit, Cancel, Exit screen
- **Post-conditions:** Diet description saved and linked to its note.

### NOTE-004: Health Article
- **Description:** Add, delete, and search health articles; see recommended articles.
- **Fields:** Article name, Author, Description, Sources, Date written
- **Buttons:** Submit, Cancel, Exit screen
- **Post-conditions:** Article saved and linked to its note.

---

## 6. Search
UML: Figure 5.2.7 (Sequence diagram)

### SRCH-001: Search Stored Records
- **Description:** User enters a keyword and a category (vital signs, medication, diet, notes, appointments) and presses Search. Matching records are shown.
- **Buttons:** Search, Cancel, Exit screen
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Matching records displayed.
- **Other:** **Only the logged-in user's records are searched.**

### SRCH-002: No Results
- **Description:** If nothing matches, show "No results found" and let the user search again.
- **Pre-conditions:** A search was run (SRCH-001).

### SRCH-003: Last and Next Doctor Appointment
- **Description:** User can look up their last and next doctor appointment dates.
- **Pre-conditions:** User is logged in. Doctor visit dates were entered.
- **Post-conditions:** Appointment date and doctor are displayed.

### SRCH-004: Medication History
- **Description:** User can search medicine taken in the past, showing each medicine and when it was taken.
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Medication history displayed.

---

## 7. Monitoring System
UML: Figure 5.2.8 (Activity diagram)

### MON-001: Check Medication Time
- **Description:** At a set interval, check whether it's time for medication. If not, wait until the next scheduled time.
- **Pre-conditions:** User has at least one scheduled medicine.
- **Post-conditions:** When it's time, check for conflicts (MON-002).
- **Other:** **Runs in the background for every registered user on the device, even when the app is closed or the user is logged out.**

### MON-002: Life-Threatening Conflict Alert
- **Description:** Check the medicine for conflicts with the user's other medicines. If life-threatening, send an immediate alert to the user and designees.
- **Pre-conditions:** It's time for a medicine (MON-001).
- **Post-conditions:** Alert sent through Communication (COMM-005).

### MON-003: Medicine Not Consumed
- **Description:** Check whether the medicine was consumed. Yes = record it. No = remind the user. Still no = notify designees.
- **Pre-conditions:** No life-threatening conflict found (MON-002).
- **Post-conditions:** Consumption recorded, or designees notified through Communication.

### MON-004: Check Vital Limits
- **Description:** Check vital readings against safe limits; alert when outside.
- **Pre-conditions:** A vital reading was saved (VIT-004).
- **Post-conditions:** Alert shown to the user and sent to designees through Communication.

---

## 8. Communication
UML: Figure 5.2.9 (Sequence diagram)

### COMM-001: Send Message to Doctor
- **Description:** User opens Messages, sees contact list, selects a recipient, writes subject and body, presses Send. System validates the recipient, saves the message, and e-mails it.
- **Buttons:** Send, Cancel, Exit screen
- **Pre-conditions:** User is logged in. Only saved doctors and emergency contacts can receive messages.
- **Post-conditions:** Message status is SENT and user sees "Message sent". Invalid recipient shows "Invalid contact, please retry".

### COMM-002: Receive Reply from Doctor
- **Description:** When the doctor replies, save the reply and notify the user ("New reply from doctor"). Opening it marks it as read.
- **Pre-conditions:** A message was sent (COMM-001).
- **Post-conditions:** Reply saved and marked read when opened.

### COMM-003: Send Text Message
- **Description:** User can text a doctor or emergency contact.
- **Buttons:** Send, Cancel
- **Pre-conditions:** Contact has a phone number.

### COMM-004: Make Call
- **Description:** User selects a contact and presses Call; the phone dialer opens.
- **Pre-conditions:** Contact has a phone number.

### COMM-005: Send Alerts
- **Description:** Monitoring alerts (missed medicine, life-threatening conflicts, out-of-limit vitals) are sent to designees by e-mail and text.
- **Pre-conditions:** Monitoring System raised an alert.
- **Post-conditions:** Alert delivered to designees.

---

## 9. Data Maintenance
UML: Figure 5.2.10 (Activity diagram)

### DM-001: Add Doctor
- **Description:** Add a new doctor with no programming.
- **Fields:** Doctor name, Phone, E-mail
- **Buttons:** Submit, Cancel, Exit screen
- **Post-conditions:** Doctor saved and usable by Communication.

### DM-002: Add Medicine Type
- **Description:** Add a new medicine type with no programming.
- **Fields:** Medicine name
- **Buttons:** Submit, Cancel, Exit screen
- **Post-conditions:** Medicine type is available when adding a medicine (MED-001).

### DM-003: Edit Record
- **Description:** Edit stored records (doctor info, medicine types, contacts).
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** Record already exists.
- **Post-conditions:** Saved changes are kept permanently.

### DM-004: Backup Data
- **Description:** Gather all of the logged-in user's records, create an **encrypted** backup file, upload it to cloud storage, update last backup date.
- **Pre-conditions:** User is logged in. Device is online.
- **Post-conditions:** Success message, or error with Retry / Cancel.
- **Other:** Backups are encrypted before they leave the device.

### DM-005: Restore Data
- **Description:** Load the list of backups, user picks one and confirms, system replaces records with the backup.
- **Buttons:** Submit, Cancel, Exit screen
- **Pre-conditions:** At least one backup exists.
- **Post-conditions:** Success or error message shown.

### DM-006: Export Data
- **Description:** User picks PDF or CSV; system generates the file for download or sharing.
- **Pre-conditions:** User is logged in.
- **Post-conditions:** Success or error message shown.

### DM-007: Delete Account
- **Description:** Show a deletion warning; user re-enters password to confirm. If correct, delete all their records and log out.
- **Pre-conditions:** User is logged in.
- **Post-conditions:** All of that user's records permanently deleted. **Other users on the device are not affected.**
- **Other:** Cannot be undone. Wrong password = ask again.

---

## Assumptions
- All users are over 18.
- Ignore legal issues unless sold for profit.
- Device runs Android 8.0+ and has phone, SMS, and e-mail apps.
- Users enter their own data accurately; PHMS records and monitors but does not diagnose.
- Designees and emergency contacts agreed to receive alerts.
- **Multiple users can share one device; each sees only their own data.**

## Constraints
- Team is new to Android development.
- Very aggressive schedule.
- Must run on the instructor/GTA's standard emulator.
- Waterfall: requirements frozen once SRA is signed.
- Emulator can't make real calls or send real texts, so these are shown by **opening the right app with the info filled in**.

## Out of Scope
- Post-project maintenance
- GPS (Honors only)
- Medical diagnosis or treatment advice
- Hospital, pharmacy, insurance, or wearable connections
- iOS or web versions

---

## Key Dates

| Milestone | Due |
|---|---|
| Registration and Login | 11/6 |
| Vital Signs, Notes | 11/10 |
| Medication, Diet | 11/12 |
| Search, Communication | 11/16 |
| Monitoring System, Data Maintenance | 11/18 |
| **Test Plan + Peer Review** | **11/24** |
| **Final demo, binder, user manual** | **12/1** |

---

## Things to watch (not in the SRA, notes for the team)
- **SRCH-003** pre-condition says doctor visit dates come from "Registration and Login 004", but REG-004 is Logout. Visit dates are actually collected in REG-001 (personal info).
- **COMM-002 (Receive Reply)** is the hardest one: the app can open the e-mail app to send, but it can't read replies from an inbox. Plan a simpler version early (e.g. user logs the reply in the app).
- **DM-004 (Cloud backup)**: connecting directly to Google Drive is a lot of work. The easier route is to encrypt the file, then let Android's file picker save it, where Drive can be chosen as the location.
- **MED-005 and MON-003** overlap (both handle missed doses). Build them as one feature and point both test cases at it.
