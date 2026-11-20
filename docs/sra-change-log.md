# PHMS SRA change log and UML compatibility audit

Initial audit date **2026-11-18** (America/Chicago). Code reviewed on `feature/registration-login` at `9d0214a`. Follow-up entries record subsequent changes.

The requirements baseline is the supplied **Increment 2 SRA v1.0**. The fixed design baseline is the supplied **Increment 1 UML v1.0**. Page numbers below are printed pages. The SRA figures and PHMS test plan are supporting references. The SRA and UML PDFs are unchanged. Historic dates are the first supporting commit dates for the listed behavior, in the project time zone. Identifiers beginning with CR refer to this log. Approval refers to the recorded project request or engineering decision. It does not establish a revised SRA or stakeholder sign-off. Suggested wording is for review. Where a conflict exists, the wording below describes the UML-preserving alternative.

## Prospective review rule

### CR-AUD-001 · 2026-11-18 · Fixed UML review gate

- **Baseline.** SRA v1.0 §4 and its supporting §5.2 figures. Increment 1 UML §§2–3 remains the fixed design constraint. Neither document specifies a change-log process.
- **Request and reason.** Record each new request as soon as it is made and check the affected diagrams before implementation so later SRA edits do not force a UML revision. Keep approved compatible enhancements and leave existing work in place pending a decision on conflicts.
- **Classification, approval and status.** Ambiguity resolution for project governance. User directed. The process and initial audit are documented. No app changes were made.
- **UML impact.** None. This sets a review process without changing behavior. For future requests, inspect the relevant diagrams as rendered and check states, transitions, activities, interactions, classes, and relationships. Proceed with presentation-only changes that preserve them. Hold any conflicting or uncertain change and propose a compatible alternative. Request the relevant attachment if it is unavailable or unreadable.
- **Affected tests.** Record the affected test IDs and distinguish executed, compiled-only, and pending checks in each checkpoint report. Preserve the original test plan and record recommended expectation updates here.
- **Suggested SRA wording.** “Maintain traceability for proposed changes to SRA v1.0. Assess each against the fixed Increment 1 UML before implementation, and record approval, impact, and verification at each checkpoint.”

## Registration and Login

### CR-AUTH-001 · 2026-11-17 · Animated Welcome and authentication entry

- **Baseline.** SRA §4.1/001–002 starts from an already loaded application. New users register before access and existing users authenticate to reach the dashboard.
- **Request and reason.** Add a welcoming branded entry with Login and Create Account actions, a mascot, reduced-motion-aware animation, and a consistent theme.
- **Classification, approval and status.** UI improvement for styling and animation. The separate initial route is a possible navigation deviation. User requested. Implemented in `a3fe2fa`. Audit finding retained for review.
- **UML impact.** Unresolved at the entry boundary. Increment 1 §3.2, p. 6 (PDF p. 7), starts in **Login**, with the activity “Display login and registration options.” Welcome presents those options, so it could be part of that activity at the diagram’s level. The app puts Submit and Forgot Password on a separate route reached by another action, and Back returns to Welcome. If that route split represents distinct workflow states, it changes the modeled entry. Colors, layout, and motion within the Login state have no impact.
- **Affected tests.** Registration and Login TC1 and TC8 entry steps. `RegistrationSuccessNavigationTest`, `LogoutNavigationTest`, and `RecoveryNavigationTest` currently begin from Welcome.
- **Suggested SRA wording and smallest adjustment.** “Display the login form and the option to register on the initial authentication screen. The screen may use the welcome branding and optional motion.” Put the welcome theme on Login and retain the existing Login → Register choice.

### CR-REG-001 · 2026-11-17 · Duplicate rules and protected local credentials

- **Baseline.** SRA §4.1/001 prohibits duplicate registration, requires permanent saves, and defines User ID and password rules. §2.2 Objectives 2 and 6 specify on-device SQLite and secure password and security-answer storage. §4.1/002 accepts User ID or email.
- **Request and reason.** Independently enforce case-insensitive uniqueness for User ID and email, keep their display capitalization, and use shared Room storage with salted credential hashes to support durable authentication.
- **Classification, approval and status.** Ambiguity resolution for duplicate matching and an implementation decision for secure storage. User approved the normalization and uniqueness policy. Implemented in `80e53cb` with subsequent login integration.
- **UML impact.** None at the workflow level. Increment 1 §3.2 already has Register success and failure and a credential validation gate. These checks refine the existing operation. For class coverage limits, see CR-MODEL-001. Supporting SRA Fig. 5.2.1, p. 24, distinguishes `User.userId` from login identity. The database key and user-entered identifier serve those distinct roles.
- **Affected tests.** Registration and Login TC2–TC5, TC7, TC8 and TC18. `RegistrationValidationTest`, `UserRepositoryTest`, `PasswordHasherTest`, and `LoginServiceTest`. TC18’s separate stakeholder acceptance criteria for secure storage remain pending.
- **Suggested SRA wording.** “Normalize the User ID and email independently for lookup by trimming surrounding whitespace and applying locale-neutral lowercase. Reject a duplicate normalized ID or email. Preserve entered capitalization for display and preserve passwords exactly as entered when hashing. Store independently salted password and security-answer verifiers.”

### CR-REG-002 · 2026-11-18 · Dedicated registration success screen

- **Baseline.** SRA §4.1/001 says, on success, the user returns to Login with “Registration successful.”
- **Request and reason.** Show a distinct confirmation screen after a committed account save. Provide a clear Login action and discard the completed form and sensitive inputs.
- **Classification, approval and status.** Deviation from the direct destination in the baseline. User requested and implemented it in `d835e81`. Superseded by CR-REG-003.
- **UML impact.** Revision required for that standalone route. Increment 1 §3.2, p. 6 (PDF p. 7), has **Register → Login** labeled “Registration successful.” An intermediate screen that waits for a Login tap or Back adds a user-triggered transition. The checkmark, accessible confirmation, and removal of the form fit within the direct transition.
- **Affected tests.** Registration and Login TC1 and TC7. The prior `RegistrationSuccessNavigationTest` expected the intermediate screen and its Login action. See CR-REG-003 for the new expectation.
- **Suggested SRA wording and smallest adjustment.** “After a successful save, open Login immediately and display ‘Registration successful’ with a confirmation indicator. Clear the completed form and require a separate sign-in.” Present the confirmation in Login itself.

### CR-REG-003 · 2026-11-18 · Restore the direct registration-success transition

- **Baseline.** SRA §4.1/001 returns the user to Login on a successful save with “Registration successful.”
- **Request and reason.** Remove the separate confirmation route and show the checkmark and confirmation on Login to preserve the fixed Register → Login transition. Discard the completed form and its sensitive values.
- **Classification, approval and status.** UI improvement and removal of the deviation in CR-REG-002. User directed and implemented. The success banner is shown only following a successful save, survives activity recreation while on Login, and is dismissed when leaving Login. Sign-in still requires separate credentials.
- **UML impact.** None. Increment 1 §3.2, p. 6 (PDF p. 7), has a single **Register → Login** transition on success. The app discards the form immediately, then displays the confirmation as part of Login.
- **Affected tests.** Registration and Login TC1 and TC7. Updated `RegistrationSuccessNavigationTest` checks Login after saving and after recreation, access without a session, and Back behavior. Device execution is pending.
- **Suggested SRA wording.** “After saving a new account, return immediately to Login with ‘Registration successful’ and a confirmation indicator. Clear the registration form. The user signs in separately.”

### CR-AUTH-002 · 2026-11-17 · Form presentation and failure feedback

