# Increment 2 acceptance matrix: Vital Signs, Monitoring, Medication, Communication

Living implementation/acceptance notes; initial material came from `feature/integration-acceptance` over `0372c14`. Updated with owner-observed Nov 28 live Drive verification. This document does **not** certify formal acceptance of all SRA requirements. The requirement text is quoted from the signed SRA (`docs/requirements.md`).

**Status legend:**
- **Implemented, accepted:** the SRA behavior exists and an end-to-end or service-path test exercises it. It is still **not ticked** in `requirements.md`; ticking is a team decision after a formal test plan review.
- **Partial:** some of the SRA behavior exists; the missing part is named.
- **Not implemented:** the behavior does not exist.

The two app-level journeys added on this branch are:
- `acceptance/VitalSignsMonitoringAcceptanceTest` ("Vital journey");
- `acceptance/MedicationMonitoringAcceptanceTest` ("Medication journey").

Both run in one `MainActivity` session, with real screens, the app's single login session and the real Room database.

## Vital Signs

| Req | SRA requires | Implemented | Tests | Status |
| --- | --- | --- | --- | --- |
| VIT-001 | Pick a type; enter reading, unit, date and time; saved and displayed | Vital Signs screen and service | `VitalSignsScreenTest`, `VitalSignsServiceTest`, `VitalSignsNavigationTest`, Vital journey step 1 | Implemented, accepted |
| VIT-002 | Invalid input rejected with an error | `VitalValidator` | `VitalValidatorTest`, `VitalSignsScreenTest` | Implemented, accepted |
| VIT-003 | Edit a reading; revalidated and saved | Edit flow, with conflict detection | `VitalSignsServiceTest`, `VitalSignsScreenTest` | Implemented, accepted |
| VIT-004 | Check limits; out-of-limit triggers a MON-004 alert | Limit checker; the alert is recorded in the reading's transaction | `VitalLimitCheckerTest`, `MonitoringPersistenceTest`, Vital journey step 2 | Implemented, accepted |

## Search

| Req | SRA requires | Implemented | Tests | Status |
| --- | --- | --- | --- | --- |
| SRCH-001 | Search the signed-in user's records by keyword and category | Vital Signs, Diet, Notes, taken Medication and stored Appointments | `VitalSignsSearchTest`, `VitalSignsSearchNavigationTest`, `VitalSignsSearchSessionTest`, `ImportedFeatureTest`, `AppointmentBackupTest` | Formal acceptance pending |
| SRCH-002 | Show “No results found” after a search with no matches and keep the search form open | A nonmatching Vital Signs keyword clears the previous result and leaves the category and keyword controls visible | `VitalSignsSearchNavigationTest` | Vital Signs UI path covered; formal acceptance pending |

## Backup and restore

| Req | SRA requires | Implemented | Tests | Status |
| --- | --- | --- | --- | --- |
| DM-004 | Encrypt and upload health records and record the last backup date | V4 captures supported owner records including Appointments and Monitoring history. Contact details and operational deliveries are excluded. AES-GCM envelope and Drive private app-data transport are used | `AppointmentBackupTest`, `ExpandedBackupStoreTest`, `EncryptedBackupCodecTest`; **manual emulator test, 2026-11-28**: Google OAuth, verified encrypted upload and read-back (1:13:36 PM), remote backup listing | **Verified for one live backup on same installation. Partial against literal “all records” wording:** contact and operational delivery records intentionally excluded; full formal manual suite and multi-account cases pending |
| DM-005 | Restore the selected backup after confirmation | V2 plus both historical v3 layouts and v4, with owner-scoped atomic restore, preserved live consent, paused schedules and historical alerts without delivery work | `MaintenanceBackupStoreTest`, `ExpandedBackupStoreTest`, `AppointmentBackupTest`, `RestoredMedicationScreenTest`; **manual emulator test, 2026-11-28**: download and restore on Pixel 7. Cancel preserved the temporary post-backup note. Confirm removed that note and preserved the original note | **Verified for one live same-installation restore. Partial for portability / other backup versions:** original Android Keystore key required; format-specific negative tests and formal acceptance pending |

## Monitoring

