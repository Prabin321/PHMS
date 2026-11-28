# PHMS final SRA gap audit — November 28, 2026

**Source of truth:** signed SRA Increment 2 v1.0 (2026-10-29), `docs/requirements.md`, and integration branch `feature/registration-login`.
**Purpose:** explicitly distinguish functionality, partial SRA fulfillment, testing, and instructor/client decisions. **Not** a claim of 100% compliance or a replacement for the signed SRA.

## Verified manual evidence supplied by the team (2026-11-28)

- On Pixel 7 API 37, PHMS built and launched with existing account records intact after PR #14.
- Appointments: date and time save; search shows date/time; date-status labels (Past visit / Today / Upcoming) checked after PR #15.
- Google OAuth with a dedicated test Google account; encrypted Drive private-appdata backup uploaded and verified (Backup 1 at 2026-11-28 02:15:11 emulator-local time).
- Listing found one encrypted backup. Confirmed restore displayed `Backup restored successfully. Current PHMS records were replaced.`
- Post-restore check: temporary note added after snapshot disappeared; prior notes/appointment remained.
- This proves **one same-installation, same-emulator Drive round trip**. It does not prove cross-installation recovery, every legacy backup format, automatic medication delivery, or every test-plan case.

## Current requirement assessment

Legend: **Covered** = current architecture and evidence support relevant behavior; **Partial** = specific signed-SRA obligation unresolved; **Review** = needs formal manual acceptance, or implementation detail not verified from latest integration. This is not a signed acceptance ledger.

| SRA IDs | Assessment | Remaining action / exact difference |
| --- | --- | --- |
| REG-001–004 | Review | Verify mandatory profile fields (gender, age, height, weight, doctor visits, annual checkup), lockout, password recovery and 10-minute idle logout against original SRA; tests must record results. REG-002 says Forgot ID **or** Password; Forgot Username is disabled and the SRA lacks a detailed retrieval procedure. Agree an authenticated recovery flow with client before implementing. |
| VIT-001–004 | Covered with formal acceptance pending | Validate reading entry/edit/limits/alerts on the final build; record results in the 89-case manual plan. Safe-limit values must remain labelled demonstration settings, not clinical advice. |
| MED-001–002 | **Partial** | Interaction checks use fixed demonstration pairs, not a validated medication-safety knowledge base. `Verify` is acknowledgement, not resolution of a clinical conflict. Need client-approved verification semantics and reliable data policy, without presenting the app as medical decision support. |
| MED-003 | **Partial** | The original SRA expects a reminder including user's name (not medicine name/dose); the current design uses generic notifications for privacy. Resolve this directly with client; verify precise scheduled timing and logged-out behavior. |
| MED-004 | **Partial** | Record taken history is implemented; final-dose prescription-complete state needs verification / implementation (per previous acceptance matrix). |
| MED-005 | Covered with formal acceptance pending | Check five-reminder policy, missed transition, successor dose and monitoring integration. Distinguish Android delivery acceptance from confirmed human receipt. |
| DIET-001–004 | Review | Food entry, calorie warning and weight tracking have app implementation; record all final manual test outcomes and check the exact Yes/No over-goal flow. |
| NOTE-001–004 | Review | General notes, recipes, diet and saved articles exist. Check edit/delete, priority and recommended article flows against each requirement. |
| SRCH-001–004 | Review | Appointment/date-time search, general search, medication history and no-results need final test case results; appointment pathways were manually observed. |
| MON-001–004 | **Partial** | Alert persistence, user notification and consent-based contact handoff exist; automatic **confirmed** external delivery to designees is not implemented. Medication-conflict severity is based on demo interaction data. |
| COMM-001 | **Partial** | App opens an email composer. This does not prove the email was sent or delivered; do not report status SENT or “Message sent” solely because the composer opened. |
| COMM-002 | **Partial** | Doctor replies can be manually recorded, but the app does not automatically receive or notify on actual doctor replies. Signed SRA expects actual inbound reply workflow. Requires additional architecture/provider access or a formally approved scope change. |
| COMM-003–004 | Review / partial | Device SMS and dialer handoffs match the emulator constraint for showing the relevant app with filled-in details; check doctor **and emergency contact** cases and record manual test results. |
| COMM-005 | **Partial** | Consented handoffs open email/SMS apps on user action; there is no automatic verified external message delivery. SRA explicitly says alerts sent/delivered to designees. Requires client approval of handoff as acceptance substitute or a different authorized architecture. |
| DM-001–003 | Review | Doctors, medicine type and edit flows exist; test doctor/contact/medicine-type edits against plan. |
| DM-004 | Verified happy path; **partial in scope** | One encrypted cloud upload and read-back verified. SRA says *all user health records*; v4 deliberately excludes Emergency Contact directory and operational delivery rows to prevent historical consent rollback. Agree exclusions and test error/retry cases. |
| DM-005 | Verified happy path; **partial in scope** | One real cloud restore verified including removal of a post-backup temporary note and restoration of original records. Same-installation key is required. Test wrong-account, corrupted backup, and older formats; disclose inability to restore after losing installation key. |
| DM-006–007 | Review | PDF/CSV export previews tested in earlier emulator round. Confirm password-protected deletion, owner isolation and final test cases. |

## Unresolved SRA / engineering decisions

1. **No silent requirements rewrite:** Signed SRA remains the contract. Instructors/client must authorize deviations or modifications through documented review.
2. **External communication:** SRA §4.8 describes sent email and received doctor replies; Android emulator constraint allows *demonstration* by opening device apps. It does not establish a production sent/delivered state. Explicitly obtain the instructor/client acceptance rule.
3. **Automatic designee notification:** Decide whether a consented owner-initiated SMS/email handoff is acceptable for the course demonstration; do not fabricate delivery.
4. **Medical safety:** Fixed demo drug pairs and default vital limits are demonstrations; clinical correctness cannot be asserted. Clarify what is expected for MED-002/MON-002.
5. **Medication reminder name vs. privacy:** Obtain a decision on exact notification text and test logged-out reminders.
6. **Account recovery:** REG-002 lists Forgot ID or Password, but REG-003 specifies only Forgot Password. Recovery identity-proofing must be approved before enabling username disclosure.
7. **Cloud backup semantics:** Current privacy design excludes contacts and delivery work and uses an installation-bound key. Decide whether this meets DM-004 “all health records” and document portability restrictions.
8. **User manual / acceptance matrix:** update to the observed 2026-11-28 Drive test, but keep outstanding requirement statuses partial until formally checked.

## Final acceptance procedure

- On the **exact merged revision**, run `./gradlew :app:assembleDebug :app:testDebugUnitTest` and the relevant connected Android instrumented tests.
- Preserve the tester's existing PHMS data. Use a **disposable PHMS account** for destructive delete/restore test cases.
- Record per-case ID, build/commit, device, steps, expected/actual outcomes, PASS/FAIL/BLOCKED, and evidence links for all 89 manual cases.
- Gather decisions from the team/instructor/client for the seven items above.
- Only then mark a requirement accepted; **test-plan counts and automated test totals are not equivalent**.

## Presentation wording

“PHMS implements all nine main functional areas. We verified a live encrypted Google Drive backup and restore on the Pixel 7 emulator. Some detailed requirements, especially automatic external messaging, inbound doctor replies, and clinical interaction verification, remain partial or require an agreed demonstration interpretation.”