- **Baseline.** SRA §4.1/001 and /003 prescribe “Operation failed, please try again” for operation failures. §4.1/002 specifies the retry limit and recovery recommendation and leaves credential-rejection wording open. The listed form actions and required inputs are unchanged.
- **Request and reason.** Improve form spacing, scrolling, keyboard access, password visibility, required markers and inline errors. Use consistent feedback for wrong passwords and unknown identifiers. Keep technical failure, missing input, and recovery guidance distinct.
- **Classification, approval and status.** UI improvement. User requested. Implemented in `41faf57` and `5fa616e`, with form polish in earlier checkpoints.
- **UML impact.** None for layout and wording within an existing state or transition. Increment 1 §3.2, p. 6 (PDF p. 7), still maps credential rejection to retry or **Failed**. The copy “Incorrect username or password” applies to those checks without disclosing which matched. The third failure shows an operation-failed message with recovery guidance, which differs in wording from the diagram’s “Operation failed Please try again” activity. If that activity is treated as literal copy, retain the generic sentence on the final failure and display the recovery recommendation alongside it. Operation-boundary treatment of repeated submissions is assessed separately in CR-AUTH-003.
- **Affected tests.** Registration and Login TC2–TC7, TC9, TC12 and TC13. `RequiredFieldsTest`, `RegistrationRestorationTest` and `LoginServiceTest`. Update presentation expectations for credential rejection while retaining SRA failure text for registration and recovery.
- **Suggested SRA wording.** “Indicate required fields accessibly and show field-specific validation. Use ‘Incorrect username or password’ for both an unknown identifier and incorrect password. Keep the recovery recommendation on the final failed attempt and generic feedback for technical errors.”

### CR-LOGIN-001 · 2026-11-17 · Three-attempt operation and explicit restart

- **Baseline.** SRA §4.1/002 allows a maximum of three tries, recommends Forgot Password after the third failed try, and requires the login count to reset on success. It leaves counter scope, persistence, and new-operation entry unspecified.
- **Request and reason.** Share a persisted count across a registered account’s ID and email aliases. Count unknown identifiers in memory. End the three-try operation and provide an explicit action that clears the ended operation’s counter and password input so recovery is not the only way to sign in again.
- **Classification, approval and status.** Ambiguity resolution with an added navigation transition. User approved the counter and explicit restart policy. Initially implemented in `698c725`. CR-LOGIN-003 replaces the in-form restart while preserving the approved counter policy. The cutoff follows SRA prose.
- **UML impact.** Revision required to model a restart edge from the same ended workflow. Increment 1 §3.2, p. 6 (PDF p. 7), shows initial **Login** with `count = 0`, the under-limit return to Login, and **Failed → final** without a restart edge. Credential success fits the existing check. Retaining a completed count across app restarts works as bookkeeping for the ended operation. Starting a new invocation should enter through the existing zero-count initialization. Separately, the diagram tests `count < 3` or `count >= 3` on arrows that also increment `count`. Reading those guards as pre-increment permits a fourth try. The implementation follows the explicit three-try SRA wording.
- **Affected tests.** Registration and Login TC8–TC10. `LoginServiceTest` and `LoginPersistenceTest` cover aliases, the cutoff, restart, and clearing the counter. Add an acceptance check distinguishing a fresh operation from a fourth attempt in the ended operation.
- **Suggested SRA wording and smallest adjustment.** “End the current login operation on its third failed credential check and recommend Forgot Password. To try again, the user starts a new login operation from the existing Login entry with a fresh attempt budget.” End the failed flow before offering the normal Login entry. If restart stays one tap, treat that tap as entry into a new invocation outside the ended workflow and confirm that interpretation with the team before changing code.

### CR-LOGIN-003 · 2026-11-18 · Enter a fresh Login operation after failure

- **Baseline.** SRA §4.1/002 ends the operation on the third failure and recommends Forgot Password. It specifies a successful-login reset and leaves fresh-operation entry and counter persistence undefined.
- **Request and reason.** Keep explicit restart available as entry into a fresh invocation. Remove the ended operation’s credential form and password state when the third failure is reached.
- **Classification, approval and status.** User-directed ambiguity resolution. Implemented. The first two failures permit retries. After the third, the end screen shows failure and recovery guidance without a Submit action. “Start new login attempt” resets the ended count for the same identifier and opens a fresh form with an empty password. A failed reset leaves the operation ended. Restart never authenticates.
- **UML impact.** None under the approved operation boundary. Increment 1 §3.2, p. 6 (PDF p. 7), ends credential submission at **Failed → final**. The entry action exists outside the ended operation and invokes the initial **Login** state with a zero counter. The account count remains shared across ID and email and persisted across app restarts. Before validating credentials the app checks for an already-ended operation. Unknown-identifier counts remain in process memory. The implementation follows the SRA’s three-try limit despite the diagram’s guard/increment ambiguity recorded in CR-LOGIN-001.
- **Affected tests.** Registration and Login TC8–TC10. `LoginServiceTest` covers retry, rejection, alias handling and restart. `LoginPersistenceTest` covers reopening Room and the persisted count. New `LoginRetryNavigationTest` checks the terminal state, entry into a fresh Login form, password reentry, and separate authentication. Device execution is pending.
- **Suggested SRA wording.** “On the third failed credential check, end the login operation and recommend Forgot Password. The user may explicitly start a fresh Login operation. Reset the ended operation’s counter for the same identifier and require a new password submission. Persist the registered account’s count across restarts and apply it to both User ID and email.”

### CR-LOGIN-002 · 2026-11-17 · Forgot username availability and recovery links

- **Baseline.** SRA §4.1/002 lists “Forgot ID or Password.” §4.1/003 specifies password reset only.
- **Request and reason.** Place recovery links together, make password recovery easy to find, and show that “Forgot username?” is unavailable until a User ID recovery workflow is approved.
- **Classification, approval and status.** UI improvement and recorded scope deviation for unavailable ID recovery. User requested. Implemented in `5fa616e`. ID recovery remains pending.
- **UML impact.** None in the supplied design. Increment 1 §3.2, p. 6 (PDF p. 7), has a Forgot Password transition and no ID recovery state. “Username” refers to the existing User ID and creates no new account field.
- **Affected tests.** Registration and Login TC8 and TC11. `RecoveryNavigationTest` covers entry to Forgot Password. Emulator verification of link placement, wrapping, and disabled state is pending.
- **Suggested SRA wording.** “Provide a Forgot Password action. The User ID recovery control is unavailable until a separate workflow is approved.”

### CR-REC-001 · 2026-11-18 · Combined recovery identity form

- **Baseline.** SRA §4.1/003 requires User ID, registered email, and the answer to the security question established during registration. Verified identity permits entry and saving of a replacement password. Success resets the login count and opens Login.
- **Request and reason.** Collect the identity inputs on one page and let the user select the registered question from the shared list. Check that selection against the saved question, keep the old password on failure, and supplement the required failure message with a mismatch explanation.
- **Classification, approval and status.** UI improvement and ambiguity resolution for question selection. User requested. Implemented in `41faf57` and `b2506b5`.
- **UML impact.** None for the combined form. Increment 1 §3.2, p. 6 (PDF p. 7), uses **Forgot Password → Reset a Password** on verified identity, then **Reset a Password → Login** on success. Field grouping and comparing the selected question refine verification. Password entry remains gated. See CR-REC-002 and CR-AUTH-003 for lock and repeat-submission effects.
- **Affected tests.** Registration and Login TC11–TC13 and TC15. `RecoveryServiceTest`, `RecoveryPersistenceTest`, and `RecoveryNavigationTest`. Update TC11–TC12 to select the saved question and check that the mismatch explanation supplements the original message.
- **Suggested SRA wording.** “Collect the User ID, registered email, selected security question, and answer together. Show replacement-password fields only once the values match the account. If identity verification or saving fails, keep the current password and show ‘Operation failed, please try again’. Add a generic mismatch explanation for an identity mismatch.”

### CR-REC-002 · 2026-11-17 · Recovery-only lock and expiry