| Req | SRA requires | Implemented | Tests | Status |
| --- | --- | --- | --- | --- |
| MON-001 | Background check of medication time; then check conflicts (MON-002) | Dose-time alarms for every account, even when logged out; a **durable** demonstration-data conflict check per dose (pending, failed with retry, or checked), recovered at start, after boot and by the periodic worker | `MedicationMonitoringTest`, `MedicationInteractionIntegrationTest`, `DoseTimeCheckTest`, device evidence `docs/verification/dose-check-recovery/` | **Partial:** demo data only; policy pending |
| MON-002 | Life-threatening conflict: an immediate alert, notifying the individual or designees (SRA wording) | Life-threatening **demo** pairs at dose time become durable Monitoring alerts with an owner notification (best effort); since Designee Stage 3 each life-threatening demo conflict (at scheduling and at dose time) also creates PENDING designee handoff rows for consented emergency contacts; moderate conflicts create none. the owner can hand them off from Alerts (Stage 4); **PHMS never sends** | `MedicationInteractionIntegrationTest`, `ConflictAlertMapperTest`, `MedicationInteractionScreenTest` | **Partial:** demo data only; no designees |
| MON-003 | Consumed: record it. Not consumed: remind. Still not consumed: notify designees | Taken/missed recorded; up to 5 reminders; a missed dose records a Monitoring alert and an owner notification; since Designee Stage 3 a miss after five unanswered reminders also creates PENDING designee handoff rows; self-reported misses and overdue doses create none. the owner can hand them to the device's messaging or email app from Alerts (Stage 4); **PHMS never sends** | `MedicationMonitoringTest`, `MedicationCommunicationScreenTest`, Medication journey steps 7 to 11 | **Partial:** designees only through a user-initiated handoff |
| MON-004 | Alert shown to the user and sent to designees through Communication | Durable alert, Alerts screen, best-effort owner notification; an out-of-limit reading also creates designee handoff rows for consented contacts, atomically with the reading (Stage 3), which the owner can open in the device's messaging or email app from Alerts (Stage 4). **PHMS never sends; delivery is not confirmed** | `MonitoringPersistenceTest`, `MonitoringDeliveryQueueTest`, `OwnerNotificationProcessorTest`, `OwnerNotifierAndroidTest`, `AlertsScreenTest`, `AlertsNavigationTest`, Vital journey steps 2 to 5 | **Partial:** designees only through a user-initiated handoff |

## Medication (Mark's module, integrated)

| Req | SRA requires | Implemented | Tests | Status |
| --- | --- | --- | --- | --- |
| MED-001 | Add a medicine; safety checked (MED-002) before scheduling | A dose with dosage, frequency and date range; demonstration interaction check before scheduling | Medication journey step 6, `MedicationCommunicationScreenTest`, `MedicationInteractionScreenTest` | **Partial:** demo data only |
| MED-002 | Check conflicts; unsafe medicine needs Verify before scheduling | Demonstration check before saving. Listed pairs need a provisional Verify (acknowledging a demo warning, not clearance); Cancel saves nothing; revalidated in the save transaction; life-threatening pairs sent to Monitoring | `MedicationInteractionIntegrationTest`, `MedicationInteractionScreenTest`, Stage 1 engine tests | **Partial:** demo data only; Verify policy pending |
| MED-003 | Remind at intake time; repeat up to 5; the notification shows the user's name but not the medicine | Up to 5 reminders accepted by Android, persisted, re-armed from the database; **generic text without the user's name** (team decision: privacy rule versus SRA) | `MedicationMonitoringTest`, device evidence `docs/verification/medication-reminder-recovery/`, Medication journey step 7 | **Partial:** name omitted pending a team decision |
| MED-004 | Mark taken with date and time; prescription complete when the last dose is taken | Taken with time; **no prescription-complete state** (no medication-series id) | Medication journey step 8, `MedicationMonitoringTest` | **Partial:** no completion |
| MED-005 | Not answered: missed, user alerted, back to Scheduled, Monitoring told | After 5 accepted unanswered reminders: missed, Monitoring alert, successor dose; undelivered reminders: overdue, not missed | `MedicationMonitoringTest`, Medication journey steps 9 to 11 | Implemented for the owner; the overdue policy is a team decision |

## Communication (Mark's module, integrated)

