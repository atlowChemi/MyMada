# Build and verify locally

## Guided permission setup (#287)

If a selected custom sound cannot be opened or playback reports an error,
`CallAlertPlayback` tries the bundled alert once. This shared behavior covers
popup and floating alerts, preserves looping and volume restoration, and leaves
intentional mute decisions with the caller. `CallAlertPlaybackTest` covers missing
files, playback errors, stale callbacks and failure of the fallback itself;
`OverlayLifecycleTest` checks the overlay owner's cleanup after fallback.

`PermissionGuide` owns the missing-access checklist and one outstanding Android
request. Home and Settings use the same flow; detection is enabled only after
fresh grant checks. Returning without a grant leaves the checklist open for an
explicit retry/cancel rather than relaunching Android Settings. Pending requests
and the interrupted state are saved in the fragment state.

`PermissionPlanTest` checks feature-dependent requests: notification/listener
access for detection, overlay access for floating alerts or Android 10+ background
popups, and media/storage access for active custom sounds even while detection is
off. The native-listener
lanes run `PermissionGuideTest` on API24/API37 (direct Home → overlay settings,
Back, restored interruption, no repeated modal, and real-grant refresh). Existing
notification/listener tests cover the runtime dialog and listener settings route;
sound settings retain group-specific cancellation and ringtone persistence checks.
Grant fixtures are distinct from actual system-UI interaction and do not establish
OEM-specific Settings layout or physical-device acceptance.

## Accumulated component CI and release completion (#294)

Master pushes select lanes from the last successful ancestor **push run of
android-build.yml**, not from the latest push's `before` SHA. Thus a backend-only
push still tests Home changes whose earlier run was canceled or failed. The
planner queries Actions history with its read-only token, examines up to ten
100-run pages, and checks ancestry locally. PRs retain merge-base selection;
manual/cache-only runs cannot become push baselines.

For rollout, only commits containing `component-ci.rb` qualify: older
green runs used the incomplete diff rule. The first post-fix master run therefore
uses full coverage. Missing/API-invalid history, unavailable ancestors or the
history search limit also fall back to full coverage. Successful backend-only
skips qualify only after this accumulated comparison has excluded Android work.
`lane-selection.json` and the job summary record the comparison policy, base/head
SHAs, changed paths and fallback reason.

The shared helper queries each component's own workflow history. Backend and
Syncular now plan on every master push, including unrelated changes. Their
planners select full component work when accumulated paths affect that component,
including shared tooling; otherwise only the planner runs. PR/manual executions
always run the component. Each job summary records base/head, paths and reason.

For backend, a successful workflow includes build/tests, deployment and the
production authentication smoke check. For Syncular, it includes build/runtime
checks and, when native inputs require rebuilding, content-addressed publication
and creation/reuse of the checksum-update PR plus dispatching its checks.
It does not mean the checksum PR was merged or its dispatched runs passed.
A failed release leaves the old workflow baseline in place: the next master
push retries its accumulated component changes. Release planners collect paths
touched across the commit range, including reverted changes: a failed deployment
may already have changed production, so a source revert still needs deployment.
Existing checksum verification
and PR reuse make publication retries idempotent. The native input selector still
decides whether rebuilding/publishing the bundle is necessary.

Master workflow runs and release jobs are not canceled mid-release. Backend's
production lock and Syncular's publication lock serialize side effects.
Inside the lock, immediately before release work, the current master SHA is
checked against the run SHA. A stale or unverifiable revision fails rather than
reporting a successful skipped release. If master advances after that check, the
current release may finish; the later release waits for the lock and supersedes
it. A delayed older run cannot overwrite the newer release. Pending runs may be
coalesced by GitHub concurrency; their changes remain in the accumulated diff.
Manual retries remain available when there is no subsequent push.

These are component-scoped workflow baselines, not a repository-wide marker.
The first successful post-rollout push establishes each component's baseline.
Future incremental component pipelines need their own workflow selection and
completion criteria.

Run `ruby .github/scripts/select-android-lanes.rb --self-test` for local checks.
Its temporary Git histories cover canceled/failed runs, unrelated latest changes,
pagination, non-ancestors, excluded run types, legacy baselines and API failure.
Also run `ruby .github/scripts/component-ci.rb --self-test` for component
isolation, failed-release carry-forward, no-change skips, manual execution,
release ordering guards and workflow wiring. No deployment is performed by these
tests; hosted verification and the first post-merge release remain separate.

## Home vector cards (#276)

Home uses the five RN icon shapes and localized labels from `199e3d6`, with the
existing `ic_info` vector reused. The four 960-unit paths retain their original
coordinates via a translated viewport; artwork is not mirrored in RTL. Cards
have 10dp corners, 5dp elevation, 80dp red icons and live 20sp Open Sans Hebrew
labels, reduced after maintainer review to keep normal-size Hebrew on one line.
The 150dp height is a minimum: text wraps and cards grow rather than
clipping or shrinking. Negative RN tracking is not copied. Banner/inset policy
and destination callbacks remain owned by the existing Home screen/actions.

`HomeCardsTest` checks EN/HE at 320dp/600dp and 1x/2x text, text layout/font,
one labeled button per card, row order and all five callbacks. With `capture=true`
it saves top/bottom screenshots per configuration for review. Existing Home,
About, ads and test-call routing checks retain their behavioral assertions and
use the new Home-specific labels; destination toolbar labels remain unchanged.
The old `new_*` assets and historical evidence are retained. This is an approved
visual redesign, not pixel parity with the old artwork or a measured size/speed gain.

## Obsolete UI audit (#260): adapter/build slice

- View binding is disabled: neither application nor test sources consume generated
  bindings. Compile both APKs to check this boundary without stale generated files.
- AndroidX Preference has no screen/widget consumers; Settings uses Compose and
  Android `SharedPreferences`. Remove the direct dependency and its unused
  `preferenceTheme` overlay entry (caught by clean resource linking).
- `contactChatActivity` hosts `ChatScreen`; no caller constructs `ChatAdapter`.
  Remove that unused adapter and its unreferenced `chat_layout`.
- The obsolete `mCodeAdapt` and its legacy-only test are removed, together with
  `m_code_row` and `m_code_seperater`; no remaining code consumes their IDs.
  `MedicalPickerTest` retains coverage of the actual Compose picker and dispatch.