- **Baseline.** SRA §4.1/003 says “Lock system after 3 tries” and leaves scope, duration, restart persistence and release undefined. It requires a successful password reset to reset the login count.
- **Request and reason.** Lock recovery for 15 minutes after three completed identity mismatches, keep login subject to its own rules, and preserve registered-account locks across restarts. Track unknown IDs in process memory and avoid counting incomplete forms, Cancel, Exit, replacement validation, or storage failures.
- **Classification, approval and status.** Ambiguity resolution. User approved these decisions explicitly. Implemented in `41faf57`, with one count per mismatched submission verified after `b2506b5`. Audit finding retained for review.
- **UML impact.** Unresolved at the operation boundary. Increment 1 §3.2, p. 6 (PDF p. 7), draws failed identity verification to **Failed → final** and specifies no recovery lock or timed transition. A persisted eligibility check before a fresh Forgot Password invocation could preserve the graph. A locked or retrying state inside one invocation would require revision. See CR-AUTH-003 for how the current same-screen retries affect that reading.
- **Affected tests.** Registration and Login TC12, TC14 and TC15. `RecoveryServiceTest` and `RecoveryPersistenceTest` cover the third failure, reopen, exact expiry, and counter clearing. Use the approved policy for TC14 only after recording the acceptance decision.
- **Suggested SRA wording and UML-preserving alternative.** “After three failed verification operations, prevent new password-recovery verification for that registered account for 15 minutes. Persist the expiry across restarts. At expiry allow a fresh verification with a fresh budget. Apply the same budget in process memory to unknown IDs. Clear login and recovery counters on a successful reset.” Use the timer as an eligibility guard on a fresh invocation rather than adding a new recovery state or waiting transition.

### CR-AUTH-003 · 2026-11-18 · Failure ends the submission or the whole flow

- **Baseline.** SRA §4.1/001 and /003 require generic operation-failure feedback. §4.1/002 expressly allows Login retries within the limit. §4.1/001 and /003 do not define the screen destination after a failed save or recovery verification.
- **Request and reason.** Keep registration entries and recovery progress available after failed submissions without reporting success or modifying a saved password. Show the required failure feedback.
- **Classification, approval and status.** Ambiguity resolution for retry presentation. User-directed current behavior is implemented. The audit has not approved a UML interpretation for the failure boundary.
- **UML impact.** Unresolved. Increment 1 §3.2, p. 6 (PDF p. 7), sends registration failure, verification failure, and password-save failure to **Failed → final**. The app retains the form and permits another submission subject to applicable guards. A layout that retains draft values outside the ended operation can be compatible. Retrying within the same modeled invocation would need an outgoing transition.
- **Affected tests.** Registration and Login TC7, TC12–TC15. `UserRepositoryTest`, `RecoveryServiceTest`, and `RecoveryPersistenceTest`. A device check should distinguish failing a submission from restarting it.
- **Suggested SRA wording and smallest adjustment.** “End the unsuccessful operation and display the required failure. A later submission starts a fresh invocation through the existing entry, with applicable attempt limits enforced.” Preserve input as a transient draft at that entry if the team confirms this operation boundary.

### CR-SESSION-001 · 2026-11-18 · Logout confirmation and idle expiry

- **Baseline.** SRA §4.1/004 requires Logout and Cancel, return to Login, separation between users, and automatic logout after 10 minutes of inactivity.
- **Request and reason.** Confirm logout, clear protected navigation, and measure foreground and background inactivity without treating animations or background jobs as user activity.
- **Classification, approval and status.** Ambiguity resolution for inactivity measurement and UI improvement for confirmation. User requested. Implemented in `878b199`.
- **UML impact.** None in the supplied authentication operation. Increment 1 §3.2, p. 6 (PDF p. 7), grants **System Access** and reaches a final node. It does not detail the later Dashboard session. Normal logout ends that session as the SRA requires. §3.10’s delete-account branch uses logout after deletion and is unaffected. Supporting SRA Fig. 5.2.1, p. 24, already lists `RegistrationLogin.logout()`.
- **Affected tests.** Registration and Login TC16–TC18. `SessionManagerTest` and `LogoutNavigationTest`. The emulator still needs Cancel, Back, the timeout boundary, background expiry, and multi-account navigation checks.
- **Suggested SRA wording.** “Measure inactivity from the last user interaction using elapsed time, including time in the background. At 10 minutes, end the session and require Login before showing protected content. Offer Cancel when the user requests logout.”

## Data Maintenance and shared phone handling

### CR-DM-001 · 2026-11-18 · Doctor contact validation

- **Baseline.** SRA §4.9/001, p. 21, collects doctor name, phone, and email. It requires a logged-in user, offers Submit, Cancel and Exit, and expects the saved doctor to be available to Communication. It does not specify a minimum contact combination or address syntax.
- **Request and reason.** Require a name plus one valid contact method under the engineering contract. Allow email alone or phone alone, reject malformed supplied values, and show shared missing-contact guidance separately from field errors.
- **Classification, approval and status.** Added requirement for validation and UI improvement for error and optional labels. The engineering contract documents the minimum contact rule. User requested format validation and conditional optional labels. Implemented in `382de55`, `200035b`, and `3ad5c2a`. Communication integration is still pending.
- **UML impact.** None in the supplied diagrams. Increment 1 §3.10, p. 14 (PDF p. 15), models backup, restore, export, and delete account. It leaves Add Doctor form validation unspecified. §3.9, p. 13 (PDF p. 14), retains recipient validation before delivery to a saved doctor. A phone-only doctor cannot enter the email-delivery path until there is a suitable address.
- **Affected tests.** Data Maintenance TC1 and the Add Doctor portion of TC4. `DoctorRepositoryTest`, `DoctorContactValidationTest`, and `DoctorPersistenceTest`. TC1’s Communication handoff remains pending.
- **Suggested SRA wording.** “Require a doctor name and at least one valid contact method. Check each supplied phone number or email. Permit a blank contact field when the other contact is valid. Display a field error for malformed input and a shared instruction when both contacts are blank.”

### CR-DM-002 · 2026-11-18 · Add Doctor and Saved Doctors tabs

- **Baseline.** SRA §4.9/001 requires saving a doctor who is available to Communication and provides Submit, Cancel and Exit. It leaves the screen layout and post-save destination unspecified.
- **Request and reason.** Show account-scoped contact cards with an empty state, keep drafts during tab switches, and return to a refreshed Saved Doctors view with a confirmation after save. Cancel and Exit discard the draft.
- **Classification, approval and status.** UI improvement. User requested. Implemented in `9d0214a`.
- **UML impact.** None. Increment 1 §3.10, p. 14 (PDF p. 15), does not contain an Add Doctor branch. Add Doctor and Saved Doctors are views in the existing maintenance interface. Save → list completes the addition and adds no backup, restore, export, deletion, or Communication operation. §3.9, p. 13 (PDF p. 14), still requires saved, user-scoped contacts. Supporting SRA Fig. 5.2.1, p. 24, already describes `DataMaintenance.addDoctor` and its Communication dependency.
- **Affected tests.** Data Maintenance TC1 and the Add Doctor portion of TC4. `DoctorsTabsTest` covers empty state, save-to-list, draft preservation, and discard. `DoctorPersistenceTest` covers Room reopening and account isolation. The user reported that the Doctors emulator checks passed. Automated device execution and the Communication handoff remain pending.
- **Suggested SRA wording.** “Present Add Doctor and Saved Doctors within Data Maintenance. Preserve unsent input during tab changes and discard it on Cancel or Exit. After a successful save, clear the draft and show the updated owner-scoped list and confirmation.”

### CR-MEDTYPE-001 · 2026-11-18 · Add Medicine Type and share the catalog interface