| Req | SRA requires | Implemented | Tests | Status |
| --- | --- | --- | --- | --- |
| COMM-001 | Send a message: validated, saved, e-mailed; status SENT, "Message sent" | Opens the device e-mail app (hand-off); recorded as "Composer opened (not confirmed sent)" | `MedicationMonitoringTest.composerHistoryIsAHandOffAndSessionBound`, `MedicationCommunicationScreenTest` | **Partial:** nothing is sent or confirmed |
| COMM-002 | Receive a doctor’s reply, notify, and mark read | Manual reply entry and a labeled simulation save an unread reply. The simulation posts a generic Android notification when enabled. Opening either reply persists Read. | `MedicationCommunicationScreenTest` | **Partial:** simulated arrival only. No real inbound channel is connected. |
| COMM-003 | Text a doctor or emergency contact | Opens the SMS app for doctors. Emergency contacts can now be saved (Designee Stage 2) but have no text action yet | — (an intent hand-off; not automated) | **Partial** |
| COMM-004 | Call opens the dialer | `ACTION_DIAL` for doctors | — (an intent hand-off; not automated) | Implemented (doctors only) |
| COMM-005 | Monitoring alerts delivered to designees by e-mail and text | Designee Stages 1 to 4: consented emergency contacts (Emergency Contacts screen, Room v11 `care_records`) get PENDING SMS and email handoff rows with each eligible alert; the Alerts screen lists them and, **on the owner's tap**, opens the device's own messaging or email app with the recipient and a generic PHMS message filled in (the SRA's emulator constraint: "opening the correct app with the information filled in"). That is recorded as HANDED_OFF only; PHMS never sends, and "sent", "delivered" or "received" cannot be observed or claimed. Handoffs expire after 24 hours | `DesigneePlanningTest`, `DesigneeHandoffProcessorTest`, `DesigneeHandoffPresentationTest`, `DesigneeMessageTextTest`, `DesigneeValidationTest` (JVM), `DesigneeHandoffRoomTest`, `DesigneeStorageTest`, `DesigneeProducersTest`, `DesigneeInvalidationTest`, `DesigneeHandoffScreenTest`, `EmergencyContactsScreenTest`, **`DesigneeHandoffJourneyTest` (real Messages and Gmail)** | **Partial:** user-initiated handoff to the device apps; automatic sending and the "delivered" post-condition are not met |

## Cross-cutting acceptance contracts

| Contract | Tests |
| --- | --- |
| Reading, alert and delivery saved atomically; failure rolls everything back | `MonitoringPersistenceTest`, Vital journey step 2 |
| Missed-dose status, alert, delivery and successor atomic; duplicates change nothing | `MedicationMonitoringTest`, Medication journey steps 9 and 11 |
| Alerts shown only to their owner; logout and account switch expose nothing | `AlertsScreenTest`, `MedicationCommunicationScreenTest`, `NotificationTapSessionTest`, both journeys (step 12) |
| Account deletion from Settings removes readings, doses, alerts and deliveries | Both journeys (step 13), `MonitoringDeliveryQueueTest`, `MedicationMonitoringTest` |
| Existing data survives the v10 → v11 migration | `PhmsDatabaseMigrationTest`, authentic install-over upgrade `docs/verification/v10-to-v11-upgrade/` |
| Notifications generic and best effort; permission handling | `OwnerNotifierAndroidTest`, `AlertNotificationCardTest`, `docs/verification/phase2c-workmanager/` |
| Designee deliveries only for consented, owner-scoped contacts; handoff re-checked; never "sent" (Designee Stage 1, logic only) | `DesigneePlanningTest`, `DesigneeHandoffProcessorTest`, `DesigneeHandoffRoomTest` |
| Emergency contacts owner-scoped and session-bound; revocation, edits and deletion honored by pending handoffs; malformed rows never used; other `care_records` kinds unaffected (Designee Stage 2) | `DesigneeStorageTest`, `EmergencyContactsScreenTest`, `EmergencyContactsNavigationTest` |
| Every alert producer plans designee rows from the alert's owner, inside the alert's transaction; failures roll everything back; duplicates add nothing (Designee Stage 3) | `DesigneeProducersTest` |
| A contact change durably invalidates that contact's pending designee rows on the affected channels (same-timestamp, clock-rollback and in-flight safe); a handoff is serialized with contact edits (Designee Stage 3) | `DesigneeInvalidationTest`, `DesigneeHandoffProcessorTest` |
| Handoffs only on the owner's tap, from the foreground Alerts screen; current login and consent re-checked; one launch per delivery; HANDED_OFF only after the composer opened; 24-hour expiry (Designee Stage 4) | `DesigneeHandoffScreenTest`, `DesigneeHandoffJourneyTest`, `DesigneeHandoffPresentationTest` |

**Not added, to avoid duplication:** a new migration test, because the v10 → v11 migration is already covered by `PhmsDatabaseMigrationTest` and the recorded authentic upgrade.
