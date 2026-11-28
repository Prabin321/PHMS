# Designee handoff: real composer launch on the emulator

**Test:** `app/src/androidTest/java/com/phms/app/DesigneeHandoffJourneyTest.kt`.
**Emulator:** Pixel_7 AVD, API 37, with Google Messages and Gmail installed. Gmail is not signed in to any account.
**Data:** fictional only: the contact is "Journey Contact", 202-555-0198, `journey.contact@example.test`. The test account is removed at the end.

## Reproduce

```sh
sh gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.phms.app.DesigneeHandoffJourneyTest
```

## Proven automatically by the journey test

1. **Emergency contact:** added through the Emergency Contacts screen, with both "This person agreed…" boxes checked.
2. **Vital Signs:** a heart rate of 140 bpm is saved. The alert has PENDING `DESIGNEE_SMS` and `DESIGNEE_EMAIL` rows.
3. **Alerts:** the screen lists "Text message to Journey Contact" and "Email to Journey Contact".
4. **SMS, the real Google Messages composer:**
   - After tapping "Open messaging app", `dumpsys activity activities` reports `com.google.android.apps.messaging` as the top resumed activity.
   - The composer's own accessibility tree, read through `UiAutomation`, shows the recipient "(202) 555-0198". This is structured UI data, not OCR.
   - Its message field (`compose_message_text`) contains **exactly** the generic PHMS SMS text.
   - The test then empties that field, so no draft is kept. Send is never pressed.
   - The SMS row becomes `COMPLETED / HANDED_OFF`.
5. **Email, the real Gmail app:** after tapping "Open email app", Android starts `com.google.android.gm` (it becomes the top resumed activity), and the email row becomes `COMPLETED / HANDED_OFF`.
6. **The record:** both rows end with exactly one attempt and are not offered again.

## Proven automatically at the intent level

`DesigneeHandoffRoomTest.composerIntentsTargetOneRecipientWithTheGenericText` builds the exact intents `AndroidComposerLauncher` starts:
- **SMS:** `ACTION_SENDTO` with `smsto:` plus one URI-encoded recipient, and `sms_body` set to the generic text.
- **Email:** `ACTION_SENDTO` with `mailto:` plus one recipient, a subject of "PHMS alert", the generic email text, and no CC.

## Not proven automatically: the email prefill inside Gmail

On this emulator Gmail has no signed-in account. It closes its compose screen immediately, so the recipient, subject and body cannot be inspected in Gmail itself.

**`HANDED_OFF` is still truthful.** It means Android started an email app with the prepared message; whether that app shows, sends or discards it is outside PHMS. That is exactly what the status says.

### Manual check, if wanted

Use a **dedicated test-only** Google account, never a personal one, or another email app.

1. Sign that account in to Gmail on the emulator.
2. Run the demo checklist up to step 5a, or this test with a breakpoint after the email tap.
3. Tap "Open email app". **Expected:** Gmail's compose screen, with To = `journey.contact@example.test` (or the fictional demo address), Subject = "PHMS alert", and a body beginning "Hello, My PHMS (Personal Health Monitoring System) app has a new alert for me." with no health details.
4. **Do not press Send.** Discard the draft (menu, then Discard).
5. Remove the test account from the emulator afterwards.

Keep no screenshots containing real accounts or addresses.

## What none of this proves

A handoff proves only that a composer opened with the information filled in. It does **not** prove that a message was sent, delivered or received, and PHMS never claims so.

## Recorded results

On 2026-11-27, at `d404420` plus the uncommitted Stage 4 changes and the Codex corrections: **passed**. The Messages prefill was verified and its draft cleared.