- **Baseline.** SRA §4.9/002, p. 21, collects one medicine name from a signed-in user, offers Submit, Cancel and Exit screen, and makes the saved type available when adding a medicine. SRA §4.3/001, p. 11, collects the medicine name as part of the separate scheduling operation. The SRA gives no duplicate-name, capitalization, length or catalog-visibility policy.
- **Request and reason.** Save medicine types permanently through a single catalog used by Data Maintenance and the Medication picker. Preserve account isolation and discard unfinished entries on Cancel or Exit. Prioritize required implementation and integration by November 29 for the December 3 deadline.
- **Classification, approval and status.** The form and permanent save implement SRA §4.9/002. Account-private additions and duplicate matching are implementation decisions. The user directed completion and required account isolation. The signed-in form uses one Room catalog with shared starter names (CR-MEDTYPE-002) and private additions. This refines the engineering contract’s earlier device-wide policy. A display name retains its capitalization. Duplicate matching trims surrounding whitespace and uses a lowercase `Locale.ROOT` key within the shared starter names and current account’s additions. Different accounts can save the same private name. Cancel and Exit discard unfinished names. The Add Medicine picker is pending.
- **UML impact.** Unresolved for class structure. The new entry is on the signed-in Dashboard after the authentication operation in Increment 1 §3.2. Increment 1 §3.4, p. 8 (PDF p. 9), has **Add Medicine** collect medicine details. Reading the catalog inside that activity preserves its transitions and leaves scheduling and safety checks within Medication. Increment 1 §3.10, p. 14 (PDF p. 15), models backup, restore, export, and delete account. Catalog maintenance sits outside that operation flow. Supporting SRA Fig. 5.2.1, p. 24, shows `DataMaintenance.addMedicineType(name: String)` and the dependency on `Medication`. The original Increment 1 system class diagram is still needed to compare attributes and relationships.
- **Affected tests.** Data Maintenance TC2 requires the saved name to appear in Add Medicine and TC4 verifies Cancel and Exit discard. `AddMedicineTypeNavigationTest` and `MedicineTypePersistenceTest` compiled and await device execution. Host SQLite checks passed for the version 6→7 migration, preservation of existing records, shared seeding, private visibility, normalized duplicate enforcement, persistence, and owner cascade. TC2 end-to-end execution remains pending because the advertised branches contain no Add Medicine picker.
- **Suggested SRA wording.** “A signed-in user can permanently add a named medicine type in Data Maintenance. Submit makes the type available to that user in Add Medicine. Cancel and Exit discard unfinished input. A user-added name is available only to the account that added it. Treat names with the same trimmed case-insensitive spelling in the user’s visible catalog as duplicates.”

### CR-MEDTYPE-002 · 2026-11-18 · Shared starter names

- **Baseline.** SRA §4.9/002, p. 21, requires collecting and saving a medicine name for Add Medicine. The SRA specifies no starter catalog or seed names.
- **Request and reason.** Confirm and document the prepopulated catalog. Engineering contract §3.2 requires the medicine names referenced by its four `drug_interactions` demo examples to exist in the catalog.
- **Classification, approval and status.** Added feature from the engineering contract. Room implements the same eight names on fresh creation and during the version 6→7 migration. The shared names are Aspirin, Clarithromycin, Ibuprofen, Lisinopril, Nitroglycerin, Sildenafil, Simvastatin, and Warfarin. This checkpoint seeds catalog names only. The user requested that the list stay limited to its existing source.
- **UML impact.** None for the modeled activities. Increment 1 §3.4 lets Add Medicine collect medicine details, with the origin of the name unspecified. The initial catalog contents add no state or transition. The fixed system class comparison remains pending as recorded in CR-MEDTYPE-001.
- **Affected tests.** `MedicineTypePersistenceTest` asserts the exact eight names on fresh creation and after migration. The host SQLite check verified that both paths seed the names and that repeated seeding produces no extra rows. Device execution and the full TC2 picker check are pending.
- **Suggested SRA wording.** “The demo catalog may supply shared starter medicine names across accounts.” The exact demo list can remain in the engineering contract.

### CR-PHONE-001 · 2026-11-18 · International phone selection, validation and display

- **Baseline.** SRA §4.1/001 requires a registration phone number. §4.9/001 lists doctor phone as a contact field. Neither prescribes national lengths, an input widget, or a display or storage format.
- **Request and reason.** Use a searchable country selector and libphonenumber in Registration and Add Doctor, validate supplied numbers for the selected region, show national formatting, and retain the canonical number across edits and saves. Provide an accessible compact selector and clarify mismatched pasted country codes.
- **Classification, approval and status.** UI improvement and added validation requirement. The user approved replacing the engineering contract’s universal 10-digit rule with a selected region and nonblank registration phone in `80e53cb`. The user later requested country-aware validation and formatting, implemented from `d835e81` through `3ad5c2a`. See CR-MODEL-001 for storage.
- **UML impact.** None for presentation and input checks. Increment 1 §3.2, p. 6 (PDF p. 7), treats registration collection and validation as one flow. §§3.9–3.10, pp. 13–14, do not specify how phone entry looks or change the approved recipient sequence. The selector dialog and format feedback remain inside the existing activity.
- **Affected tests.** Registration and Login TC1 and Data Maintenance TC1. `PhoneCountryPickerTest`, `PhoneNumberValidationTest`, `InternationalPhoneFieldTest`, `UserRepositoryTest`, and `DoctorPersistenceTest`. Include US and Nepal formats, invalid nine-digit US input, wrong-region paste, optional doctor phone, and legacy display. Device testing is pending.
- **Suggested SRA wording.** “Validate supplied phone numbers using the selected region’s numbering rules. Display valid numbers in national format while preserving input during editing. Tell the user when a number conflicts with the selected region. Format validation does not establish ownership or reachability.”

### CR-MODEL-001 · 2026-11-18 · Storage metadata and modeled relationships

- **Baseline.** SRA §2.2 Objectives 2 and 6 require local SQLite storage and protected credentials. §§4.1/001–004 and 4.9/001 specify account and doctor behavior. Supporting SRA Fig. 5.2.1, p. 24, models `User`, `RegistrationLogin`, `DataMaintenance`, and `Communication`. It uses a string for the Communication phone and describes the Data Maintenance dependency that adds doctors.
- **Request and reason.** Keep region and dialing code separate from phone text, use an E.164 base number for new saves, retain optional extensions separately, and preserve legacy values and owner scoping. Room entities, credential verifiers, timestamps, and session helpers support the current SRA workflow.
- **Classification, approval and status.** Ambiguity resolution for storage representation, with a migration implementation decision for extensions. User requested canonical storage and legacy preservation. Implemented across `80e53cb`, `698c725`, `41faf57`, `382de55`, `d835e81`, and `200035b`. The fixed class model coverage remains unconfirmed.
- **UML impact.** Unresolved for a full Increment 1 class and relationship comparison. Increment 1 §3.1, p. 5 (PDF p. 6), is a template placeholder. §3.6, p. 10, contains a Notes class diagram outside this change. §3.9, p. 13 (PDF p. 14), shows `getContacts(userId)`, a saved Doctor recipient, and delivery to `doctor.email`, with no phone attribute schema. The available models show no changed type or ownership relationship. The SRA’s system class diagram supports treating nullable phone columns, entity classes, hashing, and clocks as internal details, but does not fill the gap in the fixed Increment 1 class artifact.
- **Affected tests.** Registration and Login TC1, TC8, TC11, TC16 and TC18 and Data Maintenance TC1. `UserRepositoryTest`, `LoginPersistenceTest`, `RecoveryPersistenceTest`, `DoctorPersistenceTest`, and `DoctorRepositoryTest`. Check legacy values, extension storage, owner isolation, security review, and future Communication integration separately.
- **Suggested SRA wording and smallest adjustment if needed.** “Store E.164 base numbers for new accounts and doctors, with region, dialing code, and optional extension as storage metadata. Keep existing records unchanged and expose the contact through its owning user and existing phone value.” If a separate fixed class model is supplied, compare its attributes and multiplicities before further schema changes. Adapt persistence behind the existing contact boundary if necessary.

## Baseline questions and scope boundaries

- **Personal information.** SRA §2.1 Objective 1 also lists gender, age, weight, height, doctor name, doctor visits and checkup dates. The detailed §4.1/001 list omits those items, as does the current form. The test plan flags this as anomaly A3. Keep those fields open for SRA clarification.
- **Communication.** Add Doctor persistence and account isolation are in place. The Communication participant and delivery sequence in Increment 1 §3.9 and the §4.9/001 handoff are still pending integration. Test plan Data Maintenance TC1 is incomplete until that handoff is verified.
- **Remaining Data Maintenance.** The DM-002 catalog and entry form are implemented. The Medication picker handoff and DM-003 through DM-007 remain pending. Review each request against the fixed diagrams before editing. For Backup and Restore, SRA §4.9/004–005 and Increment 1 §3.10 require encryption before upload, verification of the cloud result, and a list of saved backups before restore confirmation. Engineering §5.8 proposes a document picker and a same-installation Keystore key. Confirm the cloud provider and access needed to upload and list backups, and the supported restore scope for the encryption key. Verification cannot infer cloud upload from a local file write. Track these dependencies for the November 29 implementation target.
- **Test-plan references.** “Registration and Login TC” refers to the test plan table titled “Login and Registration.” “Data Maintenance TC” refers to its Data Maintenance table. The original plan remains unchanged.