- Keep Material Views (native text fields and captions), CardView/ConstraintLayout
  (XML consumers), and RecyclerView (including `HomeMemoryTest`'s legacy probe).
  Historical layouts, font assets and Home artwork need their own usage/evidence
  review before removal. This slice does not establish an APK/runtime gain; #86
  owns matching release measurements.

The follow-up layout audit removes `settings_advanced`, `settings_ampm`,
`settings_notifications`, `settings_notifications_sounds`, `chat_layout`,
`add_human` and `volunteer_layout`: no source, XML or test consumes these layouts
or their IDs. Settings/chat/team entry use Compose; the volunteer card has no
remaining caller. `HomeMemoryTest`'s dynamic lookup does not reference them.
The maintainer retired the migration-era requirement to archive these unused
layouts; Git history retains their originals. Layouts with live ID or test
consumers are reviewed separately. Verify both APKs from a clean build so stale
resource symbols cannot conceal a missing ID.

The remaining nine obsolete screen layouts (including both metronome orientations)
are removed after moving current host/view IDs into `compose_ids.xml`,
`settings_compose_ids.xml` and `call_popup_ids.xml`. `toolbar` remains declared by
live activity XML. The obsolete navigation-drawer refresh and `MyDrawerLayout`
have no current UI consumers and are removed rather than preserving dead IDs.

The two legacy test-inflated layouts are also removed. `SharedHelpersTest` keeps
the current dictionary input constructor/inflation and static-helper checks but
drops the retired drawer check. `AdvancedSettingsTest` compares the real volume
slider's colors directly with the activity theme, and still verifies discrete
style, progress and cancellation without writes. Neither test needs a historical
screen as its expected result. Their existing API24/API37 lane coverage is retained.

## Hour-only Settings clock (#278)

`settings/HourPickerDialog.kt` retains the VERSION_2 two-ring clock from
MaterialDateTimePicker 4.2.3 using Kotlin/Compose and Open Sans Hebrew.
It uses shared `AppFont`, the `composeDialog` window and `AppDialogContent`
presentation. Its specialized colored header/dial remain custom content; the
shared `AppDialogActions` and `AppDialogButton` retain their normal app styling
and 48dp minimum while sitting beside the header in landscape. The clock owns
body scrolling and omits the ordinary top inset because its header is edge-to-edge.
There is no private font definition or duplicate action-row implementation.
The landscape title sits horizontally above the blue hour display, as requested
during phone review; both orientations reuse the same heading.
`HourClockTest` checks all 24 hit positions, ring boundaries, angular snapping
and drag/tap rejection independently of the drawing. `DayNightSettingsTest`
exercises actual taps/drags, Android accessibility progress actions, hardware
keys, restored numeric drafts, confirm/cancel/Back/outside dismissal, both
preference keys and default hours. Its large-text check uses system font scale
2.0 and restores the original setting in `finally`.
Both clock tests also assert the shared header/action font and action minimums.
`hourDialogsOpenAndRestoreWithoutChangingPreferences` is a non-mutating device
smoke check for both entry rows and recreation. It covers the shared-host
integration regression: `STYLE_NO_TITLE` requested a window feature after
`composeDialog` installed content; the clock now uses `STYLE_NORMAL`.

The original library fixture is retained in commit `b96f9386`, with screenshot
prefix `clock-baseline-`; replacement captures use `clock-compose-`. Keep their
run artifacts separately. Accessibility-node actions verify the Android contract;
they do not establish spoken TalkBack output. Attribution is in
`THIRD_PARTY_NOTICES.md` and packaged license/notice assets. Size comparisons use
matching optimized unsigned release builds, separately from source simplification.

Local size comparison (same JDK 17/SDK 37, R8 and resource shrinking enabled):

| Artifact | Original (`b96f9386`) | Compose (`268a354f`) | Reduction |
| --- | ---: | ---: | ---: |
| Unsigned release APK | 7,641,898 bytes | 7,401,165 bytes | 240,733 bytes (3.15%) |
| Release AAB | 14,781,548 bytes | 14,647,438 bytes | 134,110 bytes (0.91%) |

Command: `./gradlew :app:assembleRelease :app:bundleRelease -x
:app:uploadCrashlyticsMappingFileRelease`. These are local artifact sizes, not
Play download-size estimates. `268a354f` was rebased to `7fc135d8` without changing
the implementation (subsequently rebased to `957dadbc`).

Baseline run `48507953853` reproduced an upstream vertical-axis rounding bug:
the tap at screen `(360, 572.3)` on a 540px dial selected 21 instead of 00.
`RadialSelectorView` computes `asin(opposite / hypotenuse)`; float multiplication
produces a ratio of `1.0000000103649722`, so the NaN angle converts to zero and
then 270 degrees. Baseline commit `17e7cbec` uses whole-pixel taps to capture all
hours. The Compose `atan2` hit test retains fractional coordinates and explicitly
checks this regression. Original failing screenshots/logs remain in that run.

Passing baseline run `48510544352` executed the clock fixture on API24 and API37
with all 24 whole-pixel taps in English/Hebrew and portrait/landscape. Its
accessibility scroll action cycles only through 12, 1…11, and reports
`Seconds circular slider: 0` even though this is an hour-only picker.
The landscape captures show a 270dp dial with confirm/cancel outside the visible
dialog; the proposed 220dp landscape dial keeps those actions reachable.
The maintainer approved that landscape correction on 2026-12-10; it is an
intentional usability change rather than pixel parity with the clipped baseline.

## Custom alert sound vibration (#285)

`CallAlertPlaybackTest` checks alarm audio attributes, muted audio haptic channels
on API29+, and the existing playback/loop/volume cleanup behavior. Both popup and
overlay waveforms use explicit alarm attributes. Hardware acceptance is pending:
on the affected phone, select “meet”, enable vibration and disable vibration by
phone status. Test normal/vibrate/silent modes, with looping off and on, in both
popup and floating-widget routes. Expect five 900ms pulses with 200ms gaps, or
that pattern repeated until stopped. Also check default sound and vibration off.
Capture `adb -s <serial> shell dumpsys vibrator_manager`: the app waveform should
have ALARM usage and must not be `cancelled_superseded` by audio-associated haptics.
Explicit audio haptic muting may still need an OEM-specific follow-up; emulator
playback checks alone cannot establish physical-device acceptance.

## Complete shared-dialog migration

Application source has no AppCompat alert constructors. Fragment-owned prompts
use a plain ComponentDialog with AppDialogContent; screen-owned prompts use
AppAlertDialog with that same content. Clock implementation/tests belong to #281.

Retained tests now find Compose titles/actions rather than native button IDs.
Historical native window-width/button-height assertions are replaced by the
approved shared presentation's minimum-48dp actionable controls, exact localized
messages, bundled font, wrapping/no clipping and RTL positioning. Native editor,
caption and slider assertions remain; persistence, confirmation/cancellation,
input, external permission results, real test-call dispatch and recreation
assertions remain. Rating now covers all three actions after recreation with an
intercepted market intent. Accessibility actions are used in non-idling audio
tests instead of casting restored dialogs to AlertDialog.

`recoveryDeleteAndEmptyDeleteUseSharedDialog` retains the previous API24/API37
assignments. No new emulator groups or retries are introduced.

Dialog fixtures wait for window focus before sending system Back; Compose
visibility alone does not establish input focus. Choice/audio-access fixtures
grant unrelated overlay permission to avoid stacking a second prompt.
Shared body text fills its paragraph's measured width, and shared action
controls have an explicit 48dp minimum height. No-clipping and action-size
assertions remain enabled.

The shared-dialog migration replaces the mode title's historical native pixel
baseline with an explicit Compose contract: localized text, 20sp/22sp title,
Open Sans Hebrew and no clipping in both languages. This is the approved
presentation change; mode encoding, selection/recreation and clock tests remain.
Delay/volume retain their editor geometry, validation, cancellation and saved
draft tests. Integration error tests now target Compose semantics and still
verify exact messages, backend call counts, recreation and no unauthorized access;
they also verify that Back cannot dismiss a confirmation-only error.

`ChatDialogGeometryTest` checks the shared `AppDialogContent` physical-right chat
exception, logical-end RTL defaults, and three long actions at 2x font scale with
a scrolling body. The actions must remain visible, clickable and unclipped, and
use the app family. Existing activation/request/chat/dispatch tests exercise
screen-owned alerts through `AppAlertDialog` and fragment-hosted content through
the same presentation.

`ui/AppTypography.kt` owns the app font and `AppTheme` used by screen roots and
previews. Material3 1.4 requires explicit typography-role copies; keep those in
one place. `AppTypographyTest` checks that every role retains its original metrics
and weight while using Open Sans Hebrew. Integration screens retain their palette
and tracking overrides on top of this same typography.

## Shared fragment Compose host (#259)

`fragments/FragmentContent.kt` is the former `settingsContent` helper, moved and
renamed without changing its ID, context, composition strategy or content setup.
Four Settings fragments and the Settings dialog wrapper retain it; Apgar,
Glasgow, Oxygen, Vitals, Dictionary, Documents and all three dispatch fragments
now reuse it with their existing IDs. Screen content, themes and state owners
remain caller-owned.

`ApgarScreenTest.choicesRecreationAndBackInBothLanguages` checks the stable host ID,
view lifecycle ownership, old-composition disposal and new composition alongside
restored choices and fresh callbacks in EN/HE. Existing Glasgow/Oxygen/Vitals,
Dictionary/Documents, dispatch/team and Settings tests cover their real content,
drafts and recreation. Run those groups on the API24/API37 CI matrix; the shared
host path deliberately uses the selector's full-coverage fallback.

Audit dispositions: Pulse's pre-content focus setup and SettingsTools' captured
host for Snackbar remain local. Metronome, Contractions, team-member, chat-name,
activation-request and dispatch-confirmation dialogs have ID-less hosts; adding
IDs would change their saved-state contract. MedicalPickerDialog is equivalent
but retains its inline host to avoid overlapping the concurrent dialog audit
(#258). Activity XML hosts and Compose-owned dialogs have different ownership.
None needs a generalized host API for this cleanup. This removes source duplication only;
APK-size and runtime effects require separate measurements under #86.

## Shared native dialog metrics

See [the dialog audit](DIALOG-METRICS.md) for adjusted and unadjusted callers,
intentional exceptions and unresolved visual consistency gaps. Existing Home,
Settings choice/mode/sound, Contractions and Dictionary regressions cover the
shared native corrections. Settings choice also checks negative-only action
minima against an independent native reference and retained title spacing.

### Approved app typography

Open Sans Hebrew replaces historical system-font differences in app-owned text.
`AppTypographyTest` requires the bundled family in every Material role while
retaining sizes, weights, line heights and letter spacing. Existing toolbar,
dialog-message, Settings sound/delay, Dictionary and Vitals assertions now require
that family. Independent natural-height references replace obsolete fixed 43px
system-caption baselines; input, layout, accessibility and callback assertions
remain required. Old screenshots remain historical evidence, not the desired font
specification. Hosted verification of this visual change is pending.

The time-picker's hardcoded clock font and Home's baked-in artwork labels remain
explicit follow-up work in #258; runtime-theme coverage does not prove those fixed.

## Shared tool catalog

`ToolCatalogTest` independently fixes the nine persisted `Tools` keys, label IDs
and ordered menu destinations. Settings and navigation consume that shared catalog.
`ToolSettingsTest` retains independent labels and checks bilingual toggles,
unknown-key preservation, last-tool refusal and recreation. Existing
`ToolsBackNavigationTest` covers restored routes and metronome intent overrides;
protocol submenu routing stays with the activity. This is source deduplication,
not a measured size or runtime gain.

The overlay drag regression refreshes accessibility bounds and waits for the
post-cancel edge position before its next DOWN. Diagnostic run `48420098304`
observed cached bounds lagging the live overlay window; a fixed animation sleep
does not establish correct touch coordinates. Gestures remain single-attempt and
all resize, cancellation, retention and removal assertions remain required.

The cold activation notification fixture cancels its own notification in `finally`
and waits for its removal. Run `48423336917` showed its uncancelled heads-up banner
carrying into the chat keyboard test, where the editor tap hit NotificationShade.
The chat IME visibility and full-layout assertions remain unchanged.

## Shared region contract

Settings and dispatch UI share the localized `R.array.region` from #252.
Preference migration and dispatch bounds use `DispatchContract.regions`, whose
Hebrew names remain the locale-independent outgoing team-message contract and whose
order defines persisted `merhav` indices. `DispatchContractTest` independently
checks all twelve labels/recipients and invalid-index fallback. `SettingsChoiceTest`
checks the real dialog's ordered labels and restored selection on API24/API37;
its migration check covers all twelve RN string indices, idempotence and invalid
value archival on API37. Existing dispatch/team tests retain independent oracles.
This is source deduplication, not a measured APK-size or runtime improvement.
Recipient downloading/authorization remains #239/#8 work.

## Emulator selection reporting

Changes confined to `packages/syncular-android/**` and its dedicated workflow
select no MyMada emulator lanes while the app has no dependency on the package.
The Syncular workflow runs its own native builds and compatibility tests.
The selector self-test requires updating this exemption when MyMada adds the
dependency. Mixed app changes retain their affected lanes; shared build and
selector changes retain full coverage.

Changes confined to `public-assets/**` and `.github/workflows/public-assets.yml`
select no emulator lanes. Mixed app changes retain their usual selection; the
asset workflow handles PDF validation and publishing previews independently.
`DocumentDownloadTest` checks HTTP byte delivery and rejection of errors/redirects.
Existing `DocumentsTest` covers cached/offline reuse, corrupt copies, cancellation
and failed refresh preservation, including download/cache-hit event fields;
`PrivacyScreenTest` checks bilingual R2 URLs. `PublicAssetsTest` checks HTTPS
Remote Config overrides, filename escaping and invalid-origin fallback.

The Android build plans affected groups and uploads `lane-selection.json` before
building APKs. Same-repository PRs immediately call the selection-comment workflow
in parallel with the build, so the machine count describes the current commit
before emulators start. Comment failures do not block builds or emulator checks.
The completion-triggered comment remains the read-only-token fork fallback.
Both paths render trusted default-branch code and check the PR head before
updating the comment; superseded runs cannot replace newer-commit evidence.

## Landscape drawer navigation inset (#84)

The Tools/Settings modal drawer is clipped to its inset-sized host. Its closed
RTL sheet otherwise translates into the right navigation-bar inset, exposing a
white strip and part of a selected drawer row beneath Android's buttons.
`Target37VisualTest.themeFontAndStatusProtectionMatchInBothLocalesAndOrientations`
compares an API24 landscape navigation-inset pixel against the actual window
background, alongside its existing bilingual portrait/landscape checks.
The check uses the transparent legacy navigation bar; API37's system contrast
scrim is not an exact window-background pixel contract.

The maintainer accepted Apgar's shorter landscape information card and Settings'
accessible font scaling. Android button ordering differs between the Hebrew
system reference and English-system/Hebrew-app captures; it is system-owned.

## Optimization acceptance reconciliation (2026-12-07)

Full run `47918167736` at `ab0242cd` completed 52 selected groups and 259
JUnit cases with no failures/errors/skips. All 181 instrumentation methods ran
on API37, including the eight parameterized call/metronome visual fixtures.
This establishes executed coverage, not published-production visual parity.

For #82, the remaining Stop/permission checklist is complete:
`MonitorLifecycleTest.repeatedStartAndNotificationStopCleanUpOnlyTheMonitor`
and `MetronomeControlTest.notificationAndWidgetActionsStopWhileUiBound` passed
on both APIs. API37 `MetronomeNotificationTest.startStopAndNotificationControls`
passed with notification permission granted and denied. `NotificationPermissionTest`
passed grant, deny, dismiss and settings routes; the settings route denies first,
then regrants using the actual Android Settings switch and verifies the returned
result and OS permission. Both recreated metronome prompt routes also passed.
Release run `46831694977`, artifact `15581665883`, preserves the nine fresh-entry
channel snapshots and user-blocked `runInBg` after Home/metronome registration
(importance 0, user-locked fields 4). #82 is closed with these explicit links.

For #81, the existing eight-host regressions cover resumed and paused updates,
recreation and native-menu replacement. `DetectionStateEffectTest` adds a direct
registration-count check for pause/disposal cleanup, refreshed state on resume
and current callback ownership. Its exact JUnit case passed in full run
`47928675302`; the shared test host's consumer mapping includes this Settings group.

Release run `47928068088` passed the merged-master optimized-release comparison,
including channel entry orders and 15 persisted-state checks on each API.
Current APK/AAB sizes are 7,631,354/14,812,987 bytes; uncompressed DEX is
10,168,616 bytes. Exact hashes and before/after download estimates are recorded
in #79. ABBA baseline drift prevents a general startup-speed claim.
Read-only Play Console inspection found 93% optimization/obfuscation/shrinking
for existing beta12829; that older bundle is not proven equivalent to current
master. Current-candidate Console provenance and Play-signed upgrade remain open.

One-off visual run `47929190417` passed all seven groups on one API24 device:
calculators at 1.0/1.5 fonts in portrait/landscape, Settings at 1.0/1.5/2.0.
Retained normal-font production pairs confirm both calculators' EN/HE default
and dropdown geometry, card decoration and wrapping. System chrome and transient
scrollbars differ; these are not pixel-identical golden tests. Notification
Settings normal-font EN/HE pairs also match. Advanced Settings screenshots caught
the transition before the title/content settled, so its initial capture now
requires displayed content, the correct title, window focus and ended animation.
Those images require recapture. Matched large-font/landscape production
references are still required before claiming the complete #83/#84 visual gate.

API37 CI investigation (master `46269776284`, #213 `46272307538`):
Chat's keyboard assertion now reads live Compose bounds and host/window geometry
in one UI-thread turn and waits for the Compose root to match its resized host.
The full Send-height and above-IME/header assertions remain unchanged.
The drawer failure has OS evidence of `triggerBack=true` with the drawer still
open. Debug-only `ShellBack` logs identify whether the shell callback receives
that committed gesture and whether its close coroutine completes; this is
diagnostic instrumentation, not a claimed fix. Existing gesture assertions and
timeouts are unchanged.
The edge-back test now performs five mandatory open/gesture/close cycles, with
activity recreation between cycles, before asserting that Back exits the closed
drawer host. It fails on the first unsuccessful cycle. `ShellBack` records the
cycle, callback receipt and completion to distinguish OS delivery from a
cancelled/stalled close; a green run alone is not a root-cause diagnosis.

## Shared detection state (#80/#81)

Home, About, Privacy, Tools, Settings, Dispatch, Chat and Code Request use `DetectionStateEffect` to
observe `Mapp` only while resumed. Native menu rendering through
`DetectionControls` is optional for the Compose-only drawer/shell. Dispatch
exposes the same on/off accessibility state as the other detection buttons.
Each screen still owns click
feedback and its ad/WebView lifecycle. The listener unregisters on pause/disposal
and refreshes on resume, including changes made while paused.

`PrivacyScreenTest.detectionTracksPreferenceChangesWhileResumedAndAfterRecreation`
failed against the pre-extraction code on both API24 and API37 in run
`46627292206`: the toggle remained off after a while-resumed change to true.
Home's existing asynchronous-state test and About's pause/recreation test cover
the other callers. Existing permission-route, visual and memory tests remain
required; preference writes alone do not establish OS permission behavior.
`ToolsBackNavigationTest` covers Tools and the open Settings drawer across
paused preference changes; `DispatchIntegrationTest` covers live updates,
pause/resume and recreation.

Chat and Code Request's real AppCompat menus failed the external Stop regression
on API24 and API37 at `2b400d31` in run `46681340064`: persisted `Mapp` was false
while the menu remained checked. Both now use the same resumed effect, looking
up their current menu field on each update; menu creation still renders the
current preference. `NativeDetectionAssertions` covers Stop while resumed,
menu invalidation, activity recreation and changes while paused. The two
integration tests retain their screen-specific launch and offline setup.
`DetectionActions` shares the on/off icon semantics and adjacent Settings action
across Home, the information toolbar, Tools and Dispatch. Hosts retain their
toolbar geometry and callbacks; Settings retains its drawer row. Existing
per-host semantics, navigation, bilingual geometry and lifecycle tests remain
the acceptance checks; all eight hosts must pass before closing #81.

### Visual starting-window diagnostics

`MetronomeCallVisualTest` logs layout/frame readiness, dump duration and sample
count under `VisualWindowEvidence`. On a starting-window assertion failure it
logs the exact rejected window dump before the activity closes. The original
15-second deadline and both splash/animation predicates remain unchanged.
This diagnoses run `46704631979` job `142851337673`, whose lane-end dump could
not establish why the call-en-portrait assertion failed; a later pass alone
does not prove the original cause.

## Notification channel reuse (#82)

`NotificationChannels` registers the matching `Push` and `notWithWin` definitions
for Home and cold FCM/call entry points. The call receiver still skips an existing
channel; FCM and Home retain registration on entry. Installed IDs, Hebrew names,
groups and defaults are unchanged. `ActivationIntegrationTest` checks repeat
registration in reverse order, stored settings and literal channel metadata;
its cold-approval test still exercises the actual FCM publisher.

Run `46732477772` (API37 artifact `15536541282`) confirmed the old `runInBg`
entry-order drift: Home/detection created MIN with default sound metadata,
metronome created LOW with null sound, later detection could lower importance,
and registration cleared Home's description. The maintainer approved one
consistent silent channel. Home, detection and metronome now share LOW defaults,
null sound, no vibration/lights/badge and the retained description. Home no
longer prompts to force MIN. Both notifications explicitly request silence;
call alerts and the metronome audio engine are independent.

Existing channel IDs are not deleted/recreated, and Android retains existing
sound/user choices. Notification-level silence also covers older installed
channels. `MonitorLifecycleTest` checks the detection notification's silent
configuration alongside its real Stop action. Full #82 acceptance still needs
the new entry-order run and OS-user-customization verification; repeated
registration alone does not prove user-locked settings.

Dispatch `android-release-baseline.yml` with `channel_order_evidence=true` to
run `release-channel-orders.sh` on the existing API37 release emulator after
persistence checks. Each Home/detection/metronome-first sequence gets a real
uninstall/install, verified UID ownership, accepted offline onboarding state
and OS notification permission. The script checks that `runInBg` is absent
before entry, invokes the actual activity/listener/foreground-service entry
points, and retains full notification/service dumps after each step. It fails
on missing channels, notifications, listener unbinding or application crashes,
and now requires LOW, null sound, no vibration and a description after every
entry in every fresh-install order.
API24 records a skip because it has no channels. This is opt-in evidence, not
a new matrix lane. After the metronome-first sequence, it opens the actual
Android channel settings, turns off its sole enabled switch, and requires
blocked importance plus nonzero user-locked fields. It then opens Home and
restarts the metronome, observes foreground entry, and verifies registration
preserves that user choice. Missing or ambiguous switches fail rather than
clicking an arbitrary control. The Settings XML and notification/service dumps
are retained.

## Shared Settings bindings (#83)

`SettingsToggle` shares the ten immediate-save Boolean rows in Notifications
and Advanced. Each screen still supplies its existing observed snapshot,
persisted defaults, labels and top spacing; rendering remains `SettingsRow`.
The volume dialog keeps draft state and commits only on OK. Grouped sound,
ringtone and permission callbacks remain with their existing owner.
`settingsSwitch` shares native CKS switch construction between `SettingsRow`
and Tools settings. Both callers retain their existing layout parameters,
padding and checked-state updates; the Compose row owns interaction and
accessibility. Tools label sizing/accessibility and 59dp row geometry remain
separate until parity evidence establishes equivalence with `SettingsText`.

`NotificationSettingsTest` covers all defaults, writes, bilingual descriptions,
recreation and an external preference change followed by a click.
`AdvancedSettingsTest` retains dependent-row and dialog Cancel/recreation
checks; `SettingsTextGeometryTest` covers normal/large-font geometry. This is
the first #83 slice, not a claim that obsolete XML or other styles were cleaned
up, and removed source duplication is not a measured APK saving.

## Shared score controls (#84)

Apgar and Glasgow use `ScoreChoice` for the identical native spinner bridge
and `ScoreInfoCard` for their matching card decoration. Each screen supplies
its existing spinner theme/tag, options, saved choice state and score callback.
The adapter context and dropdown layout remain the same; `rememberUpdatedState`
keeps callbacks current. Card text and scrolling remain caller-owned.

Text bridges intentionally remain separate: Apgar uses float SP while Glasgow
rounds to native whole pixels. Score math, RGB/HSV animations, landscape and
large-font layout are feature-local. Existing Apgar/Glasgow instrumentation
tests select every localized option and verify recreation; additional
post-recreation selections check callbacks preserve the other restored fields.
EN/HE normal/large-font and landscape parity checks remain acceptance evidence.

The selector maps `ScoreControls.kt`, both score packages and their fragment
entry points to API37 `tools-ui`, Pulse's legacy audio test, and
`navigation-and-compatibility`, plus the platform baseline. Pulse's tool-switching
tests and navigation tests also open Apgar and verify its restored selection.
Selector self-tests verify those owners, both shared-symbol call sites and
unknown-file fallback. A PR that also changes the selector itself still selects
all canonical lanes under the global CI-file fallback.

The original #233 API24 call-regressions failure is separate from these
calculator consumers. In run `46844066761`, artifact `15592207332`, the popup
was created at `10:04:00.668`, requested finish at `10:04:01.668` and paused at
`10:04:01.765`. System-server logs report 3.002 seconds of ActivityManager lock
contention in `activityPaused`; launcher resume followed at `10:04:04.767`.
The test's three-second destruction deadline expired during that interval.
Destruction at `10:04:05.207` followed test cleanup and is not proof of natural
completion. The lock holder's underlying delay is unresolved; later passing
targeted tests do not explain it. #233 changes neither the popup timer nor the
call tests, and its shared score controls are not called by the popup.

## Release size baseline (#78)

Before seeding root-owned fixtures, startup, persistence and feature scripts
compare PackageManager's installed UID with the app-data directory owner using
`release-fixture-uid.sh`. A mismatch fails before writing data or launching;
package and directory evidence is retained. Run
`bash .github/scripts/release-fixture-uid.sh --self-test` for matching, stale and
missing UID cases.

Run `46681340303`, API24 artifact `15510325008`, showed why this is required:
PackageManager reported failure creating app data for UID10087, while the
fixture's directory belonged to UID10086. The subsequent app process ran as
UID10087 and Firebase Sessions crashed with EACCES; `am start -W` then timed
out. This is an invalid installation fixture, not evidence against R8 or
the native-menu fix. The guard does not repair directories, retry installs
or suppress application crash assertions.

### R8 candidate audit (#79)

The first narrowing candidate replaces global retention with four persisted Gson
types: `ContractionStore.Saved`, `ContractionEntry`, `ContractionAway`, and the
legacy `classes.Contraction`. Their unannotated field names are installed JSON
contracts; the saved list also requires its generic signature. Keep the classes
and fields for reflective construction/serialization, rather than the whole app.
`ContractionHistory` reads legacy native/RN JSON using explicit keys; its native
writer still reflects `Contraction`. Do not remove that writer's rule.

The #78 resolved `r8/configuration.txt` includes Gson 2.15 consumer rules for
adapters/annotations/TypeToken, Firebase component registrar constructors,
Android default XML onClick/native-method rules, and generated manifest/XML
entry-point rules. Activation/chat/vitals/dictionary use maps, scalar values and
explicit keys, not reflected app POJOs. No app-owned JNI, reflected class lookup
or custom Parcelable/Serializable model was found in the main source audit.
Removed rules for PDF `com.shockwave`, Gson example models and the absent app
`models` package have no current implementation/dependency to protect.
Global `-ignorewarnings` and historical warning suppressions are removed so the
release build must expose missing dependencies rather than silently accept them.

The first optimized candidate failed startup on the Room-backed WorkManager
initialization path: `WorkDatabase_Impl` survived, but its public constructor
appeared in R8's removal report. Room 2.2.5's class-only consumer rule is
supplemented with an explicit constructor keep for that generated implementation.
The API24/API37 release launch checks cover this before collecting timing samples.

Candidate acceptance requires optimized-release persistence/native-RN upgrade,
integration, call/listener/overlay, widget/tile/metronome, document and navigation
checks on API24/current-target/16-KB, with installed APK hashes and before/after
delivery measurements. Debug instrumentation and release JVM tests alone do not
exercise optimized DEX and cannot satisfy this gate.

The second #79 experiment enables non-final resource IDs, compile-time R classes
and optimized resource shrinking after Kotlin migration removed Java resource-ID
switches. The accepted first-pass APK is 8,585,685 bytes: compressed DEX is
5,343,747 bytes and resources are 2,582,554 bytes (including a 1,730,508-byte
resource table). SDK consumer rules remain intact; obfuscated package names
alone cannot identify the largest originating dependencies. No further savings
or compatibility claim is established until the release checks pass.

Release feature teardown revokes modern notification-listener grants through
`cmd notification disallow_listener` and verifies unbinding before uninstall.
Deleting only the legacy secure setting left an API37 listener authorized to
restart during package removal, causing an `Unknown package` startup crash.
The final crash-buffer assertion remains mandatory, including teardown.

For this comparison, the workflow builds accepted first-pass R8 commit
`11c20c6c69f9891f9d3c96bfe99dd238946f38a2` with the same build host/toolchain
(`comparison_ref` can override it on manual dispatch). Each API then measures
baseline/candidate/candidate/baseline on one emulator/runner. Each block is a
fresh install with the same fixture and compilation mode, one excluded warm-up
pair and five retained samples. ABBA order helps expose time/order effects;
these are planned experimental blocks, never retries after failure. A failed
block stops the comparison. All four reports, signed/unsigned hashes, device
identity and host CPU metadata are retained. Compare both baseline blocks before
attributing differences to R8; this still does not establish physical-device speed.
Root-injected fixtures copy the freshly installed app directory's SELinux label,
including its per-UID categories, and verify it before launch. `restorecon` alone
retained an earlier install's categories on API37 during the first ABBA runs.
Those runs cannot establish a controlled comparison: the app could not read the
fixture. Preserve their diagnostics but replace their timing evidence.

The release workflow also runs black-box contraction persistence checks using
the actual unsigned build outputs, signed together with one disposable key.
Rooted offline emulators seed native legacy JSON, RN legacy JSON and modern
`session.v1` fixtures. Each is exercised on the old release, upgraded in place
with `adb install -r` to the narrowed release, and cold-launched again; fresh
candidate imports are checked separately. The real recovery dialog must appear,
and a real pause must persist the original rows/origin plus all departure-anchor
fields. Legacy source and backup must match. This uses no debug app, app test
hooks or instrumentation-driven keep rules.

Artifacts include fixture results, exact installed APK hashes, preference
snapshots and UI dumps. SDK-free parser checks:
`ruby .github/scripts/release-persistence.rb --self-test`.
Offline activity entry checks cover Home, Settings, About, Privacy, Chat and
activation screens. Successful backend operations, call/listener/overlay,
widget/tile/metronome and document interactions remain separate acceptance work;
screen entry alone does not satisfy them.

The feature-check layer uses the same installed candidate to exercise both
OS-bound native/RN listener components with the existing offline call-source APK,
call notification payloads, overlay-service dispatch, popup/RN alias extras,
legacy widget start/notification-action stop, and SystemUI tile start/stop.
It seeds the existing hash-verified PDFs into the candidate's private cache and
opens BLS/ALS/pamphlet through the real drawer, requiring an accessible rendered
first page before exercising zoom controls and preserving screenshots.
Readiness polling never repeats an action after failure. Source-fixture APKs,
SDKs and PDFs are prepared on hosted runners, not downloaded locally.
These are black-box release smoke checks alongside the richer existing debug
regression suite; they do not simulate successful remote Firebase writes or
establish Play-signed upgrade compatibility.
On API37, `am stopservice` returns 255 even when it prints `Service stopped`
(`ActivityManagerShellCommand.runStopService` returns -1 for result 1).
The overlay check accepts that specific CLI result only with the success message
and a subsequent service dump proving teardown; other failures still stop the run.

`Android release baseline` measures `perf/` PRs and supports manual dispatch.
It uses the same pinned JDK/SDK and Gradle cache as CI, but builds the unchanged
minified/resource-shrunk release APK and AAB, plus release JVM tests and lint.
It requires no production signing credentials. Only the Crashlytics mapping-upload
task is excluded; R8 configuration and outputs are retained.

On an existing Android build environment, run
`bash .github/scripts/release-baseline.sh` with `RUNNER_TEMP` set to a scratch
directory. `ruby .github/scripts/release-size.rb --self-test` checks archive
accounting without an SDK. The workflow retains `release-baseline-<sha>` for
30 days: source/app-tree hashes, toolchain/build command, artifact hashes and
bytes, ZIP category/top-entry contributions, DEX package/reference reports,
resolved release dependencies, R8 outputs and bundletool device specs/results.

Compare like-for-like outputs: unsigned universal APK with unsigned universal APK,
and each device's split/download estimate with the same recorded spec. Split
packaging uses a disposable key. Package-file bytes and uncompressed payload
are reported separately from download estimates; neither is total installed
storage including ART/cache/user data. This size report does not claim startup
or navigation improvements; repeated runtime measurements are a separate #78 gate.

The workflow also measures the same unsigned APK with disposable signing on
offline API24 and API37/16-KB emulators. It seeds accepted onboarding state,
English/portrait/1.0 font and disabled detection, then records one excluded warm-up
pair and five Home/Settings pairs. Home is a force-stopped process launch with
retained data and warm filesystem cache; Settings is an explicit activity
transition from resumed Home, not a timed tap. `am start -W` TotalTime measures
launch/display, not full interactivity. Each destination must actually be resumed.
API26+ uses `speed` compilation, while API24 uses install-default; compare only
the same API, image and compilation mode before/after. Hosted-runner variance is
reported as individual samples, median, range, mean and population standard
deviation, without a brittle timing threshold.

`release-startup-api<api>-<sha>` retains timings, fixture conditions, device/APK
identity and logs for 30 days. Temporary signing keys, signed APKs, extracted
split packages and downloaded bundletool are removed after use; SDKs/emulators
exist only on disposable hosted runners. No production identity or backend access
is needed. Parser/statistics checks run with
`ruby .github/scripts/release-timings.rb --self-test` without an Android SDK.

Post-merge run `45517793016` passed 57/58 jobs. API37 `AboutMemoryTest`
failed because `ActivityScenario.state` throws during `RESTARTED`. Its three
return waits now read the lifecycle monitor on main, retaining the ten-second
bound and requiring `RESUMED`. Hosted validation is pending.

Run `43400543780` passed 56/58 jobs, including the preceding chat and warm-call
regressions. API24 About dropped injected Back with `no window focus`; both
About Back paths now wait for their actual target Activity's window focus.
API37 Hebrew Home retained the listener prompt after a coordinate-based decline;
the setup now waits for prompt focus and invokes its actual negative button,
checking its label and subsequent Home focus. Navigation, detection-state and
recreation assertions remain unchanged. Runtime verification is pending.

Run `43308094500` passed 56/58 jobs. API24 chat failed touch injection because
the automatically opening IME resized the editor after Espresso calculated its
coordinates; the video shows the field moving above the keyboard. The fixture
now waits for accessibility-window idleness before calculating the native tap.
API37 warm shade fallback asserted the previous case before the asynchronous
`onNewIntent` transaction completed; it now bounds the wait for delivery to the
existing popup before checking saved content, silent state and recreation.
Assertions remain intact; runtime validation of these changes is pending.

Run `43280369521` passed 57/58 jobs: both API recovery, call-regression and
Hebrew-pager jobs passed. API37 home/integrations timed out waiting for the chat
IME after recreation. The fixture used `IntegrationField`'s semantics click,
which only requests native focus; it now physically taps the native editor.
IME visibility, full-control geometry, retained draft and zero-write assertions
remain intact. This correction awaits runtime validation. The earlier API24
guest freeze remains intermittent, not proven eliminated by this passing run.

Run `43257434506` had 48 passed, three failed and seven unfinished jobs before
the next corrections. Both recovery-policy failures raced a real listener bind:
the fixture called main-thread-owned `CallRecovery` state from the instrumentation
thread. Its complete policy sequence now runs on the main thread, retaining all
assertions and revoking grants in cleanup. API24 Hebrew integrations stopped
during `ChatNameFieldAccessibilityTest`, before the pager test; guest output ended
at a kernel warning and subsequent ADB diagnostic captures were empty. Host-side
`-show-kernel` logging now preserves kernel output independently of ADB. This
freeze remains unresolved; no pager pass or complete-suite pass is claimed.

Run `43211894261` passed 56/58 jobs, including both API37 dispatch shards.
API24 Hebrew paging hit the bottom Send control; swipes now use the visible
top padding outside editable/button content, preserving all navigation checks.
API37 call repeats exposed production grouping: each call incorrectly carried
`FLAG_GROUP_SUMMARY`. Logs show `notification_summary_converted` and removal
of ID5023 before the later repeat (ID5025), without rate-limit shedding at that
failure. Individual calls now remain children of `Calls`, with an explicit
flag assertion alongside the existing count/body/source-action regression.
Runtime validation is pending; the separate cancel-before-notify burst-loss
risk remains unresolved.

Run `43180001381` passed 56/58 jobs. Listener/source, overlay, external audio and
metronome variants passed; both failures were dispatch integration assertions.
Home tests reset the shared device font scale to 1.0, contaminating the later
1.3-scale preview: cleanup now restores the incoming setting. Hebrew pager
gestures crossed editable form content and focused an input instead of paging;
the gesture now uses the bottom action area, retaining all tab/recreation
assertions. These corrections await runtime validation.

Superseded run `43168940596` was cancelled (12 passed, 5 failed, 41 cancelled),
not a completed suite. Monitor boot/update now waits for asynchronous status
delivery using its existing bounded await; logs showed enqueue at assertion time.
The harness now forwards its configured font scale to the dispatch preview's
effective-scale assertion. Hebrew pager navigation remains unresolved: the
recording shows the gesture focusing a form input and opening the IME rather
than changing tabs. Preserve that assertion pending gesture/input investigation.

Run `43168223822` passed 41/48 jobs, including monitor and overlay allowed/denied
on both APIs. API24 source setup timed out in `am start -W` before instrumentation:
the source Details Activity immediately finishes. Source broadcasts now explicitly
include stopped packages, avoiding that unnecessary Activity launch. API37 summary
fallback now uses a fresh ID: a malformed update to an already-valid source is
intentionally suppressed by the retained-content policy. Corrections await CI.

Run `ruby .github/scripts/check-test-assignments.rb` to inventory retained
instrumentation methods against the workflow's class/method/package selectors
and exclusions. CI fails on an unassigned method, unknown explicit selector,
unsupported test declaration or missing required permission/listener/overlay/
audio/API variant. `--self-test` checks selection boundaries and exclusions.
The build report includes `test-assignments.txt`. This is a static assignment
guard, not proof of execution: review JUnit skips and parameterized case results
before declaring complete coverage. Optional heap dumps and screenshot capture
switches are diagnostics, not additional functional test variants.

Migration-test review: retain `RemainingBridgeTest` (installed receiver/widget
actions and Stop semantics), `UpgradeEntryPointTest` (installed aliases and
notification payload routes), `StartupUpgradeTest` (cold-process legacy settings
conversion), and `MetronomeWidgetUpgradeTest` (retained widgets/data across install).
Their names reflect migration history, but their assertions protect ongoing
compatibility. None is retired merely because Java/RN implementation migration
was accepted. Historical production-APK upgrade acceptance remains separate.

Remaining-variant coverage schedules metronome/call visuals as eight named JUnit
parameters (two screens × two locales × two orientations) on each API. Explicit
`screen`, `language`, and `landscape` arguments still narrow manual parity runs.
API37 notification delivery has separate granted/denied installs, all metronome
control methods are selected, and Hebrew integration/Oxygen jobs complement the
existing defaults. The API33+ permission test is no longer scheduled on API24
where every method skipped; its grant/deny API37 jobs remain. These additions
need remote validation before claiming complete variant coverage.

External-audio jobs copy the existing 4.7-second `alert.mp3` to shared Music
storage, request MediaStore indexing, and select that external content URI using
the opt-in `externalAudioFixture` setup. API24/API37 then run the existing
decode, playback-position and alarm-stream assertions with `externalAudio=true`.
This covers external-storage dispatch, not the picker UI or physical audibility.
Manual selected-audio runs remain available without the fixture argument.
Remote validation is pending.

Fixture broadcasts use `FLAG_RECEIVER_FOREGROUND` so API24 boot broadcasts cannot
delay the source command past the listener assertion. Overlay failure checks await
the visible overlay and restored alarm volume rather than a fixed sleep. Privacy
recreation waits for focus/layout; Home navigation retains the destruction assertion
with a ten-second teardown bound. These synchronization fixes require hosted validation.

Listener/source and overlay coverage adds twelve isolated API24/API37 jobs:
native-only, RN-only and both OS listeners with the offline `atlow.mymadaadmin`
source APK; monitor controls/component grants; and separate overlay allowed/denied
states. The source APK is built before emulator boot and installed only after
guest network isolation. `listenerFixture` and `overlayFixture` apply OS grants
inside instrumentation, after its force-stop, and assert the resulting state.
The source fixture has no network permission. Real reboot/kill acceptance remains
separate from these callback/lifecycle checks. First runtime validation is pending.

Run `43105329820` passed 34/36 jobs, including calls, recovery and all eight
permission jobs. API37 navigation selected the unfocused Activity root while
the native add-word dialog was open; its field assertion now targets `isDialog()`.
API24 settings lost `system_server` to SIGSEGV in `android.display`/`memcpy`
(null destination, 720×1280×4-byte copy). Explicit SwiftShader did not eliminate
the recurring guest OS crash. Original streamed logs and artifacts are retained.
API24 now trials ANGLE/SwiftShader (`swangle`), already used by the AOSP
comparison. This is an unverified graphics mitigation; screenshots, videos,
assertions and the API24 jobs remain required, with no instrumentation retries.

Run `43086485490` was superseded by a push, with four permission jobs passing
(deny, dismiss, Settings and listener Settings) before cancellation. Its genuine
navigation failure checked Oxygen before the asynchronous host transaction was
installed. The visual test now uses the existing bounded shell-condition wait
before its fragment assertion and rotations, preserving failure diagnostics.
Runtime verification is pending; cancelled jobs are not test failures or passes.

Notification permission coverage uses eight separate API37 actual16KB jobs:
fresh-install grant/deny/dismiss/Settings routes, listener Settings grant/revoke,
detection cancellation after recreation, and metronome grant/deny playback.
Each job starts with a fresh emulator/install; permission-changing methods are
selected individually so pregrants cannot contaminate an ungranted route.
`PERMISSION_ROUTE` supplies the existing instrumentation `permissionRoute`
argument. These new jobs require remote runtime validation.

The `call-regressions` CI domain selects `CallAlertPlaybackTest`, `CallPopupComposeTest` and
`CallRouteTest` on API24 and API37 actual16KB emulators. `CallRecoveryTest`
runs in separate `call-recovery` jobs because listener revocation asynchronously
turns detection off and must not race the next routing fixture.
`CallAlertPlaybackTest` exercises real MediaPlayer setup, explicit completion/error
callbacks, missing-file failure, loop stop, replacement/stale callbacks, independent
players and volume restoration/clamping/opt-out. A separate real non-looping check
seeks near the end and requires natural completion without an error callback.
Neither check establishes physical audibility. Popup recreation/source-action cleanup
and overlay replacement/teardown remain covered by their existing owner tests.
The shared `CallAlertPlayback` retains the old per-owner alarm-volume snapshot:
overlapping overrides stopped out of order can restore an intermediate volume.
This extraction does not introduce global volume arbitration. Pulse's half-max
temporary override and Metronome's persisted, conditional restoration are distinct
policies; their existing shared PCM primitive remains `AudioGenerator`.
Optimized-release execution and physical audibility require separate evidence.
These offline checks cover popup/audio ownership, persisted recovery policy and
notification routing through the real app callback/receiver. Recovery grants and
revokes its own listener; route tests grant notification permission where needed.
They require no source APK. Real listener delivery, overlay lifecycle, fresh
notification-permission routes and MediaStore audio fixtures need separate jobs.
Run `43086318106` passed 24/26 jobs; both call jobs failed. Notification checks
now wait for replacement content as well as count, using one observed snapshot,
and count the fixture's untagged notifications rather than Android-generated
tagged aggregate summaries. API37 logs confirmed an aggregate summary alongside
the four retained notifications and a listener-setting change during Home's
test-call check. Runtime validation of these corrections is pending.

Run `43093518194` passed 24/28 jobs. API24 recovery and Google4KB Vitals passed
instrumentation but failed GitHub artifact uploads; API24 settings completed
instrumentation before the overall job timeout. API37 routing hit Android's
notification enqueue rate limit (logged rate 6.36825): replacement cancelled the
old notification and the OS shed the new one. Independent payload-variant checks
now wait one second between verified deliveries, preserving their content/source
assertions. This does not fix or validate burst delivery: loss under OS throttling
remains a production risk requiring separate resolution, not a fixture pass.

Graphics investigation: run `42926381398` captured API24 `system_server` crashing
in `android.display`/`memcpy`, and the API37 AOSP launcher waiting for its render
thread in `glGetProgramiv` over the emulator GLES pipe. CI now explicitly selects
SwiftShader on API24 (rather than automatic software-backend selection) and
ANGLE/SwiftShader on the AOSP comparison. This is a candidate mitigation requiring
runtime validation, not a confirmed app fix; original crash/ANR evidence is retained.

Use the [README toolchain](../README.md#development). These commands describe
reproduction, not a claim that every task or fixture has run on the current tree.
Keep build success, executed runtime checks, visual inspection and live-service
evidence distinct. Historical receipts remain in owning GitHub issues/PRs and
external archives; this guide does not duplicate their run chronology.

## Build and lint

```sh
JAVA_HOME="<JDK17>" ANDROID_HOME="<SDK37>" ./gradlew \
  :app:assembleDebug :app:assembleDebugAndroidTest \
  --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g'

./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease \
  --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g'

# Local optimized outputs; exclude the network mapping-upload task.
./gradlew :app:assembleRelease :app:bundleRelease \
  -x :app:uploadCrashlyticsMappingFileRelease \
  --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx4g'
```

Export the same `JAVA_HOME`/`ANDROID_HOME` for subsequent commands. A larger local
R8 heap can be supplied without changing project configuration. Release APKs are
unsigned; externally debug-signing a copy permits disposable-device smoke only.
It proves neither Play signing continuity nor production upgrade compatibility.

Tests use JUnit4.13.2, AndroidX runner1.7.0/ext-junit1.3.0, Espresso3.7.0,
Compose BOM2026.09.00 `ui-test-junit4`/debug `ui-test-manifest`, and test DataStore1.1.7.

Document checks include concurrent rendering/page counts and rejection of non-PDF
replacements before native parsing. Android 7's failed `PdfRenderer` constructor
leaves a finalizer that closes PDFium again; a shared renderer lock cannot protect
against that finalizer. The header check rejects non-PDF responses, not all malformed
PDFs. Validate these paths on API24 as well as API37. Information-toolbar checks
launch asynchronously because Privacy's animated offline WebView can prevent the
main-queue idle condition required by `ActivityScenario.launch`.

## CI build

Run `44723024913` passed every job on #187 at `74be8104` with the API24
ANGLE runtime. The separate #205 run `44713452194` failed its aggregate gate:
API37 listener-RN failed resolving the call-source fixture's Kotlin plugin before
instrumentation; API24 tools had a System UI boot crash
(`PhoneStatusBar.onStartedWakingUp` on a null reference), whose modal crash dialog
stole focus throughout the suite. Logs, screenshots and videos are preserved.
API24 settings separately failed the Hebrew contraction toggle after returning
from landscape. Its rotation helper now waits for a different, focused Activity
and system UI idleness before injecting the next tap; the existing history and
toggle assertions remain the regression check. This synchronization change
still requires hosted validation.

The build job also assembles the standalone call-source fixture before saving
its Gradle cache. Its separate plugin graph must be warmed explicitly; assembling
the main application alone did not cover the listener-RN setup dependencies.

`Android build` runs on pull requests (including forks) and pushes to `master`.
It uses Ubuntu 24.04, Temurin 17.0.17+10, Android command-line tools 16111833 (23.0),
platform `android-37.0`, build-tools 37.0.0 and the checked-in Gradle wrapper.
Reproduce its build after installing those tools:

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest \
  --no-daemon --build-cache '-Dorg.gradle.jvmargs=-Xmx3g'
```

Download both APKs from the run's `debug-apks-<SHA>` artifact
(retained two days). These are disposable debug-signed builds, not releases.

The Google Services plugin reads checked-in `apps/mymada/google-services.json` to generate
build resources; no Firebase credentials or GitHub secrets are supplied. Those
public client identifiers are **production-connected configuration**, not an offline
backend fixture. The build job only compiles/packages; the emulator jobs below run
instrumentation with network isolation. Apply the isolation rules
below before running downloaded APKs; demo ad IDs alone do not isolate Firebase.

The workflow has read-only repository access, does not persist checkout credentials,
and never uses `pull_request_target`. Only the build job saves the Gradle-managed
cache. Dependent emulator jobs restore it read-only, avoiding dozens of competing
cache writes and eviction of shared dependency entries. Gradle checks its restored
local cache first and downloads missing artifacts normally; no test is retried and
no failure is hidden by an offline/online retry. GitHub scopes PR caches to their
merge ref; default-branch caches are also readable by every PR. After merging cache
changes, seed that shared cache without emulators using
`gh workflow run android-build.yml --ref master -f cache_only=true`.
This still compiles the APKs and runs JVM tests/lint; it is not instrumentation
acceptance. Emulator concurrency is capped at six per workflow (not globally
across PRs), so validate stack updates in batches rather than starting nine full
matrices together. SDK/image downloads are separate from Gradle's cache and may
still fail independently. Gradle uses the runner's available CPU count
rather than the local two-worker limit. No signing keys, `gradle.properties` credentials, Android
user directory or configuration-cache encryption secrets are cached. Superseded
runs are cancelled. No Gradle tasks are excluded: release signing and Crashlytics
mapping-upload configuration remain unchanged; this workflow requests debug tasks only.
The next step runs `:app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease` with
`--continue --no-daemon --build-cache '-Dorg.gradle.jvmargs=-Xmx3g'`. Gradle's
`--continue` collects independent task failures; it does not turn them into success.
Tests and lint errors fail the job; existing lint warnings remain warnings (no new
baseline or blanket suppression). Emulator execution uses separate jobs below.

`mikepenz/action-junit-report` renders JUnit results and failure details in the job
summary and emits annotations without Checks API writes or PR comments, keeping
fork permissions read-only. Missing/malformed results or failed tests fail reporting.
The two-day `quality-reports-<SHA>` artifact contains JUnit XML, the browsable
Gradle test HTML report and native lint HTML/XML. Reports and built APKs upload even
after failures, but not cancellation; an early build failure may leave no reports.
Download/unzip the artifact and open `index.html` for tests or `lint-results-*.html`
for lint. Lint is not converted to JUnit. No live backend or emulator is used here.

### Affected emulator lanes

#### Verified shared UI consumers (#226)

`select-android-lanes.rb` maps known UI source files to activity consumers and
then to canonical lane cases. Every API, font and image variant of a selected
case is retained. The mapping includes tests that use an activity as a host,
not only tests named after that screen:

- `DetectionStateEffect`: Home, About, Privacy, Tools, Settings, Dispatch,
  Chat and Code Request (including the pending native-menu slice).
- `ScreenToolbar`/`DetectionActions`: About/Privacy plus Home, Tools/Settings
  and Dispatch; `ToolsWindow` serves both Tools and Settings.
- `NativeDetectionAssertions`: `ChatIntegrationTest` and
  `ActivationIntegrationTest`, including English and Hebrew package lanes.
- Root activity files use their own consumer mapping. Native Chat also retains
  the isolated chat-theme lane; navigation and API24/API37 platform smoke remain.

At #235, replaying the actual changed-file lists gave these selections
(historical counts, before #236 changed batch boundaries):

| Slice | Before | After |
| --- | ---: | ---: |
| #221 shared observer | 58 | 52 |
| #222 Tools/Settings/Dispatch observer | 58 | 52 |
| #224 native menus and assertion helper | 58 | 9 |
| #225 shared toolbar actions | 58 | 51 |
| Native-menu assertion helper alone | 58 | 6 |

The observer/action mappings remain deliberately broad: their hosts are used
by lifecycle, notification/listener permissions, overlays, navigation, widgets,
settings, documents and calculator tests. This is not a claim that those lanes
can be omitted just because the edit is small.

Run `ruby .github/scripts/select-android-lanes.rb --self-test` to check the four
representative diffs, mixed changes, both helper consumers, all current
activity-referencing test owners and known shared-symbol call sites. New
consumers outside the reviewed mapping fail this check and require a mapping
review. Unknown files/helpers, missing consumers, global resources/build/CI
changes, unavailable diffs and unknown lanes still select full coverage.

The existing stack-parent merge-base comparison, required gate, manual/weekly
full runs and single updating Mermaid comment are unchanged. Per-file causes
now name verified consumers; omitted lanes are never test passes. This selector
change itself remains a global CI change and therefore selects all lanes.

Every emulator lane checks boot health before instrumentation: completed boot,
running System UI/system_server, launcher focus, and no recorded crash/ANR in
those processes or the launcher. Readiness is bounded; an unhealthy boot fails
the job and retains `emulator-evidence/health/preflight/` plus normal diagnostics.
There are no automatic reboot or instrumentation retries. A postflight check
also rejects core-process crashes during otherwise passing tests.
On failure the harness saves broadcast/notification dumps; monitor timeouts log
their preference, notification and broadcast state before test cleanup alters it.
This classifies unhealthy boots; it does not fix Android 7's System UI wake race.

`.github/android-lanes.yml` is the canonical full inventory. PR and master builds select
emulator lanes with `.github/scripts/select-android-lanes.rb`, comparing the PR
head to its merge base with the target branch (including stacked PR targets).
Master compares the push event's `before` and `after` commits. Missing history,
new-branch and non-fast-forward pushes conservatively select the full inventory.
Renames include both paths; deleted files are included. Build, both JVM variants,
lint and the complete instrumentation-assignment check still run on every PR.

Feature-local Kotlin changes select their domain's test groups and configured
API/locale/permission variants. Code changes retain primary API37 `platform-alone`
smoke. API24 is selected only by explicit compatibility consumers or global
fallback, not automatically for every feature edit. Detailed settings/history, compatibility,
startup-upgrade and widget-reinstall coverage is affected-only.
Instrumentation-test changes select every routine lane owning the changed class plus
that baseline. Shared shell, settings, resources, manifest, build/CI files and
unrecognized paths select **all** lanes. Missing/empty diffs and newly unmapped
lanes also fall back to full coverage. Documentation-only changes omit emulators.

The beta-only `PreferenceMigrationTest` import fixtures were retired by maintainer
decision; current-version persistence and recovery coverage remains.

#### Current execution: reusable devices, primary coverage once (#236)

**A test group is not a GitHub job.** The current inventory has 52 selectable
groups packed into **at most six emulator machines**, not 52 boots. API37 is the
primary functional platform; every instrumentation method must have an API37
owner. API24 only retains the compatibility contracts below. Current full-plan
estimates are two API24 shards at 18 minutes and four API37 shards at 20–22
minutes, plus boot/tooling. These are packing estimates, not measured acceptance.

`android-shards.rb` deterministically packs by image using longest-estimated-group
first, targeting 20 minutes per machine with a hard six-machine cap. `seconds`
in the inventory accounts for measured larger groups plus invocation/reset cost;
the default is a provisional 120 seconds for focused groups. The 45-minute job
timeout bounds failures; group timeouts remain unchanged. Update estimates from
`group-result.json`, not emulator-action duration or queue time.

`run-android-shard.rb` runs each selected group once on the already-booted device.
Before subsequent groups, `reset-android-group.sh` uninstalls app, test APK and
call-source fixture (permissions, channels, jobs, data and pending intents),
removes external fixtures/video, clears listener grants, restores display/font/
rotation defaults and the observed boot-time navigation mode, then returns to the launcher. Every group has a
preflight/postflight health check. Core crash history is not cleared, devices
are not rebooted, and failures stop that shard without retrying or claiming
unexecuted groups passed. Staged upgrade/reinstall phases remain inside a group,
with no reset between phases.

Results and timing appear in the job log and summary after each group. JUnit,
screenshots, app files, thread dumps and video remain in separate
`emulator-evidence/groups/<group>/` directories; the shard uploads them even on
failure. The updating Mermaid comment now shows file → group → machine.
Outside-contributor approval requirements and the required aggregate gate remain.

| Legacy contract | Why another API is needed |
| --- | --- |
| Input, native text/dialog geometry, locale and navigation | Pre-28/35 font/insets, legacy locale attachment and pre-29 rotation/back behavior |
| Notification approval, popup/shade actions, listener binding, recovery | Pre-26 notifications/services and older PendingIntent/listener platform behavior |
| Allowed/denied overlays and monitor lifecycle | Legacy window type and service lifecycle versus modern foreground restrictions |
| External audio and sound permission explanation | Legacy storage permission versus API33 media permission |
| Pulse/metronome audio, notification/widget/tile controls | Real AudioTrack/service ownership and legacy OS entry points |
| Native DataStore counter, startup/widget reinstall | Old-runtime JNI, locale migration and installed component/state compatibility |

Removed legacy duplicates include full Home/About, document/privacy and visual
fixture suites, call filtering/rendering scenarios, bilingual sound settings,
activation acknowledgement/menu logic and the native-only/RN-only listener
combinations (both components are still exercised together on API24). Functional
coverage stays on API37. API24's baseline is only the JNI counter; its metronome
follow-up no longer repeats Home/Settings/calculator functionality. Historical
AOSP/4KB Vitals diagnostic images are no longer routine/full-RC jobs; 16KB JNI
runs on API37 and legacy JNI on API24.

Compared with the previous 59-group revision, method selections fall from 298
to 250, including **API24 91 → 45**. All 181 instrumentation methods retain primary
coverage. Manual, weekly and unknown-path fallback execute this reduced contract
inventory on reusable shards, rather than resurrecting duplicate API24 suites.

Local checks:
```sh
ruby .github/scripts/android-shards.rb --self-test
ruby .github/scripts/check-android-shard-runner.rb
ruby .github/scripts/check-test-assignments.rb
ruby .github/scripts/select-android-lanes.rb --self-test
ruby .github/scripts/render-lane-comment.rb --self-test
shellcheck .github/scripts/reset-android-group.sh .github/scripts/emulator-smoke.sh
```
The runner check verifies group ordering, environment isolation, evidence before
reset, per-group reporting and stop-on-failure. Hosted multi-group reset/state
validation and full-run timing are required before acceptance.

First reusable-shard run `47912264256`: build/JVM/lint and four shards passed,
including both API24 shards. API37 overlay failure exposed reset incorrectly
forcing three-button navigation; its isolated passing reference used gestures.
Reset now snapshots/restores the actual boot mode, with a fake-device regression.
The Hebrew chat capture saved a blank Android starting window; logcat recorded
`SPLASHSCREEN_EXIT_ANIM` timeout. Chat now uses the existing bounded starting-window
readiness check before screenshots, and saves the image before the unchanged
status-color assertion. Failed artifacts `16103070561` and `16101957733` are
retained under `evidence/ci-inspections/reusable-shards-failures`.

#### Historical batch iterations (superseded by reusable shards above)

Coverage categories are not giant CI jobs. The tools package no longer runs as
one broad suite on both APIs. Functional UI tests run on API37 in these batches:

| Batch | Contract |
| --- | --- |
| `tools-ui` | Apgar/Glasgow, Oxygen, Pulse, Dictionary and shared Android helpers |
| `oxygen-hebrew` | Explicit Hebrew Oxygen interaction and recreation |
| `vitals-alone` | Vitals EN/HE functionality and caption/tint assertions |

API24 `legacy-ui` runs only `VitalsScreenTest#captionAndTintMetrics` and
`SharedHelpersTest#xmlInputConstructorsAndStaticBridgesRetainBehavior`.
API24 `pulse-audio-compatibility` retains only
`PulseScreenTest#timerAndSingleBeepSurviveSwitchingToolsAndRecreatingTheOtherTool`.
The existing navigation suite covers representative restored spinner state on
both APIs. Vitals AOSP/Google-4KB probes retain only `captionAndTintMetrics`,
not duplicate EN/HE functional suites. Full sweeps run these same justified
contracts, not resurrect exhaustive legacy calculator suites.

Apgar/Glasgow scoring, Pulse count/deadline rules, Vitals range validation and
Oxygen formula/input boundaries now run as Kotlin JVM tests in `apps/mymada/src/test`.
Their assertions are retained; instrumentation keeps Android UI and lifecycle
checks. A JVM-test-only diff needs build/unit/lint checks, not an emulator.

The revised inventory has **59 canonical entries**, down from the initial 70
(58 before #236). Measured short primary batches are combined below; focused
API24 contracts remain. A full run is not claimed cheaper until hosted
setup/runner timings confirm it. Known-path changes select only affected
batches plus API24/API37 baseline smoke; global/unknown paths retain all entries.

The initial ceiling remains six concurrent emulator jobs per workflow. Measure
time to the first relevant result, queue/setup/test times, runner minutes and
peak memory before tuning it. Aim for roughly 5–10 minutes of instrumentation
per batch, not an unverified end-to-end promise. Each completed batch publishes
its own results before the aggregate gate completes.

The first 70-batch run (`47702651178`) used 913.5 allocated emulator-job minutes,
versus 798.2 in baseline `47645519586` (+14.4%; two new-run failures mean this is
not a successful equal-coverage comparison). Do not accept the split as a saving.
The scores job finished Gradle at 22:50:23 and started emulator termination at
22:50:35, but did not reach artifact upload until 23:07. The watchdog subshell
was killed while its child `sleep` retained the Actions output pipe. A local
three-second reproduction confirmed that cancellation still waited three seconds.
The watchdog now traps termination and kills/reaps its sleeper; the runnable
`check-emulator-watchdog.rb` verifies both prompt pipe closure and preserved
timeout diagnostics. Hosted timing verification remains.

JUnit testcase times from that run justify consolidating compatible batches:

| Consolidated batch | Previous batches | Sum of measured testcase time |
| --- | --- | --- |
| `tools-ui` | scores, Oxygen, Pulse, dictionary/helpers | 216.1s |
| `settings-and-history` | Settings UI, history/store/navigation, recovery | 191.9s |
| `home-and-integrations` API37 | Home, About/memory, activation, chat, dispatch | 347.2s |
| `integrations-hebrew` | activation, chat, dispatch Hebrew UI | 111.5s |

These sums exclude runner setup and do not guarantee identical combined runtime
or ordering behavior. All 181 method/API/image/font/language/state contracts were
compared before and after consolidation; none were removed. Evidence is retained
under `evidence/ci-inspections/pr237-batch-timings`.

Baseline run `47645519586` took 22m16s (API24) and 22m49s (API37) for the old
tools jobs, versus 12m46s for API37 Hebrew Oxygen and 12m34s for isolated Vitals.
Their emulator-action steps took 20m59s, 21m31s, 11m29s and 11m26s respectively.
These step times include image/boot/setup and collection, not only instrumentation;
new-batch runtime and queue/runner-minute comparisons still require hosted evidence.

#### Settings, integrations and navigation follow-up

The first API24 `integrations-legacy-input` run (`47702651178`, artifact
`16010102294`) passed both Hebrew chat tests, then timed out before all three
field-test bodies. Logs show 2,070 generic `ComponentActivity` creations:
the global locale observer repeatedly recreated a host without localized context.
Both generic Compose-rule consumers now use debug-only
`LocalizedComposeTestActivity`, which attaches `LocalHelper` like production
activities. Its verified consumers are `IntegrationFieldErrorTest` and
`ChatDialogGeometryTest`; selector regressions cover both. A retained EN/HE
recreation test checks the host's actual resource locale on API24/API37.
This is a test-host fix; the global observer's behavior for non-localized SDK
activities remains a separate production audit. Hosted fix validation is pending.

API37 Settings UI, history/store/navigation, and recovery share the measured-small
`settings-and-history` batch. API24
`legacy-settings` selects native text/choice metrics, delay-field and error-caption
geometry, slider styling, day/night title metrics, and recovery/delete alert width.
The two extracted EN/HE geometry methods reuse the original assertions; the full
primary behavior tests still call those assertions.

The initial API24 `legacy-settings` failure (artifact `16012789821`) was an
uninitialized fixture: Espresso found Settings' "We need permission!" overlay
prompt instead of the delay input. `AdvancedSettingsTest` now explicitly grants
and verifies overlay access before each UI test; the invalid-delay test also
initializes its `killS` prerequisite. Permission-denial contracts remain in their
dedicated lanes. Hosted validation of this fixture fix is pending.

Primary integrations and Home/About share `home-and-integrations` on API37;
localized integration UI shares `integrations-hebrew`. API24
retains native input/IME/focus/accessibility checks, cold notification approval,
activation acknowledgement/recreation, and detection-menu lifecycle checks.
Home/About retain asynchronous detection, native prompt sizing and insets checks.
SDK/business flows and exhaustive localized functional tests have API37 owners.

Legacy navigation explicitly selects native spinner/fragment restoration,
locale recreation, landscape/back, theme/insets, installed entry points and
native bridges. The API29+ edge-gesture method stays on API37: its early return
on API24 is not compatibility evidence.

Host-consumer mappings and regression checks follow the relocated tests, including
Medical integration's Dictionary/Vitals consumers. Assignment checks pin the
extracted legacy metrics, lifecycle routes and representative Hebrew UI variants.
These changes have local inventory/selector validation; Android compilation and
runtime validation remain required before acceptance.

Document coverage, intermediate-API probes, batching measured from runtimes and
diagnostic cadence remain open under #236. These slices are not issue completion.

Weekly Monday runs and manual dispatch run the full inventory:

```sh
gh workflow run android-build.yml --ref <branch> -f cache_only=false
ruby .github/scripts/select-android-lanes.rb --self-test
printf '%s\0' apps/mymada/src/main/java/atlow/chemi/mymada/oxygen/OxygenCalculation.kt \
  | ruby .github/scripts/select-android-lanes.rb --paths
```

The selector writes `lane-selection.json` (also retained for seven days in CI)
and a job summary listing selected/omitted lanes, diff SHAs, paths and the reason.
The report also records each file's lane-selection causes. After a PR run completes,
`android-lane-comment.yml` creates or updates one Mermaid comment showing files,
detailed lanes, the independent smoke baseline and full-suite fallbacks.
It rejects superseded heads and closed PRs. Its write token stays in a separate
`workflow_run` job that runs trusted default-branch code; PR code is not executed
there. This publisher becomes active once its workflow lands on the default branch.
Oversized graphs link to the complete mapping artifact instead.

#### Finding selection reports and failure videos

Open the PR's **Android build** run from its Checks tab. The run summary lists
selected and omitted lanes; download `lane-selection-<sha>` for the JSON mapping
of files to lanes. The single Mermaid PR comment updates after the run completes.
It describes selection, not test success; use the linked run for results.
Later commits update the same comment rather than adding another. Check its
commit SHA: superseded runs cannot replace a newer head's selection report.

All lanes use the existing `leaveApksInstalledAfterRun` Gradle option so
post-test uninstall does not erase screenshots before collection. The hosted
emulator is disposable; staged upgrade lanes retain their replace-install flow.
The existing instrumentation `capture=true` option enables opt-in Settings,
calculator and dictionary screenshots, including their existing draw/idle waits.
Successful and failed lanes retain test-written internal and external app files
under `emulator-evidence/app-files/` and `app-external-files/`. Settings tests
write PNGs to internal files; other visual tests use external files. Inspect
the two `*-pull.log` files and `capture.log` if a directory is missing (for
example, a preflight failure before app installation). Artifact collection
preserves the original test exit status; a green lane alone does not establish
that screenshots were retrieved or manually reviewed.

For a failed lane, download its `emulator-api<api>-<case>-<sha>` artifact from
the run's **Artifacts** section (GitHub sign-in required). Extract it and play
`emulator-evidence/ci-video/segment-0.mp4`, then subsequent numbered segments.
Recordings rotate every two minutes; correlate `test-progress.txt` and the
JUnit results under `emulator-evidence/results/` with the lane's test selectors.
`build-device.txt` records the source revision, device and APK hashes.
If no recording was recovered, inspect `capture.log` and `recorder.log`;
a missing video must not be mistaken for a passing or unexecuted test.

Emulator artifacts expire after two days; selection reports after seven.
Preserve needed incident evidence before expiry. Documentation-only PRs still
run build/JVM/lint and must pass `Android CI`, but intentionally have no emulator
artifacts or videos.

Backend-only changes (`services/backend/**`, root pnpm manifests/lockfile, or
`.github/workflows/backend.yml`, optionally with documentation) skip Android
build/JVM/lint and emulator jobs. The lightweight plan must succeed and explicitly
report `android_required=false`; `Android CI` then accepts only those expected
skips. Mixed app/shared/unknown changes, unavailable diffs and manual/scheduled
full sweeps retain Android checks. The backend has independent tsrs/build/runtime
checks in `.github/workflows/backend.yml`.

The default branch's **Main branch** ruleset requires `Android CI` from the
GitHub Actions app. Existing review and bypass settings remain in force.
Do not bypass a failed check: diagnose it and preserve its evidence first.
Omitted lanes are not test passes; affected-only green is not full-stack or release
acceptance. `cache_only=true` is explicitly a cache warm, not test acceptance.
`Android CI` is the stable aggregate check: build failure, any selected-lane
failure/cancellation, or unexpected skipping fails it. Configure that required
check only after hosted pass/failure/skip behavior is verified under #101.
The selector's local checks cover those gate outcomes, rename/deletion paths,
moving PR bases, safe fallback and retained variants; hosted verification is
still pending.

## CI emulator smoke

After build/tests/lint pass, two disposable Linux runners exercise API24 and API37
Google APIs x86_64 images (Pixel 2 profile, 720×1280 at 320dpi, 2GB RAM,
requested 2GB userdata). Emulator
versions may enforce a larger userdata minimum: the disposable runner removes unused
preinstalled NDK/.NET tools and requires 10GiB free after image installation, before
boot. API24 uses font scale1.0; API37 uses1.3
and the `37.0;google_apis_ps16k` image, with a required `PAGE_SIZE=16384` check.
With `TEST_CLASSES` unset, the script runs all discovered instrumentation tests with
their default arguments. The original three-test smoke selector is removed.
Tests needing external audio or staged upgrade setup may
fail or skip until those prerequisites are supplied; report those separately from
application regressions. Discovery does not exercise every argument-dependent route,
and an instrumentation crash can leave later tests unexecuted.

The current diagnostic matrix narrows the next run to API24 PlatformSmoke alone vs.
after the metronome classes, and fresh API37 runners for Audio, ChatDialogGeometry
and VitalsScreen. `TEST_CLASSES` records the exact selectors in each artifact;
focused invocations have a10-minute timeout. This compares fresh state with the
failed full-suite baseline; it is not full-suite coverage or automatic retries.
Dedicated StartupUpgrade jobs invoke `seed`, force-stop the app, then invoke
`verify` in a new test process. AGP retains the APKs/data and uses replace-install
for these phases; each phase's JUnit results are preserved separately. This tests
cold-start migration of the seeded RN preferences, not a Play-signed APK upgrade.
Widget reinstall jobs similarly run `createFixture` before `verifyFixture`, with
replace-install between phases. The same debug APK validates binding retention
across reinstall; historical pre-controls-to-current upgrade acceptance is separate.
AGP9.5 passes `android-test.apk-install-options[emulator-5554]`, but engine1.0.8
reads the unqualified `android-test.apk-install-options`. Staged jobs also supply
that worker property explicitly so API24 receives `-r`. Remove the workaround when
the AGP/engine property contract is fixed. Per-phase commands and verbose installer
logs are retained. Widget host views attach to the Activity content frame rather
than the fragment-only navigation container.

`.github/scripts/emulator-smoke.sh isolate` runs before emulator boot: emulator
processes use a dedicated group whose non-loopback IPv4/IPv6 traffic is rejected
by the host firewall. Android OUTPUT rules are also installed and checked before
app installation. The Gradle process retains dependency-download access. Never run
the isolation setup on a shared machine; it wraps the SDK emulator executable and
is intended only for the disposable GitHub runner.

Animations/spellchecking are disabled, rotation is portrait and font scale explicit;
tests select their own locales. The test command times out after sixty minutes without
automatic retries. APKs are built before boot; Gradle uses one worker and a 2GB heap
while the emulator runs to reduce resource contention. Gradle owns app installation.
The smoke script selects the built-in test platform for every shard and passes
the global `android-test.apk-install-options` property via
`JAVA_TOOL_OPTIONS` to its worker JVMs. AGP9.5 sends device-qualified options, but
engine1.0.8 reads the global key; `connectedDebugAndroidTest` is not a Gradle `Test`
task. Verify `--no-streaming` in the logged `Installing with command:` lines, not
just in JVM arguments. Remove this bridge when AGP and the engine agree on the key.
Two-minute screenrecord segments start before instrumentation;
on failure, finalized MP4s, a screenshot and Android ANR traces join the logcat ring buffers, package/activity
state, selectors, SHA256 APK identities, source SHA and device facts in the two-day
`emulator-api<API>-<SHA>` artifact. JUnit XML and HTML results are retained on pass
and failure and reported through the same read-only JUnit action. Recorder failures
are logged and do not replace the original test exit status. Runner termination or
loss of ADB can prevent final capture; cancelled runs do not claim passing results.
Individual ADB diagnostic commands are bounded to30 seconds; live TestRunner logs
retain test progress even when instrumentation never produces JUnit XML.
Graphics use the emulator's supported `-gpu software` selection rather than the
deprecated `swiftshader_indirect` backend. Native tombstones accompany ANR traces
on failure to distinguish system-process crashes from application assertions.
API37 now tests explicit `-gpu swiftshader`, following Android's slow-emulator
troubleshooting guidance, rather than automatic software-backend selection.
`-accel on` requires working KVM. Host vmstat samples cover boot; memory/CPU
pressure and window diagnostics accompany results. Although the AVD requests
2GB RAM, current API37 images raise it to 4GB at startup; use logs for actual RAM.
SDK setup uses the pinned action to download tools, then a shell pipeline for
license answers: an early sdkmanager exit cannot crash Node with `EPIPE`, and a
failed sdkmanager command still fails the job.
The Vitals diagnostic preserves cold-boot logcat and performs one warm reboot
before instrumentation to distinguish first-boot initialization pressure. Host
network isolation survives reboot; guest firewall rules are installed afterward.
A fresh System UI ANR fails setup instead of producing misleading focus failures.
APKs are assembled before boot; the harness does not repeat the standalone
assemble invocation after boot. Public run `42534397767` still showed a Google16KB
KeyguardService ANR (SystemUI main thread: 0.58s executing, 20.68s scheduler wait),
so public runners/SwiftShader alone are not yet a verified boot-stability fix.
Failure cleanup requests an ART thread dump with SIGQUIT when the target process
still exists, including test timeouts that never produce an OS ANR. Process state
and the existing ANR directory/logcat evidence accompany that request.
A phase watchdog also captures ART traces/logcat 30 seconds before the test
deadline, before Gradle can terminate instrumentation. It is cancelled when the
phase finishes and does not retry tests or change their timeout/result.
This is a boot experiment, not a retry of failed tests or full-suite acceptance.
An additional Vitals job uses the API37 AOSP `default` image without bundled
Google services, with the same screen, memory, font scale and test selectors.
Its observed page size is recorded; it does not replace the required 16KB image.
This compares image configurations, not Google services independently of page size.
A third Vitals job uses API37 `google_apis` and asserts a 4096-byte page size.
Together these jobs compare AOSP 4KB, Google-services 4KB and Google-services 16KB
with identical test selectors, display settings and warm-boot preparation.

Boot/image provisioning logs live in the emulator action step. Device evidence
records actual page size when `getconf` exists; an image name alone does not prove
16KB runtime support. Physical audio/OEM checks and actual-PDF fixture distribution are
outside this initial smoke slice; their existing #99 requirements remain open.

## Isolate an owned emulator and select a test

Use an exclusively owned disposable rootable API24+ emulator. Establish host-side
network isolation before starting it and retain that protection over guest restarts.
Reject both guest IP families before any app launch; Wi-Fi/data toggles alone do
not reliably block SDK traffic. No production writes, SMS approval or actual FCM
sends are part of these local checks.

```sh
export SERIAL="<owned-emulator-serial>"
adb -s "$SERIAL" root
adb -s "$SERIAL" wait-for-device
adb -s "$SERIAL" shell 'iptables -I OUTPUT ! -o lo -j REJECT; ip6tables -I OUTPUT ! -o lo -j REJECT'
adb -s "$SERIAL" shell svc wifi disable
adb -s "$SERIAL" shell svc data disable
adb -s "$SERIAL" shell iptables -S OUTPUT
adb -s "$SERIAL" shell ip6tables -S OUTPUT
adb -s "$SERIAL" install -r apps/mymada/build/outputs/apk/debug/app-debug.apk
adb -s "$SERIAL" install -r apps/mymada/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

adb -s "$SERIAL" shell am instrument -w -r --no-window-animation \
  -e class atlow.chemi.mymada.ToolsBackNavigationTest,atlow.chemi.mymada.settings.SettingsNavigationTest \
  atlow.chemi.mymada.debug.test/androidx.test.runner.AndroidJUnitRunner
```

Use a fully qualified class or `Class#method`, not the full connected suite to
select one check. Shell suites exercise drawer/navigation; child tests entering
`displayFragment` are not equivalent. Shell tags are `shell-navigation`,
`shell-detection`, `shell-destination-<resource ID>` and `shell-action-<resource ID>`.
`--no-window-animation` avoids known API37 invisible Dim Layer touch interference;
it does not establish animated-window visual acceptance. Do not compensate with
application sleeps or relaxed assertions. Use each suite's own locale/fixture args.

For launch-only smoke after isolation/install:

```sh
adb -s "$SERIAL" shell am start -W -n atlow.chemi.mymada.debug/atlow.chemi.mymada.HomePage
```

Record source/artifact identity and restore original APKs, app data, permissions,
locale, font/animation settings and isolation after shared-fixture use. Keep failed
attempts distinct. Existing SHA-verified hardlinked archives are immutable: write
fresh filenames or atomically replace new working outputs, never edit archive
inodes in place. Avoid full AVD copies and remove transient rollback snapshots
after verified restoration.

## Local client fixtures and their limits

Existing injection seams drive real client models; no Firebase Emulator Suite,
new dependencies or release mock toggle is required. Install mocks **before** the
operation. Keep host/guest isolation even when callbacks are fake.

| Production boundary | Existing local substitute |
| --- | --- |
| Database activation/code writes | `ActivationBackend`, controlled token/request/activation Tasks |
| Database chat/listeners/writes | `ChatBackend`, controlled identity/listener/send/name Tasks |
| Firestore dictionary | `DictionarySource` snapshot/submission callbacks |
| Database Vitals | `remoteVitalRange` parsing and `VitalsScreen` range-state input; SDK listener mapping is separate |
| Storage documents | `DocumentStore.load(download=...)`, local actual PDFs and retained authorized download evidence |
| FCM | Fake token Tasks and local Intent/routing checks, not push delivery |
| Ads | `HomeActions` initialization/load function parameters and fake interstitial callbacks; SDK defaults remain unchanged |

There are no repository Firebase emulator/security-rule files. Fake completion
does not establish server acknowledgment, deployed rules, token provisioning,
persistence across queued-write process death, authorization, moderation or FCM
delivery. Pinned chat identity does not prove token-to-conversation server mapping.
Backend messages/SeenByAdmin are not a local unread counter to seed.

`FirebaseClientLocalAcceptanceTest` uses TaskCompletionSource for token failure/
retry, acknowledgment-gated identity, typed user/admin/WhatsApp/seen events,
malformed-event rejection, pending duplicate suppression/recreation, rejected-send
draft retention, retry acknowledgment and listener cleanup. Existing
`ActivationContractTest`/`ActivationIntegrationTest` and
`ChatContractTest`/`ChatIntegrationTest` cover related deferred-Task protocols.

**Chat visual limitation:** passing client state/semantics does not prove that
the error window disappeared. An independent ADB capture and WindowManager dump
confirmed a visible API24 **EXITING dialog surface**, not a cached bitmap, at the
retry acknowledgment frame. Those images are excluded from visual-dismissal
acceptance. The originating lifecycle/window-removal cause remains unproved;
the proposed wait-before-recreation hypothesis is not a verified fix. State PASS
remains valid within its scope. No further patch/rerun is implied by this guide.

Medical local fixtures distinguish Vitals parsing/rebinding from actual SDK
delivery, and Dictionary fake pending/rejection/retry/success from backend outcomes.
Test-ad IDs and local navigation callbacks do not prove ad delivery, impressions
or uploaded Analytics/Crashlytics/Performance events. End-to-end checks require
separately authorized nonproduction services/accounts; checked-in configuration
does not authorize production use or require a new manual-phone matrix.

## Privacy and document content

CI runs `.github/scripts/download-test-fixtures.sh` on the host before builds and
emulator boot. Five public fixtures (three PDFs and both policies) are mirrored in
the GitHub `ci-fixtures-v1` release; CI never downloads them from Firebase. Existing
files are used only after their pinned SHA256 values match. Missing/corrupt files
are downloaded to temporary files, verified, then replaced; changed/error responses
fail setup. The build job shares the verified files through a two-day GitHub artifact
with emulator jobs, which recheck the hashes without downloading from the mirror.
Run `bash .github/scripts/download-test-fixtures-test.sh /absolute/fixture/directory`
to verify corrupt-response rejection and the network-free cache path. The
ignored `apps/mymada/src/androidTest/assets/ci-fixtures/` directory is packaged only in the
test APK. `retainedFixture` copies these to the app's external test files when no
local fixture exists. No production application asset or emulator networking is
added. The policy hashes match the previously accepted authentic fixtures.
Dedicated API24/API37 document-policy jobs exercise this path.

Synthetic `PrivacyScreenTest#localLoadedPolicyScrollsAndNavigatesWithinTheRealHost`
has **no external-file prerequisite**. It exercises real PrivacyActivity/WebView
scrolling, local navigation, offline error and recreation using synthetic HTML.

`PrivacyScreenTest#languageChangeDiscardsOldPolicyHistoryButSameLocaleRecreationRetainsIt`
checks English → Hebrew → English through Settings. A local history entry survives
same-language recreation but is discarded after a language change (#267).
The replacement must be the selected policy URL or its localized offline page.

Authentic `retainedAuthenticPoliciesRenderAndScrollInBothLocales` requires exact
retained EN/HE HTML; its SHA checks reject substitutes. Obtain the authorized
`policy-en.html` and `policy-he.html` from the retained authentic-content fixture,
not a newly fetched or edited substitute. Keep the emulator externally REJECTed:

```sh
export POLICY_FIXTURES="<directory-with-retained-exact-policy-files>"
adb -s "$SERIAL" shell mkdir -p /sdcard/Android/data/atlow.chemi.mymada.debug/files/
adb -s "$SERIAL" push "$POLICY_FIXTURES/policy-en.html" /sdcard/Android/data/atlow.chemi.mymada.debug/files/policy-en.html
adb -s "$SERIAL" push "$POLICY_FIXTURES/policy-he.html" /sdcard/Android/data/atlow.chemi.mymada.debug/files/policy-he.html
adb -s "$SERIAL" shell am instrument -w -r \
  -e class atlow.chemi.mymada.privacy.PrivacyScreenTest#retainedAuthenticPoliciesRenderAndScrollInBothLocales \
  atlow.chemi.mymada.debug.test/androidx.test.runner.AndroidJUnitRunner
```

The retained content has successful host HTTP200/exact-byte evidence and actual
offline WebView EN/HE rendering/scrolling. This is distinct from device-online
transport and third-party CSS/font delivery. Build success alone proves neither.
The accepted historical Privacy/communications reference gaps stay disposed;
unknown old loading behavior does not invalidate the current indicator or reopen
completed fixes.

`DocumentsTest` actual-object checks require read-only actual files under
`/sdcard/Android/data/atlow.chemi.mymada.debug/files/live-documents/` and fail if
absent. Retained BLS/ALS/Kuntres files have 137/290/30 pages and cover first/middle/
last, offline rendering and zoom/pan; authorized actual Android Storage download
evidence is separate and need not be repeated merely because docs move. Do not
commit PDFs, tokens or authenticated responses. Rendering compatibility is not
 live SDK transport. Deferred viewer work is tracked in
[#145](https://github.com/atlowChemi/MyMada/issues/145).

## Focused fixture requirements

Dispatch pager gestures start/end at the inner quarter points, outside system Back
gesture edges. Run `42539403774` recorded a return-to-home Back navigation during
the old reverse swipe; tab-selection and recreation assertions remain required.
Firebase local-error assertions explicitly select the native dialog root. Home's
dispatch-choice test invokes the real dialog button on the main thread, avoiding
Espresso's post-click Compose-idle wait after navigation to the native lock screen;
the destination monitor, focus and actual Back-navigation checks remain intact.
The real offline document-artwork check uses main-thread callbacks and WebView's
visual-state callback rather than idle waits while `err.html` continuously animates
its ECG bar. The production animation remains enabled, including on API24.
Run `42580327819` captured the remaining API24 hang in `ActivityScenario.close()`:
its pre-close idle wait runs while the error artwork still animates. After the
artwork capture, the test finishes the Activity on main so Compose releases the
WebView before scenario teardown waits for idle.
Run `42584103354` attempt 2 completed all seven API24 document tests, including
the offline-artwork check in about 65 seconds. The combined job still timed out:
its ART trace now points to `PrivacyScreenTest.verifyScreen` calling
`ActivityScenario.onActivity`, and retained-policy loading also failed.
The same run exposed About's return-state query racing the intermediate RESTARTED
stage. About lifecycle assertions now sample on main between lifecycle transactions;
the requested state and timeout remain unchanged. Run `42590403416` showed that
`ActivityScenario.state` itself waits for idle and rejects main-thread access.
The corrected assertions query `ActivityLifecycleMonitor` on main for the exact
Activity instance (captured after recreation), including its DESTROYED stage.
Dictionary native dialog buttons, editors and caption assertions explicitly select
the dialog root after that run selected an unfocused base Activity window instead.
Both corrections await emulator verification.
Run `42599045842` verified About on both APIs and both tools/dictionary jobs.
Its Privacy trace still blocked inside `waitForBody`'s `onActivity` idle wait.
Privacy now tracks the current Activity across recreation, performs WebView reads
directly on main, waits for lifecycle stages, and finishes before scenario cleanup.
JavaScript body strings are JSON-decoded before matching, including escaped Hebrew.
The real animated artwork and all body/viewport assertions remain enabled.
That run also found the chat name dialog without window focus and Home's scrolled
contact node reporting not displayed before a later bounds query showed it inside
the viewport. Bounded focus/display waits now precede those assertions. These are
synchronization candidates awaiting verification, not accepted parity fixes.
The separate API24 Home prompt teardown failure remains unresolved.
Inspection of `42599045842` narrows that teardown failure: AndroidX launches
`EmptyActivity`, Home pauses at 10:36:09.816, and its finish request follows at
10:36:09.873. Home is not destroyed until the next Activity launch at
10:36:59.248, after the teardown deadline. The prompt-metrics test now finishes
the resumed Home directly and requires its exact instance to reach DESTROYED
before scenario close. This candidate fix is awaiting emulator verification.
Run `42681459354` passed both document/policy jobs and the API37 chat-focus check.
API24 Home did not execute: emulator package download failed during setup.
API37 home/integrations reached 57/58, failing the ad test's global lifecycle scan.
That scan included DESTROYED destination instances from preceding About tests.
The ad check now records destination PRE_ON_CREATE callbacks during its own actions,
requiring zero creations as well as the existing exact blocking-monitor hit counts.
Run `42686300456` passed the Home prompt teardown check and API37 home/integrations.
API24 Home reached 57/58: its large-text scroll still failed after five seconds.
Video shows the grid never leaving its top rows during that wait. Home test navigation
now uses the lazy grid's `performScrollToNode` rather than `performScrollTo` on an
offscreen item, then retains the displayed/bounds assertions. Verification is pending.
The Google-4KB Vitals comparison failed all three focus checks with a visible
"Pixel Launcher isn't responding" dialog; actual-16KB and AOSP Vitals passed.

The CI `tools-and-dictionary` and `home-and-integrations` jobs select whole test
packages through AndroidJUnitRunner's `package` argument on API24 and API37
(actual 16KB). Each invocation has a 20-minute test timeout. These broaden screen
coverage beyond the diagnostic classes; they do not cover the separate settings,
calls, permission, external-audio or historical-upgrade prerequisites below.

`PlatformSmokeTest` seeds its oxygen-tool selection and grants overlay access before
navigation. `ChatDialogGeometryTest` supplies the app's XML theme as well as Compose
MaterialTheme because the rename field embeds a native Material text input.
The audio stop/write check waits for the writer's actual full-buffer sleep before
stopping it; thread startup alone does not establish that PCM encoding has finished.
The notification/widget Stop check explicitly grants notification permission on
API33+ and asserts access rather than skipping after a permission-denial test.
The recreation/background Stop check waits for the recreated Activity to stop after
Home and regain resumed/window-focus state after returning. Fixed 300/600ms sleeps
did not establish those prerequisites on API24; accessibility Stop remains required.
Run `42539403774` still failed accessible Stop after these waits. `MetronomeTest`
logs now retain trees before/after recreation and after focused return to locate
the unexpected open drawer; the failure is not waived or auto-dismissed.
The recreated screen must also have window focus and a laid-out clock before Home
is pressed: run `42549862874` reached RESUMED with no active accessibility root.
About artwork/navigation checks decline the permission prompt caused by a stale
enabled detection preference without OS access, then wait for window focus. A
dimmed permission dialog is not a valid sample of the underlying artwork.

| Area | Selectors and nonobvious prerequisites |
| --- | --- |
| Home/memory | `HomeScreenTest` covers onboarding/locale/navigation; `HomeMemoryTest` checks Activity collection after the real sequence on the stock API24 heap. Optional `dumpHeap=true` is diagnostic, not normal pass/fail (it forces GC). An isolated About launch is insufficient. |
| Offline ads | `AdsLocalAcceptanceTest` injects initialization/loading before invoking real callbacks and checks banner-slot layout. API24 requires class-matching blocking destination monitors; an overridden no-argument monitor does not reliably intercept launches. This does not prove real SDK loading or fullscreen presentation. |

### Ad-completion navigation (#264)

The only full-screen ad continuations are Home → About/Contact and About → Privacy.
`ads/AdNavigation.kt` shares their weak-owner, main-thread terminal callback. Each
ad owns its own completion flag; dismissal and show failure consume it before
reloading/navigating, and finishing/destroyed owners are suppressed. Pass the
owner into the lambdas rather than capturing it. Loading, no-ad fallthrough,
destination choice and reload order remain at the call sites.

Audit finding/correctness disposition: Home already guarded stale owners, but
neither route guarded duplicate completion; About also retained the Activity and
lacked a stale-owner check. These gaps are explicitly corrected, not asserted to
be equivalent old behavior. `AdsLocalAcceptanceTest` covers both terminal-event
orders, repeat events, sequential ads, reload counts and the non-volunteer chooser.
`AboutAdsTest` injects a fake loaded ad into the real About route and checks no-ad,
dismissal/failure, finish, recreation and the new owner's independent callback.
Run on a network-isolated emulator: About still initializes its real SDK client,
while the fake ad never displays an ad or clicks one. These are client lifecycle
checks, not real ad-delivery or measured APK/runtime improvement claims.

Local verification: debug app/test assembly, `testDebugUnitTest`, `lintDebug`,
and test-lane assignment validation passed. API37's network-isolated emulator
passed all three tests in the following focused run:

```sh
adb -s emulator-5562 shell am instrument -w -r \
  -e class atlow.chemi.mymada.home.AdsLocalAcceptanceTest,atlow.chemi.mymada.about.AboutAdsTest \
  atlow.chemi.mymada.debug.test/androidx.test.runner.AndroidJUnitRunner
```
| Settings/upgrade startup | `StartupUpgradeTest`: separate `startupFixture=seed` and `startupFixture=verify` invocations with force-stop/new process between; reject IPv4/IPv6 before both. |
| Audio settings | `SoundSettingsTest` permission route starts denied; revoking permission during instrumentation kills the process. `ExternalAudioDispatchTest` uses `externalAudio=true` after selecting/granting a >1s MediaStore file; dispatch is not speaker audibility. |
| Permission | `NotificationPermissionTest` uses `permissionRoute=grant\|deny\|dismiss\|settings`, initially ungranted, no adb grant. Listener Settings route separately pregrants notifications but starts without listener access. `CallRouteTest` pregrants notifications and is not permission-UX proof. |
| Overlay/listener | `OverlayLifecycleTest` needs SYSTEM_ALERT_WINDOW except `deniedOverlayStopsWithoutWindows`; `MonitorLifecycleTest` needs listener grant. Interactive-window/node visibility limitations must not become empty passing assertions. |
| Recovery | `RecoveryWindowTest`/`CallRecoveryTest` cover freshness/persisted epochs; real OS reconnect requires the call-source fixture below, not direct callbacks alone. |
| Dictionary/Vitals | `DictionaryContractTest`/`DictionaryScreenTest` use in-memory source, optional `language=en\|he`, `capture=true`. `VitalsTest`/`VitalsScreenTest`/`MedicalLocalAcceptanceTest` distinguish parser/rendered binding from SDK traffic. |
| Calculators/history | APGAR/Glasgow scoring checks exhaust combinations. `PulseStateTest`/`PulseScreenTest` cover deadline continuation/no replay. `ContractionHistoryTest`, `ContractionRecoveryTest`, `ContractionNavigationTest` cover import/policy/navigation. |
| Dispatch/chat | Use blocking ACTION_VIEW/sms instrumentation monitor; never approve a real composer. Hide IME before each real pager swipe and use the unique active/focused app accessibility window. Native editor IME actions require real View input, not Compose-only semantics. |
| Metronome/popup | `MetronomeControlTest`, `MetronomeNotificationTest`, `MetronomePermissionTest`, `CallRouteTest`, `CallPopupComposeTest`. Wait for both playback and notification before Stop. `MetronomeCallVisualTest`: `screen=metro\|call`, `language=en\|he`, `landscape=true\|false`; set font scale externally. AudioTrack writes do not prove physical sound/tempo. |

`ContractionPolicyCheck` is a JUnit test and runs with `:app:testDebugUnitTest`.
The settings/history domain runs the settings package except separately staged
startup, isolated sound-settings, and external-audio fixture checks. Navigation/
compatibility runs the root-package drawer, visual, entry-point and receiver tests.
Sound-settings runs on fresh emulators so its denied-permission prerequisite is
not contaminated by other domains. Expanded validation is still incomplete;
listener/overlay/permission and external-audio jobs remain
unfinished until their fixture setup is wired.

The first expanded run (`42999185238`) passed both sound jobs but exposed test
fixture defects: contraction navigation must drive its native recovery dialog
through Espresso and preserve the configured system font scale (including 1.3),
while the Settings status-bar capture requires overlay access before launch.
Corrections retain the dialog action, font-scale equality and pixel assertions.
An API24 document/policy timeout also left empty guest diagnostics; its cause is
unresolved and is not attributed to those fixture defects.
Run `43008928177` passed 23/24 jobs, including settings/history and both document
jobs. The remaining API37 tablet Back test stayed in portrait despite a user
rotation lock. Its fixture now enables fixed-to-user rotation while testing the
landscape tablet and restores the platform default afterward; landscape, tablet
drawer visibility and Back-exit assertions remain required.
Run `43016477054` passed the tablet case and 23/24 jobs. Pulse navigation failed
immediately after resuming/recreating the backgrounded host because its shell
node was not yet available. The shared navigation helper now waits for a visible
navigation button or permanent drawer, retaining a bounded failure and window
diagnostics. Timer/deadline/beep assertions are unchanged.

Build the offline notification source fixture:

```sh
./gradlew -p apps/mymada/src/androidTest/fixtures/call-source assembleDebug
```

Its package `atlow.mymadaadmin` has no INTERNET permission. `SummaryNotificationTest`
uses `listeners=<full-component[:full-component]>`, source notification permission
on API33+, target overlay grant and initially cleared listener grants. Grant after
instrumentation starts and revoke before teardown; force-stopping a pending API24
bind can leave stale system_server registration. Native-only, RN-only and both
grants are distinct cases.

## Packaging, upgrades and acceptance boundaries

The rebased #187 run `44461765142` passed all 28 jobs: JUnit summaries report
384 passes and one API33+ notification-permission test skipped on API24.
#188 run `44461765224` passed Oxygen/navigation but three jobs never reached tests:
API24 tools hit Maven HTTP429, API37 tools could not resolve JUnit-platform,
and API24 sound settings failed downloading the emulator. Logs and available
tools-job evidence are preserved locally. Historical Oxygen intermittency is
not established as fixed by these passes.

APK assembly does not resolve AGP's detached host-side instrumentation runner
classpath. The build/cache-writer now runs `:app:resolveInstrumentationRunner`
to resolve the actual `connectedDebugAndroidTest` classpath before emulator jobs
restore it read-only. No runner versions are duplicated and no test is retried.
Run `44572685325` caught a configuration mismatch before any tests ran: the build
job used AGP's legacy task while emulator jobs explicitly enable
`android.experimental.androidTest.builtin_test_platform=true`. Cache warming
now uses that same flag. The build/cache-warming step passed in `44573962487`;
API37 navigation and settings then reached instrumentation failures. Retained
video shows the test's locale-probe dialog still open after its click, blocking
the drawer's host-focus check. The fixture now waits for probe focus/layout and
confirms dismissal before continuing. The dictionary toolbar check explicitly
targets the dialog root rather than the unfocused activity.

The Oxygen failure reproduced after rapid activity recreation. Tools and
Settings now install their selected destination whenever no fragment was
restored, including saved state captured before Compose installed the first
host. `emptySavedHostRestoresSelectedDestination` exercises that saved-state
shape; existing route/state restoration checks remain. These changes await
hosted validation; local offline compilation was blocked by the absent SDK.

Run `44623873416` passed navigation (including the empty-host regression) and
settings on both APIs. Its only failed job, API24 home/integrations, timed out
during Hebrew About: the main thread waited in `ThreadedRenderer.nSyncAndDrawFrame`
and RenderThread was blocked reading `QemuPipeStream` through `libGLESv2_enc`
from Chrome. Logs, video and the pre-timeout thread dump are retained. The API24
`swangle` selection previously introduced in #191 now belongs in the bottom
layer too, so lower PRs do not keep validating against the failing `swiftshader`
path. #191 retains kernel diagnostics. Full per-head acceptance is still pending.

### Play CI authentication and beta release

Run `44264600152` passed the optimized release build, JVM tests/lint, signing,
OIDC authentication, and Play upload version/digest checks. Play rejected edit
validation with HTTP 400 requiring `changesNotSentForReview=true`; the temporary
edit was cleaned up without committing. Run `44269745077` then confirmed that
validation rejects that commit-only query parameter. Validation now uses its
documented URL without query parameters. Validation run `44273916856` passed
after existing Console changes were submitted; its temporary edit was deleted.
Publish run `44336411736` passed validation but commit rejected
`changesNotSentForReview=true`, explicitly requiring automatic review submission.
Commit now omits that flag and uses `changesInReviewBehavior=ERROR_IF_IN_REVIEW`
to avoid cancelling an existing review. Commit is never retried automatically.
Validation failure still blocks commit. Successful commit submits for review;
with managed publishing on, approved changes still need publication in Console.
The corrected commit request still needs live verification.

Validation run `44259191028` stopped before compilation because AGP 9 defaults
to generating JVM tests only for the tested (debug) build type. The project now
enables both build types, and PR CI runs and retains both JVM test reports.
That failed run did not reach signing or Play upload.

Run `gh workflow run android-publish.yml --ref master` for the default inspection. This manual
workflow uses the existing `production` GitHub environment (a secret/environment
name, not a Play track) to inspect MyMada's tracks, bundle codes and APK codes. It
creates a temporary Play edit and deletes it without committing. Inspection does
not build, upload or roll out an app. Run
`node --test .github/scripts/play-*.test.mjs` for local API/cleanup checks.

Preflight run `44177516279` verified OIDC and Play permissions: production is
`3.5.7`/`12822`, beta is `4.0.0-4`/`12827`, and internal/alpha have no releases.
The highest returned bundle code was `12827`; every release operation rechecks it.
The authorized replacement targets the existing **beta** testers, not internal.

Prepare `4.0.0-beta.5`/`12828` with:
`gh workflow run android-publish.yml --ref master -f operation=validate-beta -f version_code=12828 -f version_name=4.0.0-beta.5`.
This builds an optimized AAB, runs release JVM tests/lint, signs with the existing
upload-key secrets and verifies the signature. It preserves the signed bundle,
SHA256, source commit and R8 mapping for seven days. The PKCS12 file is deleted
after signing. Play upload acceptance verifies the replacement upload key; bundle
digest/version and the beta edit must pass validation before the edit is deleted.
Successful validation is not a rollout and does not prove a Play-signed upgrade.

After reviewing the candidate and completing release/upgrade checks, the same
command with `operation=publish-beta` builds/signs and commits a completed release
only to `beta`. The script cannot target production. It rejects reused version
codes and pending/staged beta releases, and never retries an upload or commit.
If a commit response is lost, inspect Play before doing anything further. The
workflow prints a fresh inventory after either operation; Google review/managed
publishing may delay availability even after a successful commit.

Environment variables `PLAY_WORKLOAD_IDENTITY_PROVIDER` and `PLAY_SERVICE_ACCOUNT`
select the configured Google Workload Identity Federation provider and existing
`google-play-publisher@project-3918384647339420127.iam.gserviceaccount.com` account.
The provider restricts GitHub claims to repository ID `155338314`, owner ID
`67366097`, `master`, manual dispatch, this exact workflow file and the `production`
environment. Only `roles/iam.workloadIdentityUser` is bound on the service account;
no new service-account key or broad project role is required. Play permissions are
managed separately in Play Console. The existing publisher's production-track
permission is unchanged; release mutations in this workflow are restricted to beta.

The provider is
`projects/973214169451/locations/global/workloadIdentityPools/mymada-github/providers/play-publisher`.
Disable that provider or remove its service-account binding to revoke CI trust.
Play app-signing identity must remain unchanged. Upload-key validation, release
bundle verification and production-compatible upgrade checks remain distinct
acceptance evidence (Refs #11); Firebase's Xiaomi crash was in React Native's
`Arguments.fromBundle` conversion of `android.os.UserHandle`, a path removed by
the native candidate, not yet a verified physical-device beta fix.

Follow-up jobs `132907543581` and `132908624026` exposed two synchronization gaps:
API24 acknowledged the warm shade source and requested finish immediately, but
destruction exceeded the fixture's three-second deadline; the fixture now retains
its destruction/count assertions with a ten-second lifecycle budget. Settings Back
was injected while the dismissed region dialog still held focus; drawer readiness
now also requires its resumed host window to own focus before injecting Back.

Visual status-bar checks retain their exact pixel/color contract but allow up to
five seconds for the captured compositor frame to show it. App focus, UI idle and
two draw callbacks did not establish screenshot readiness in jobs `131888529091`
and `131889056959`. The last frame is now saved even on failure, with window/task
diagnostics; no instrumentation method is retried. The separate Oxygen-install
timeout in job `131889147158` remains unexplained pending fresh diagnostic evidence.

Jobs `132907543709` and `132907543799` exposed additional fixture races: About
closed Home's scenario during `RESTARTED` after returning from its child; chat
scrolled while the draft editor's IME was resizing its viewport. Await Home's
resumed state before teardown and the hidden IME before message assertions, as
the existing chat keyboard fixture does. Runtime validation is still required.

Intermediate-head review found an API24 guest kernel NULL dereference in
`goldfish_pipe_dma_clear_lock` (job `131891276411`); disable GLDMA for API24
before boot. This targets that crash, not every historical timeout. Job
`131805951970` has no JUnit results and no kernel trace; job `131889057044`
timed out during boot. Neither is an executed test pass.
The edge-Back fixture now waits for gesture insets, window focus and the existing
drawer-state predicate before/after its single swipe. Shared route readiness
allows a temporarily absent Compose root during recreation (job `131891276436`).
Call alerts must be group children before the call-regression layer runs: multiple
summary notifications can replace each other. Rapid cancel-before-notify loss
remains a separate unresolved issue. These corrections require new CI evidence.

Use Android's [official alignment checks](https://developer.android.com/guide/practices/page-sizes#elf-alignment).
No NDK is needed to compile app-owned code; inspection of packaged libraries is separate:

```sh
"$ANDROID_HOME/build-tools/37.0.0/zipalign" -c -P 16 4 apps/mymada/build/outputs/apk/debug/app-debug.apk
"$ANDROID_HOME/build-tools/37.0.0/zipalign" -c -P 16 4 apps/mymada/build/outputs/apk/release/app-release-unsigned.apk
unzip apps/mymada/build/outputs/bundle/release/app-release.aab 'base/lib/*' -d "<empty-inspection-directory>"
# Repeat for each arm64-v8a/x86_64 library: every LOAD alignment >= 2**14.
"$ANDROID_HOME/ndk/28.2.13676358/toolchains/llvm/prebuilt/<host>/bin/llvm-objdump" -p "<library.so>" | grep LOAD
adb -s "$SERIAL" shell getprop ro.build.version.sdk
adb -s "$SERIAL" shell getconf PAGE_SIZE
```

Inspect libraries from both APKs (`lib/*`) too. A 16KB runtime claim requires
actual `PAGE_SIZE=16384`, not merely targetSdk37 or packaging success. API24 may
lack `getconf`; do not label it a verified 16KB device. Agreed local coverage uses
API24 and API37; a new API33–36 matrix is not implied. If a newly created private
API37 AVD incorrectly records `target=android-0`, correct only its own ini target
to android-37 rather than resetting shared ADB/emulators.

For local upgrades, use known baseline provenance and the **same local signer**.
Reset/uninstall only before baseline setup; measured `install -r` intervals must
retain UID, data, listener grant and actual widget binding. Compare pulled installed
bytes, settings/original backups/history/reopen, activation/name/chat identity,
ringtone/region/tools and explicit entry-point/widget actions. Identify seeded RN
fixtures separately from UI-authored history. Never fabricate backend unread data.
Actual Play/production-signed upgrade remains deferred to release readiness #11.

Activity recreation, SavedStateHandle rehydration, actual process death and reboot
are separate checks. Unsent draft restoration does not prove pending-write recovery;
app-process death does not prove picker-process recovery. Match visual comparisons
by source/artifact, state, locale, IME, orientation and effective font scale. Open
the images: semantics/bounds alone do not prove painting or window removal.
Native API24 Hebrew references may require actual system Hebrew; changing `lng`
alone can leave English strings. Respect approved scaling/rounding policy and
scoped results; candidate-only images are not production parity.

Hardware audibility/tempo, TalkBack with OEM keyboard, audio contention and prolonged
idle/screen-off/reboot/regrant behavior require separately authorized physical
checks. Live-service receipt, rules, token rotation and queue recovery need their
own nonproduction fixtures. These boundaries preserve evidence scope, not a new
roadmap or blanket implementation pause.
