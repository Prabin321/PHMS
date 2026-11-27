# Increment 2 emulator demonstration checklist

A reproducible, roughly 15-minute walkthrough of the integrated Vital Signs, Monitoring, Medication and Communication behavior. **All data below is fictional test data.** Room v10/v11 are provisional.

## Setup

1. **Emulator:** Android 13 or later (tested on the Pixel_7 AVD, API 37). Use a fresh install with no real accounts.
2. **Install:** `sh gradlew :app:installDebug`.
3. **Notifications:** allow PHMS notifications when asked (Alerts screen → "Turn on notifications"), or run `adb shell pm grant com.phms.app android.permission.POST_NOTIFICATIONS`.
4. **Sample accounts** (register through the app):

   | Login ID | First / last name | E-mail | Phone | Password |
   | --- | --- | --- | --- | --- |
   | `DemoAlice01` | Demo / Alice | `demo.alice@example.test` | 202-555-0101 | `Health1!` |
   | `DemoBob0001` | Demo / Bob | `demo.bob@example.test` | 202-555-0102 | `Health2@` |

5. **Fictional doctor:** for Demo Alice, add `Dr. Demo Fictional`, `dr.demo@example.test`, 202-555-0199 (Doctors).

## Steps and expected results

| # | Do this (as Demo Alice unless noted) | Expect |
| --- | --- | --- |
| 1 | Vital Signs → Record → Heart rate `140` bpm, now → Submit | "Reading outside your limits" dialog; the reading is listed |
| 2 | Dashboard → **Alerts** card ("Vital and medication alerts") | "A Heart rate reading was outside your limits." (no value, unit or limit shown) |
| 3 | Leave the app (Home) and wait about a minute | A **PHMS** notification: "You have a new PHMS alert. Sign in to view it." No health details. Timing is best effort. |
| 4 | Tap the notification | PHMS opens normally (Alice's dashboard if still signed in, otherwise sign-in). Never another account's data. |
| 5 | Alerts → Mark as seen, then Dismiss | The alert leaves the list; "Show dismissed" shows it again. Its notification is cleared. |
| 5a | (Contact from step 12a added first.) Alerts → "Emergency contact messages" → "Text message to Demo Contact (fictional)" → **Open messaging app**; then back, and **Open email app** | Each tap opens the device's own Messages or Gmail app with the recipient and a generic PHMS message filled in. **Do not press Send** (fictional recipient). Back in PHMS the row says "Opened your messaging app with the prepared message. PHMS cannot confirm it was sent." and is not offered again. A handoff older than 24 hours shows "Not offered: this alert is more than 24 hours old." |
| 6 | Drawer → Medication → Add medication record → name `Demo Medicine A (fictional)`, dosage `1 tablet`, Once, reminder time 2 minutes ahead → Review and save → Verify record and save | "Schedule saved"; the dose is listed as "Recorded" |
| 7 | Wait until the reminder time (Home screen) | A **PHMS** reminder: "You have a medication reminder. Open PHMS to review it." (no medicine or name) |
| 8 | Medication → Record taken | Status "Taken (self-reported)"; **no** alert is added; no further reminders |
| 9 | Add `Demo Medicine B (fictional)` the same way → Record missed | Status "Missed (self-reported)" |
| 10 | Alerts | One "Missed dose: A scheduled dose was recorded as missed." alert, without the medicine name; a PHMS notification follows (best effort) |
| 10a | Add `Warfarin` (from the medicine types), then add `Aspirin` | The "Interaction check (demonstration only)" dialog: "With Warfarin: listed as LIFE-THREATENING in the demonstration data", the PHMS demo interactions v1 disclosure, and "Verify only acknowledges this PHMS demonstration warning. It is not medical clearance…". **Cancel** saves nothing. **Verify and save** saves it; Alerts gains one "Medication conflict" alert naming the demonstration source (no medicine names), and a generic notification follows (best effort). |
| 11 | Communication | Dr. Demo Fictional listed; the missed-dose and vital alerts listed by generic title; "Nothing is sent automatically, delivery is not confirmed…" |
| 12 | Communication → Email Dr. Demo Fictional → back | The device's e-mail app opens (a hand-off). History shows "Composer opened (not confirmed sent)". **Nothing is sent by PHMS.** |
| 12a | Drawer → Emergency Contacts → Add emergency contact → `Demo Contact (fictional)`, phone 202-555-0198, email `demo.contact@example.test`, check both "This person agreed…" boxes → Save contact | The contact is listed with "Text messages: agreed (confirmed by you)" and "Email: agreed (confirmed by you)". **Nothing is sent or opened.** For the handoff demo (step 5a), do this step **before step 1**. Editing the contact's number or email, or revoking it, marks that contact's not-yet-opened handoffs as not offered. Then Revoke → confirm: "Revoked: no alerts are offered to this contact" |
| 13 | Logout → sign in as Demo Bob → Alerts, Medication, Communication, Emergency Contacts | No alerts, no doses, no doctors, no contacts: none of Alice's data |
| 14 | Logout → sign in as Demo Alice → Settings → Delete Account → password → Delete my account permanently | Signed out; Alice's readings, doses, alerts and notifications are gone |

**Optional:** for reminder repetition, record a dose and ignore it. A reminder follows every 5 minutes, up to 5 accepted reminders, then "Missed (unacknowledged)" with an alert, about 30 minutes in all.

## What this demonstrates

- **VIT-001 / VIT-004:** recording, limit checking, and the alert committed with the reading.
- **MON-004 owner part:** a durable alert, the authenticated Alerts screen, a best-effort generic local notification, and persisted read state.
- **MED-001 / MED-003 / MED-004 / MED-005 owner parts and MON-003 owner part:** dose scheduling, generic reminders, taken versus missed, and exactly one missed-dose alert.
- **Isolation and cleanup:** account isolation across logout and account switch; deletion cleanup.
- **Emergency contacts (Designee Stage 2):** owner-scoped storage, per-channel consent confirmed by the owner (not verified by PHMS), revocation and deletion.
- **Communication:** a manual hand-off to the device's own apps only.

## What this does NOT demonstrate (incomplete SRA requirements)

- **No automatic SMS or e-mail, and no designee delivery** (MON-002, MON-003 and MON-004 designee parts, COMM-001 "Message sent", COMM-005). Opening a composer is not delivery.
- **Designee handoffs are user-initiated, not delivery (Designee Stages 3 and 4):** an eligible Monitoring event (out-of-limit vital, a dose missed after five unanswered reminders, a life-threatening demo conflict) creates SMS and email handoffs for consented emergency contacts. The owner opens each one from Alerts in the device's own app (step 5a); PHMS records only that the composer was opened (HANDED_OFF). **No SMS or email is sent by PHMS, and nothing is confirmed sent, delivered or received.** Doctors are never designees.
- **No clinical interaction checking:** the check (MED-002, MON-001, MON-002) uses four demonstration pairs only. Verify is a provisional acknowledgment, not medical clearance.
- **No prescription-complete state** (MED-004) and no received doctor replies (COMM-002; replies are entered by hand).
- **The reminder omits the user's name**, which MED-003 asks for (a team decision under the privacy rule).

None of these requirements is ticked in `docs/requirements.md`.