## Audit verification

Reviewed the rendered Increment 1 §§3.1, 3.2, 3.9 and 3.10 and checked the Notes class diagram scope in §3.6. Cross-checked the SRA requirements and supporting figures, test-plan cases, current Kotlin routes, Room schema and migrations, and branch history.

Gradle verified the debug app and Android test APKs were up to date. All 33 JVM tests ran and passed across nine suites. Android instrumentation, visual and screen-reader checks remain pending because there was no usable device or emulator in this workspace. The Communication handoff and fixed system class-model comparison also remain pending.

The initial audit added only this document. The original artifacts, app implementation, and existing local work were preserved during that audit.

### Authentication follow-up · 2026-11-18

Added CR-REG-003 and CR-LOGIN-003 and marked their earlier implementations superseded. Rechecked the rendered Increment 1 §3.2 against the implementation. The separate registration-success route is gone. The third credential failure ends the operation and disposes of the form. The explicitly requested new operation enters Login only after the counter reset succeeds. No interpretation of the Welcome or recovery boundaries was implemented.

The debug app and Android test APKs built successfully. All 33 JVM tests ran and passed. The direct-success and new-login-operation Android navigation tests compiled and remain pending device execution. The user separately reported passing Doctors emulator checks.

### Add Medicine Type checkpoint · 2026-11-18

Updated CR-MEDTYPE-001 and the engineering contract with the account-private catalog policy and Medication handoff. Added CR-MEDTYPE-002 for the eight shared engineering demo names. Rechecked the fixed Medication and Data Maintenance diagrams and the advertised remote branches. The debug app and Android test APKs built successfully, and all 33 JVM tests passed. Host SQLite checks used the actual migration and catalog SQL. The one Android navigation test and two Room instrumentation tests for Medicine Type compiled and await device execution. Medication integration and class-model verification remain open.


## Implementation follow-up · 2026-11-19 · unverified in Android runtime

### CR-DM-003 · Edit existing doctor and private medicine records

- **Baseline.** SRA §4.9/003, Edit Record. The user selects an existing record, modifies its fields, and can Submit, Cancel or Exit.
- **Implemented behavior.** Added owner-filtered Room update operations to DoctorDao and MedicineTypeDao and an Edit Records screen on the authenticated dashboard. The current branch supports doctor name/contact editing and account-private medicine-type names. Forms prefill saved values; Cancel/Exit discard the draft; a successful update retains the original primary key. Shared starter types are read-only. No deletion function was added to the editor.
- **Classification / reason / approval / status.** Scope implementation and owner-isolation implementation choices. User directed. Code committed; Gradle compilation and device verification pending. Other contact record categories remain blocked because their tables are absent.
- **UML impact / evidence.** No change to the Login state flow, Medication state transitions, or Data Maintenance backup/restore/export/delete branches. A record editor is subordinate to the SRA's Edit Record operation, and no diagram revision is proposed. End-to-end integration with future Medication foreign keys is not yet verified.
- **Affected tests.** Required: owner-only update, unchanged ID, validation, invalid-input rejection, missing/deleted ID, Cancel, Exit, reload persistence, referenced medicine type. Not executed in this environment.
- **Proposed SRA wording.** “Edit Record may update a signed-in user’s saved doctor details or user-owned medicine-type display name without replacing its record ID; Cancel and Exit discard pending input. Shared catalog rows cannot be edited by individual users.”

### CR-DM-006 · Scoped PDF/CSV export

- **Baseline.** SRA §4.9/006, Export Data, requires user-selected PDF or CSV output for saving or sharing, success/failure feedback, and an authenticated account.
- **Implemented behavior.** Added Android CreateDocument export routes, an explicit whitelisted CSV/PDF representation of owner-only account contact fields, doctors, and private medicine types. CSV quotes fields, escapes doubled quotes and uses CRLF records. The PDF uses Android PdfDocument with line wrapping and pagination. No password, verifier, security answer, hash, salt or key field is serialized. The user can share a saved file through the device's Files interface.
- **Classification / reason / approval / status.** Partial SRA implementation; scope and row schema are engineering decisions, not instructor-approved additions. User directed implementation, runtime verification pending. The remaining PHMS modules are not in this branch, so this is **not complete full-app export**.
- **UML impact / evidence.** Compatible with Increment 1 §3.10 Export activity at the workflow level; Android document picker implements the file destination. No new flow transition proposed.
- **Affected tests.** CSV escaping, credential exclusion, owner isolation, empty doctor/type lists, PDF file readability, cancel and write failure, document picker and sharing. Not executed in this environment.
- **Proposed SRA wording.** “Export a user-owned snapshot in PDF or CSV by explicit whitelist. CSV columns are record_type,record_id,field,value. Exported fields reflect deployed modules only; each newly integrated record type must be covered before full-app export is accepted.”

### CR-DM-007 · Password-confirmed local account deletion

- **Baseline.** SRA §4.9/007 requires a destructive-action warning, current-password recheck, removal of the account and all its records, logout, and preservation of all other accounts.
- **Implemented behavior.** Added a password-verification path in LoginViewModel and one Room transaction invoking owner-scoped deletion on users. Existing user-owned login logs, doctors, and private medicine types cascade through foreign keys. Shared starter types and other users are not deleted. The UI warns that deletion cannot be undone and that cloud copies are not removed by this local operation. Session ends on successful deletion.
- **Classification / reason / approval / status.** Partial SRA implementation with an explicit remote-retention limitation. User directed; local schema support coded, device and failure tests pending. Do not claim complete deletion of teammate data tables until they are integrated with user-owned cascade rules; remote deletion policy is unresolved.
- **UML impact / evidence.** Compatible with Increment 1 §3.10 warning/confirmation and delete→logout workflow. Authentication's separate Login flow remains unchanged.
- **Affected tests.** Correct/incorrect password, repeated password attempts, wrong user, transaction rollback, other accounts unchanged, Back access after logout, session timeout during deletion, teammate record cascades, remote retention. Not executed.
- **Proposed SRA wording.** “After rechecking the current password, delete all local rows owned by the authenticated account in a single transaction and terminate the session; deletion of remote backups requires a separately approved retention/removal policy.”

### CR-DM-CLOUD-001 · Encrypted cloud backup and restore dependency

- **Baseline.** SRA §4.9/004–005 requires encrypted cloud backup, verified upload, backup listing, selection, confirmation, and verified restore.
- **Status / approval.** User previously selected Google Drive private app-data storage and same-installation Android Keystore recovery. The repository currently has no configured Drive OAuth project/client or credentialed provider and lacks other module tables. No mock upload, unverified backup, restore, or last-backup timestamp was added. **Blocked, not implemented**.
- **UML impact / evidence.** The proposed Drive provider can implement the existing Backup/Restore actions within §3.10. No diagram revision is needed at that abstraction level. Keep key lifecycle and ownership checks inside implementation helpers.
- **Affected tests.** AES-GCM authenticity/tampering, Android Keystore persistence, Drive upload verification, listing, wrong key, corrupt/wrong-owner backup, transactional restore, cross-account isolation and recovery limits: all pending.
- **Proposed SRA wording.** “Use a private Google Drive app-data destination; encrypt on device using an installation-bound Android Keystore key. Verify upload before updating last-backup time. Only an installation retaining that key can decrypt. Cloud retention after account deletion requires an explicit team policy.”

### Integration and verification boundary · 2026-11-19

- **Shared schema inventory.** Current Room v7 contains users, login_logs, doctors and medicine_types; there are no integrated emergency_contacts, appointments, medications, dose_events, vitals, diet, notes, or messages. The teammate's unpushed Diet/Notes/Search code has not been merged.
- **Migration status.** These changes add queries/UI only, so no schema version change was required. Previous explicit migrations 1→7 remain intact. Future tables require separate, nondestructive migrations and appropriate foreign keys.
- **Verification integrity.** Source files were inspected and branch updates committed through GitHub. The local working tree, Android Gradle toolchain and emulator are not available through this integration. **No new Gradle compile, JVM unit test, Android instrumentation, cloud API test, PDF-on-device test, or UI acceptance test was run.** Changes remain provisional until a local Gradle build and tests pass. Existing tests from earlier work must not be represented as newly executed.


### CR-DM-006 addendum · Android sharing and consistent snapshot

- **Implemented change.** After a successful SAF CreateDocument save, the screen offers an ACTION_SEND sharesheet with URI read access. Export rows for deployed modules are gathered inside one Room transaction to avoid inconsistent cross-table reads. Export scope remains incomplete until all modules exist.
- **Classification and status.** Refinement of SRA §4.9/006 within the existing Export activity; user-directed, code committed, not yet device-verified.
- **UML and tests.** No new modeled flow states; verify picker cancellation, sharesheet read grants, scope isolation, record consistency, and data redaction on an emulator. No new tests executed.


### CR-DASH-001 · 2026-11-19 · Dashboard navigation and Settings hub

- **Baseline.** SRA §4.1/002 leads to system/dashboard access after successful sign-in. §4.9/001–007 defines Data Maintenance operations; the SRA does not prescribe a navigation drawer or Settings organization.
- **Request and implementation.** User requested a modern animated Dashboard with a standard three-line side menu, arranged by functional priority, and a Settings section. The signed-in landing page now retains the Dashboard title, a menu grouped as Dashboard, Health tracking, Records, Care and alerts, Data Maintenance, Settings, and Logout. Only implemented feature destinations are enabled. Absent teammate modules are explicitly labeled Coming soon. Settings links to Export and Delete Account and discloses that Cloud Backup/Restore are not available. The dashboard uses a restrained entrance animation and reuses Compose Material 3; no competing navigation library was added.
- **Classification / approval / status.** User-requested UI and navigation enhancement; committed, not compiled or emulator-tested. This is not instructor approval of revised SRA wording.
- **UML impact and evidence.** The landing screen is downstream of the successful System Access transition in Increment 1 §3.2. A drawer is only a presentation/navigation grouping at the diagram's abstraction level. It does not change registration, login, recovery or Data Maintenance activity order. No UML edit proposed.
- **Affected tests.** Successful sign-in opens Dashboard, menu open/close, available destinations, Coming soon disabled, Settings/Export/Delete flows, logout confirmation, Back navigation, screen-reader labels, entrance-animation accessibility, account switch and idle expiry. Pending.
- **Proposed SRA wording.** “After successful sign-in, open Dashboard. Organize available PHMS modules in a navigation drawer and group account/data-management actions under Settings. Unavailable modules must not advertise working behavior.”

### CR-DM-006 follow-up · Saved files not opening during local user test

- **Observed issue.** User reports PDF and CSV files are saved but cannot be opened. The exact viewer error and file bytes have not been captured, so the underlying cause remains unconfirmed.
- **Implemented response.** Added an Open saved export action using Android ACTION_VIEW with MIME type and temporary URI read permission; if no viewer exists or access fails, the UI directs the user to Share. Existing Android CreateDocument save and ACTION_SEND sharing are retained.
- **Classification / approval / status.** User-reported defect under SRA §4.9/006. A usability mitigation is committed but does **not** prove file validity or resolve every viewer problem. Comprehensive verification is deferred at user's request.
- **UML impact, tests, and wording.** Within the existing Export activity; no diagram change. Pending tests include actual PDF rendering/CSV parsing, nonempty output, viewer availability, SAF URI permission, cancellation, data exclusion, content type, and corrupted output. Suggested SRA wording: “After producing a valid PDF or CSV document, allow opening through a compatible app or sharing using temporary read permissions.”


### CR-DM-CLOUD-002 · 2026-11-19 · Installation-bound encryption foundation

- **Baseline.** SRA §4.9/004 encrypts backups before cloud upload; §4.9/005 requires verified, ownership-correct restore.
- **Implemented behavior.** Added an AndroidKeyStore AES-256-GCM envelope codec in backup/EncryptedBackupCodec.kt. Each encryption generates a fresh 96-bit nonce and binds version, owner ID and header through authenticated additional data; decryption rejects invalid format/version, wrong owner, missing installation key or tampering. It never serializes an encryption key. It is intentionally not presented as cloud backup or restore.
- **Classification / reason / approval / status.** Internal security implementation for user-selected same-installation Google Drive strategy; code committed, Android instrumentation execution pending. This codec by itself does not upload, list, retrieve or atomically restore records. Its 32 MiB maximum payload is a provisional engineering safety bound and must be revisited against the complete shared schema.
- **UML impact / evidence.** Internal implementation of encryption in existing Backup and Restore activities; no UML changes. Cross-device recovery is neither implemented nor claimed; original Android Keystore loss means ciphertext cannot be recovered.
- **Affected tests.** Added EncryptedBackupCodecTest for round-trip, owner rejection, ciphertext tamper rejection and version rejection; not executed. Still required: missing/wrong key, key lifecycle on reinstall, cloud upload verification, replay protection, complete serialization and restore atomicity.
- **Proposed SRA wording.** “An installation-bound Android Keystore AES-GCM key encrypts each backup with a fresh nonce. Authenticate the backup header and owner before accepting a restore. Cloud upload and restore success are reported only after independently verified completion.”


### CR-DM-CLOUD-003 · 2026-11-19 · Transactional maintenance snapshot and restore foundation

- **Baseline.** SRA §4.9/004–005 requires one user's complete health-record backup, authenticated cloud transfer, and validated, atomic restore.
- **Implementation.** Internal MaintenanceBackupStore serializes only the currently integrated owner-scoped doctors and account-private medicine types, with schema version, owner ID and normalized login key. It excludes credential hashes/salts, security answers and encryption keys. Restore validates JSON format, schema version, ownership, row identities, uniqueness, and shared catalog collisions before replacing only that owner's maintenance records under a Room transaction. Constraint errors and session-check failures roll back changes. Existing record IDs are preserved or the transaction fails on an ID collision. It is designed to be called only after EncryptedBackupCodec has authenticated and decrypted a matching-owner envelope.
- **Classification, approval and status.** Internal, partial infrastructure implementation. User directed the backup and restore work; no approval for exporting an incomplete set as a full backup. Neither this repository nor the Settings UI claims complete DM-004/005. Currently missing are a real Google Drive connection, upload verification, listing/download/selection/confirmation, backup timestamp, cross-module serializers, migration/foreign-key reconciliation, and tested key lifecycle.
- **UML impact and evidence.** Implementation helper under existing §3.10 Backup and Restore activities. No UML revision proposed. The activity is not reachable as completed functionality.
- **Affected tests.** Added MaintenanceBackupStoreTest for owner-scoped restore, unchanged other accounts, invalid owner and failed active-session guard; test execution pending. Additional tests needed for ID collision, malformed JSON, duplicate rows, tampered ciphertext, cloud outage, wrong key and full-schema relationship integrity.
- **Proposed SRA wording.** “A versioned, account-bound authenticated backup snapshot includes every integrated user-owned record type. Validate the entire snapshot and restore it within one transaction only after verifying the current session and user identity. Provider success and last-backup timestamp must follow a real verified upload.”


### CR-UI-001 · 2026-11-19 · Consistent visual treatment on every destination

- **Baseline.** SRA §4.1 and §4.9 specify workflow actions and messages but do not prescribe page background or shared visual tokens. Increment 1 UML flow/state diagrams are fixed.
- **Request.** User requested an engaging, attractive UI beyond a plain white background on **every** navigated page, not only the Dashboard.
- **Implementation.** Updated shared Material 3 light/dark colors; placed a common noninteractive, gradient/ambient canvas behind the app's existing authentication and authenticated screen destinations in MainActivity; enriched Dashboard with a gradient welcome hero and quick-access cards. Existing screens retain their own validation, tabs, navigation, data operations, and layouts. The existing Welcome-specific backdrop remains as previously designed.
- **Classification and status.** User-requested presentation enhancement. Changes committed to feature/registration-login. UI appearance, contrast, small-display layout, theme switching, accessibility, and Android compilation are **not yet verified**.
- **UML impact/evidence.** Presentation-only styling underneath existing destinations. No modeled states, transitions, activities, record relationships, or SRA requirements were changed. Original SRA/UML PDFs remain unchanged.
- **Affected tests.** Regression-test all pages (Welcome, Registration, Login, Recovery, Dashboard, Doctors, Add Medicine Type, Edit Records, Export, Settings, Delete Account), dark/light mode, small screen, large font, scrolling, keyboard insets, accessibility, Dashboard actions, Back and session expiry.
- **Suggested eventual SRA wording.** “Provide consistent readable visual styling on all screens with accessible controls and coherent light/dark themes; visual decoration must not alter the specified workflows.”


### CR-UI-002 · 2026-11-19 · Consistent colored cards, panels and spacing

- **Baseline.** SRA §4.1 and §4.9 mandate forms, validation and actions but do not prescribe component padding, color, shape or surface elevation. Increment 1 UML is fixed.
- **User request.** Give boxes/cards appropriate nonwhite colors, attractive borders, sensible internal padding and uniform spacing throughout PHMS rather than decorating Dashboard alone.
- **Implementation.** Standardized Material 3 corner radii through PHMSTheme. Added a reusable phmsContentPanel() modifier using theme-aware tinted surfaces, soft outlines and 24dp corners. Applied page gutters and internal 20dp padding to Login, Registration, Recovery, Add Medicine Type, Edit Records, Export Data, Delete Account, and Settings; updated the Doctors header, Add Doctor form and saved contact cards. Dashboard quick-access cards now use distinct primary/secondary/tertiary theme-container hues. Settings uses a distinct privacy surface and high-visibility destructive-action button. All changes use existing Compose components and colors; no navigation, authentication, record data or SRA workflow changes.
- **Classification, approval and status.** Requested UI presentation refinement; code committed, Android compilation and user visual acceptance pending. Original SRA/UML unchanged and no instructor approval implied.
- **UML impact.** None at the provided activity/class/sequence abstraction level; these are presentational containers only.
- **Affected tests.** Check every screen in light/dark mode, small screens and landscape, 200% font scaling, scrolling and IME, form-error contrast, card hit targets, buttons and Back/Cancel behavior, along with all previously required tests. No test execution claimed.
- **Proposed SRA wording.** “Use consistent accessible theme colors, rounded panels with sufficient internal spacing, and clear hierarchy for form and record content without modifying required user flows.”


### CR-UI-003 · 2026-11-19 · Animated navigation drawer and card hover feedback

- **Baseline.** SRA §§4.1 and 4.9 specify PHMS operations, not motion design or drawer styling. Increment 1 UML is fixed.
- **User request.** Animate the hamburger (three-line) navigation interface and use colors matching the shared PHMS theme. Give cards a slight lift when pointed to, without changing features.
- **Implementation.** Kept Material 3 ModalNavigationDrawer (which handles its own open/close motion), applied a theme-container gradient to its sheet, animated the header appearance and hamburger icon tint/rotation, and added a reusable phmsHoverLift() modifier with a short scale/translation transition for hover or focus. Applied the modifier to Dashboard quick actions and hero, saved-doctor cards, and the Settings card. Pending teammate modules remain noninteractive.
- **Classification, approval and status.** User-requested visual enhancement. Committed on feature/registration-login; build, accessibility and Android interaction checks not executed here. No formal instructor approval is implied.
- **UML impact.** None. Only drawing, pointer/focus presentation and existing drawer animation are affected. Authentication, record storage and modeled activities remain unchanged.
- **Affected tests.** Android compile, touch drawer open/close, swipe/Back behavior, focus navigation, mouse/trackpad hover, click target integrity, small screens, light/dark contrast, reduced-motion accessibility, animation smoothness and basic performance; all pending.
- **Suggested SRA wording.** “The navigation drawer should offer lightweight accessible transitions, coordinated with the PHMS theme. Interactive cards may provide restrained hover/focus affordances without changing navigation or workflow outcomes.”


### CR-TEAM-DNS-001 · 2026-11-19 · Imported Diet, Notes, Search SRA comparison

- **Source and baseline.** Teammate branch `diet-notes-search` (DietScreen.kt, NotesScreen.kt, SearchScreen.kt, FeatureUi.kt, HealthStore.kt); Increment 2 SRA §4.4/001–004 (Diet), §4.5/001–004 (Notes), and §4.6/001–004 (Search). The original Increment 1 UML is unchanged.
- **Diet finding / implementation.** Food Tracker presents today's entries, name/calorie/diet-type input and totals (§4.4/001). Over-target food prompts Yes/No and only saves after Yes (§4.4/002). Calorie Tracker saves manually entered calories and shows plan/burned calories (§4.4/003). Weight Tracker saves dated weight entries and computes a change summary (§4.4/004). Added an explicit Exit screen action and preserved cancellation on each editor. Exact user diet-type vocabulary, daily limit policy and weight-day replacement policy are implementation decisions because the SRA doesn't define them. No medical recommendations are inferred.
- **Notes finding / implementation.** General notes use title/message/type/priority, generated note ID/date/author, editing and delete confirmation (§4.5/001). Recipes store ingredients/steps/calories/time/rating/favorite as fields linked to their note (§4.5/002). Diet descriptions store the specified fields (§4.5/003). Health articles preserve title, author, description, sources and date and can be searched (§4.5/004). Added explicit Exit handling, made Add Note unavailable until the account author name loads, and changed the ambiguous “recommended” heading to “Recently saved health articles” so the UI doesn't falsely claim external recommendations. Saved-article sorting is an engineering fallback; a recommendation policy and the implemented 1–5 priority/rating choices are not specified by the SRA and remain candidates for team approval.
- **Search finding / implementation.** §4.6/001 keyword/category matching, account-scoped stored Diet/Notes, Cancel and explicit Exit are implemented. §4.6/002 “No results found” and retry are implemented. §4.6/003 last/next appointment logic and §4.6/004 medication history logic exist but rely on absent `TeamSearchSource` repository providers; Vital Signs and Appointments similarly remain unsupported until integrated. Unavailable categories explicitly say a record provider is required, never fabricated results. Cancel resets the keyword and previously displayed results.
- **Classification / approval / status.** Teammate source adapted to the existing single-Room data contract (v7→v8 nondestructive migration, numeric owner foreign keys, old `SQLiteOpenHelper` replaced by an owner-scoped Room adapter) in the user feature branch. User requested the integration; no instructor approval is claimed. Source and tests committed, Gradle compilation, device UI and migration testing are pending. Teammate branch was not changed.
- **Data Maintenance impact.** The current export whitelist now includes Food, Daily Plans, Weight, Notes and linked details. Account deletion cascades from `users` into the new owner-linked tables. The **internal** maintenance backup/restore snapshot still only covers doctors and medicine types and must not be enabled as full backup/restore until extended and provider verified. A separate legacy `phms_features.db` populated on a teammate device has not been migrated automatically; that would require unambiguous owner mapping and import verification.
- **UML impact.** Existing Diet activity, Notes class and Search sequence intents remain unchanged; the Room persistence adapter, explicit Exit actions and provider contracts are subordinate implementation decisions, not revisions of the diagrams.
- **Affected tests.** ImportedFeatureTest added for Diet/Notes/Search owner isolation, record persistence, keyword match, no matches and unavailable medication history. Still required: food warning Yes/No boundary, calorie and weight history, note fields and delete confirmation, all module migration paths, account deletion cascades, export correctness, login/logout gating, last/next date and medication-provider integrations, and full device acceptance. No new test executions are claimed.
- **Proposed eventual SRA clarification.** Specify supported note rating and priority scales, permitted diet types, article recommendation rules, calorie-limit configuration, and the source of appointment and dose-history records without changing the required UML workflows.


### CR-TEAM-DNS-002 · SRA alignment follow-up (2026-11-19)

- **Change.** Reintroduced an explicitly labeled Recommended Articles section for SRA §4.5/004; it recommends from the user's *already saved* health articles ordered by recorded written date. The screen discloses this rule and does not imply internet retrieval, external clinical endorsement, or a specification-defined algorithm.
- **Reason / classification.** Presentation clarification needed to satisfy the SRA's ability to view recommendations while avoiding invented external medical sources. The recommendation-ranking policy is an unapproved engineering interpretation, pending team/instructor confirmation.
- **Tests and UML.** Added ImportedFeatureTest cases for Diet calorie warning and Yes confirmation, notes editing stable IDs and confirmed repository deletion, plus owner-scoped search/no match tests. Instrumentation not yet executed; original UML unchanged.

### CR-DM-CLOUD-004 · 2026-11-19 · Complete Room-v8 maintenance snapshot, but NOT cloud backup

- **Original SRA.** §4.9/004 Backup Data and §4.9/005 Restore Data: collect the signed-in user's records, encrypt before cloud transfer, verify upload, list saved cloud backups, confirm selection, validate and restore with success/failure feedback.
- **Implementation.** `MaintenanceBackupStore` internal snapshot version 2 now includes the *currently integrated* Room-v8 user-owned Doctors, Medicine Types, Food, Daily Plans, Weight, Notes and Note Details. Validation includes format/version, owner ID plus normalized login key, duplicate record IDs, dates/values as represented in Room, note types, note-detail JSON, account identity and collision checks with shared Medicine Types. Restore replaces those tables within a single Room transaction; foreign-key and primary-key constraints roll back on failure. Other accounts remain untouched by owner-scoped delete operations. Existing AndroidKeyStore AES-GCM envelope remains a separate internal primitive. No password verifiers, security answers, salts or keys are included in the snapshot.
- **Classification and approval.** User-requested implementation detail for SRA §4.9/004–005. Not an instructor-approved deviation. **No Google Drive upload, provider-side listing/download, last-backup timestamp, restore-confirmation UI or verified remote recovery is provided.** Do not mark Backup/Restore as complete or enable unfinished drawer actions. Existing installation-bound encryption key does not enable recovery after uninstall, device replacement or Keystore key loss.
- **UML impact and evidence.** Internal storage and validation helper subordinate to existing Increment 1 Backup/Restore activity paths. Original UML unchanged.
- **Tests.** Extended `MaintenanceBackupStoreTest` with Diet, Weight and Note Details round-trip, isolated second account, malformed snapshot rejection and session rejection. No Gradle compilation, JVM or emulator test execution available here. Required before acceptance: Room-v7→v8 migration test, ID-collision/constraint rollback, corrupt/wrong-key encryption, actual cloud provider upload/download, UI confirmation/retry, sharing and cross-account isolation.
- **Proposed eventual SRA wording.** “Use a versioned, owner-bound, authenticated encrypted backup containing every deployed account-owned table. Validate the entire payload and preserve owner IDs/relationships under one transaction. Report successful cloud backup only after verified provider upload. Restore requires owner confirmation and a recoverable decryption key.”

### CR-SESSION-002 · 2026-11-19 · Stronger stale-session protection

- **Baseline.** §4.1 Login/Logout and §4.9/007 Delete Account; protected data must remain scoped to a signed-in account.
- **Implementation.** Added `logoutIfCurrent(stamp)` to `SessionManager` to prevent an in-flight account deletion completion from logging out a newer login on the device; the original login generation is required. Other maintenance writes continue checking generation-bound session stamps. No UML transition changes.
- **Classification / approval.** Internal security regression fix; user-requested reliability; not instructor-approved wording.
- **Tests.** Existing `SessionManagerTest` exercises expired and stale stamps. The new conditional-logout behavior needs explicit additional unit coverage; tests not executed.

### CR-DM-TEST-001 · 2026-11-19 · Doctor contact UI-test fake DAO update

- **Requirement and cause.** SRA §4.9/001/003 Doctor add/edit/contact validation. Production `DoctorDao` gained `updateOwned`, `deleteOwned`, `listForUser`, and `findOwned` for owner-safe edit/export/restore, while `DoctorContactValidationTest.FakeDoctorDao` still implemented only the former interface.
- **Implemented behavior.** Implemented these four methods in the instrumentation test fake, preserving record IDs and enforcing userId filters; fake `insert` now assigns a unique ID to resemble Room's auto-generated primary key. The production Doctor screen and Room schema were not changed.
- **Classification / approval.** Test compatibility fix, no change to SRA, no instructor approval asserted.
- **UML impact.** None (test double only).
- **Tests.** Must run `assembleDebugAndroidTest` and `connectedDebugAndroidTest`; code reviewed but compilation/execution has not occurred in this environment.


### CR-DM-CLOUD-005 · 2026-11-19 · Real Google Drive transport and Backup/Restore user interface

- **SRA baseline.** §4.9/004 Backup Data: gather signed-in user's records, encrypt before transmission, upload to cloud, verify result, update last-backup date only on success, and offer error Retry/Cancel. §4.9/005 Restore Data: list available backups, select, confirm, restore records and verify outcome, with Submit/Cancel/Exit.
- **Implemented behavior.** Added `DriveBackupTransport` with real Drive v3 `appDataFolder` resumable upload, remote listing, download, HTTP error checks, bounded reads, and byte-for-byte **download verification** before declaring an upload successful. Added Google Identity `AuthorizationRequest` using the restricted `drive.appdata` scope, user-driven OAuth consent, and an authenticated `CloudBackupScreen` with Backup, Find Backups, backup selection, destructive-restore confirmation, Retry, Cancel/Exit, and failure messages. The provider receives AES-GCM-encrypted bytes from `EncryptedBackupCodec`, not plaintext. Local account-scoped last-backup timestamp is recorded only after a verified upload. Wired the screen into Settings and the dashboard drawer. Added Android INTERNET permission and Google Play Services authorization dependency.
- **Classification / rationale / approval.** User-directed implementation of SRA §4.9/004–005 through the previously selected Google Drive private app-data provider and same-installation Android Keystore recovery. Provider/key policy is an implementation decision; **not instructor-approved**. The user must still configure a real Google Cloud OAuth project, enable Drive API, register the Android package+SHA-1, and authorize a disposable Google test account. No credentials or cloud approvals have been invented. OAuth/network/emulator end-to-end success is **not yet verified** and the new code has not been locally compiled by the assistant.
- **Scope limitations.** The Room-v8 snapshot includes currently integrated owner-owned Doctors, Medicine Types, Food, Daily Plans, Weight, Notes, Note Details. Missing teammate modules are not represented and must be integrated before complete PHMS backup/restore claims. Key is non-exportable and installation-bound: new-device/reinstall restoration is not supported. Local account deletion does not delete remote encrypted files; retention/deletion policy is pending explicit team agreement.
- **UML impact/evidence.** Android authorization, encryption, Drive upload and validation are helper activities underneath the existing Increment 1 §3.10 Data Maintenance Backup and Restore branches; existing diagram actions (select Backup, upload/check success; list/select/confirm Restore) remain. No fixed UML or SRA document changes made.
- **Tests required.** Kotlin/Gradle compilation; Google Play Services authorization result; OAuth failure/cancellation; actual Drive upload listing and download; byte mismatch/HTTP timeout; timestamp only on successful read-back; valid and corrupt/tampered/wrong-owner/wrong-key restores; transaction rollback; second-account isolation; failure Retry/Cancel; UI and key-survival behavior. All cloud-dependent tests remain **unexecuted**.
- **Proposed eventual SRA wording.** “Backup the authenticated user's current Room-owned records to Google Drive private app-data after encryption with an installation-bound Android Keystore key. Only report success after read-back verification; list backups and require confirmation before atomic restore. Backup retention after account deletion and cross-device recovery require separately approved policies.”
- **Setup details.** `docs/google-drive-backup-setup.md`.
