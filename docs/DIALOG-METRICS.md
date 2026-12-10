# Dialog metrics audit (#258)

## Current implementation

All maintained app-owned dialogs now use `ui/AppDialog.kt`:

- `AppDialogContent` is the single visual layout: font, title, body and wrapping
  actions. `AppAlertDialog` adds a Compose window for screen-owned state.
- `composeDialog` supplies a plain `ComponentDialog` window for existing
  DialogFragments, keeping their argument/state/result lifecycle. It does not
  create an AppCompat alert or native title/buttons.
- Home, detection, notification permission, audio access, rating and region/language
  choices use this same content. Dictionary details/edit/add and contraction
  recovery/delete/empty-delete now use `AppAlertDialog`.
- Delay, volume and day/night mode use `SettingsDialogContent`, a thin wrapper
  sharing Settings actions over `AppDialogContent`. The unused native metrics
  helper is removed.
- The medical picker supplies its search field and bounded `LazyColumn` as custom
  content with `scrollContent=false`; its catalog owns scrolling. Immediate
  selection publication, order, query/selection restoration and IME resize remain.
- The #281 hour clock now composes its colored header/dial inside the shared
  `AppDialogContent` shell, uses `AppFont` for canvas labels and text, and reuses
  `AppDialogActions`/`AppDialogButton` in its portrait/landscape footer. Its
  specialized layout owns scrolling; ordinary dialogs retain their existing
  inset and fixed actions. Home card artwork is #276.
  Android permission sheets, OS choosers and SDK-owned windows remain externally owned.

No `AlertDialog.Builder` construction remains in maintained application source.
Native input fields/sliders inside Compose content retain their IME/accessibility
contracts. This is an intentional visual migration, not historical pixel parity.
Hosted verification is pending; do not accept #258 merely from source coverage.

## Historical baseline

Baseline: `442f4eca` (merged #270). Scope includes every dialog construction
site in `apps/mymada/src/main`, including sites with no compatibility adjustment.
This is a source audit, not a new screenshot-parity claim.

**Subsequent approved direction:** Open Sans Hebrew is the default for all
app-owned text. Historical font differences in the inventory below are a
baseline description, not approved exceptions. The typography layer replaces
system-font overrides and supplies the family to all Material typography roles,
custom Compose dialog styles, native alert themes, toolbar titles and captions.
Document/SDK/platform-owned content remains independently styled.

The existing time-picker library hardcodes system families in its canvas clock
(`RadialTextsView`) and a bundled `robotomedium` for actions. It needs a dedicated
replacement or supported styling solution; changing our theme does not fix it.
Home tiles also contain rasterized labels inside artwork; their scalable runtime
labels use the app font, but removing/replacing the raster labels needs a separate
visual slice. Neither is accepted as a permanent typography exception.

Home raster labels are tracked separately in #276; the hour-clock adaptation,
preserving its face and interaction, is #278.

`ui/AppDialog.kt` now provides one presentation for existing fragment-hosted
Compose dialogs and screen-owned status/confirmation alerts. `AppDialogContent`
owns typography, title/body spacing and a wrapping action row; `AppAlertDialog`
adds only a Compose window and standard body inset. Existing fragment owners
retain restoration and IME handling. Chat retains its explicit physical-right
alignment. Long actions wrap rather than overflowing the available width.

Settings delay/volume/mode dialogs now use that same presentation through
`SettingsDialogContent`, retaining their stable host IDs, drafts, validation,
native editor/slider controls and callbacks. Mode titles are Compose rather than
an AppCompat title with local line-height corrections. Integration validation
errors also use `AppAlertDialog`, retaining explicit non-cancelability and the
caller-owned saved error state.

Remaining expanded #258 work: verify the complete migration above. Coordinate
the typography work with #265; do not close either issue on the extraction alone.

## Shared corrections

The extraction initially introduced `ui/NativeDialogMetrics.kt` for two corrections.
The final Compose migration removes it after its last consumer is migrated:

- **Action minimum height, API35+:** subtract system bars/cutouts when resolving
  AppCompat's screen-height-qualified button style. Setting both `minHeight` and
  `minimumHeight` preserves the TextView and View minima. It does not set a fixed
  height, replace text, shrink a touch target, or change padding.
- **Title/action line spacing:** disable API35's locale-preferred minimum line
  height; on API33+ retain fallback spacing for non-boring or wrapped text, and
  re-evaluate after layout. Do not apply this to editable fields or arbitrary
  Compose text.

The source context, theme and fallback remain caller-specific: Home uses its
activity; Contractions uses its Compose host context; Dictionary and Settings
use their alert context. Settings uses `SettingsNativeAlertTheme` and zero
fallback; the others retain `AlertDialogStyle` and the positive-button fallback.
These are existing differences, not new customization points for future dialogs.

## Inventory and disposition

Paths below are relative to `apps/mymada/src/main/java/atlow/chemi/mymada`.

| Dialog/site | Current adjustments and reason | Disposition |
| --- | --- | --- |
| `home/HomePrompt` (onboarding/privacy/version prompts), `home/HomeActions.ActionPrompt` (test/contact) | Native buttons correct the API35 height qualifier; local Open Sans Hebrew overrides and negative-action colors retain the existing presentation. | Shared minimum-height helper; retain font/color ownership. |
| `contractions/ContractionScreen` (recover/delete/empty-delete) | Same height correction. Recovery/delete explicitly set the message and negative-button font; empty-delete deliberately follows its existing native defaults. | Shared height helper; preserve three distinct states. Font-policy reconciliation belongs with #265. |
| `dictionary/DictionaryScreen` (definition, add, edit) | Same height correction on all present actions, plus local title/action font. Editable fields disable the API35 locale minimum; captions use named sans-serif and remove the newer Material caption gap. | Shared height helper. Keep editor/caption rules separate: not title/action line-spacing equivalence. |
| `settings/SettingsChoiceDialog` (region/language) | Height correction with Open Sans theme; title/actions use target29 line boxes. Choice rows apply a different, non-wrapping BoringLayout check when children are attached. Button bar follows the app locale. | Share height and title/action spacing. Keep choice-row attachment and RTL handling local. |
| `fragments/SettingsNotificationsSounds.AccessDialog` | Already shares Settings choice metrics. Its message explicitly uses named sans-serif because the native message TextAppearance bypassed FontsOverride. | Reuses the extracted helpers through the existing Settings function. Do not give its message the title font. |
| `fragments/SettingsAmpm.ModeDialog` | Native title uses the same line-spacing correction and restores the list-title divider. Choices/actions are Compose, not native alert buttons. | Share title-spacing helper; native action-height correction is inapplicable. |
| `fragments/SettingsAdvanced.DelayDialog`, `VolumeDialog` | `settingsDialog` provides only the native window; `SettingsDialogContent` supplies minimum-48dp Compose actions using `SettingsText`. Delay's native editor/caption corrections and Volume's activity-themed slider are separate controls. | Already shared. Native button-height adjustment is inapplicable. Preserve wrapping/font scaling and IME behavior. |
| `settings/DetectionControls.Prompt` (Home/Settings/About/Privacy hosts) | Same AppCompat alert theme, **no height correction**. Explicit `style`, request-code, font, negative-color and app-locale branches exist. They explain font/color variation, not the missing height correction. | **Consistency gap:** no source evidence that a different action minimum is intentional. Candidate for a separately verified visual correction. |
| `helpers/rateUs.showRateDialog` | Same native theme, **no height correction**; three actions plus an icon. Launch-count/time/opt-out behavior is unrelated to sizing. | **Consistency gap:** no documented visual reason for the omission. Include neutral action and long localized labels in a visual correction. |
| `permissions/NotificationPermission.Prompt` | Same native theme, **no height correction**. New permission flow changes its positive label after denial; there is no target29 notification-runtime-permission equivalent. | **Consistency gap:** no technical need for a taller minimum than other app-owned prompts. Verify both labels and recreation before standardizing. |
| `integrations/IntegrationErrorDialog` (activation/request/team validation) | Same native theme, **no height correction**, negative-only OK. This host was introduced to retain the published native error window (#147); source does not explain omitting the action correction. | **Consistency gap:** compare native error captures and negative-only action before a visual change. Do not silently add Settings' font policy. |
| `integrations/IntegrationDialog`: chat disclaimer/name, activation disclaimer/confirmation, team editor, dispatch confirmation | Shared Compose layout: 20sp/22sp title without font padding, body line-height 19sp with font padding, normal-weight padded labels. No AppCompat button widgets exist. | Already shared; applying the native helper cannot standardize these controls. |
| `integrations/ChatDialogScreen` | Overrides action alignment to physical right in both locales; native name editor explicitly uses sans-serif and 48dp minimum. | Explicit published-behavior exception, covered by `ChatDialogGeometryTest`; changing it requires a product decision, not DRY extraction. |
| `integrations/TeamMemberScreen` | Overrides title/action font, uses device-native SP conversion, and stacks fields at large font scale. | Explicit font/scaling exception; preserve accessibility layout and coordinate with #265. |
| `integrations/MedicalPickerDialog` | Custom searchable scrolling catalog, own title/list/action layout. Row typography includes font padding; category colors/order and RTL catalog remain local. | Native correction inapplicable. It does not use `IntegrationDialog`; shared title/action visual consistency needs matched captures before rehosting. |
| `codeC`, `codeRequest`, `contactChatActivity` status/busy/error alerts; `MokedPage` region prompt | Material3 `AlertDialog` under `IntegrationTheme`, rather than the fragment-hosted `IntegrationDialog`. Busy states have no action; other states use Compose `TextButton`. | **Visual consistency gap:** implementation explains why the native correction is absent, but does not establish a product reason for different alert typography/shape/spacing. Assess these together before choosing one presentation. |
| `fragments/SettingsAmpm` hour picker | `com.wdullaer.materialdatetimepicker.time.TimePickerDialog` owns its specialized clock UI/actions. | Library-owned geometry; do not treat it as an AppCompat alert. Preserve selection, restoration and accessibility. |
| System notification permission, listener/overlay settings, ringtone/document chooser, ads SDK UI | External platform/SDK-owned windows reached through intents/callbacks. | App dialog metric helpers cannot style them; retain platform/SDK behavior. |

No other native `AlertDialog.Builder`, Compose `AlertDialog`, custom
`DialogFragment` or time/date-picker construction sites were found in maintained
application source. `InfoActivityKt` has an AlertDialog import but no constructor.
Tooltips, menus, spinner dropdowns and call-overlay windows are not alert dialogs.

## Consistency recommendation

Use one action-minimum policy for equivalent **app-owned native alerts**. The four
unadjusted families above are candidates, not accepted exceptions. Capture them
alongside an adjusted Home prompt on API37 in English/Hebrew, portrait/landscape,
normal/large text; compare API24 to ensure the compatibility fix remains a no-op.
Verify long-label wrapping, app-locale ordering, all action callbacks and recreation.

For Compose status alerts versus `IntegrationDialog`, first choose the desired
shared presentation. Their different UI engines explain the code differences,
not why users should see different styles. Preserve documented chat alignment,
editable-field metrics and large-text layouts unless explicitly approved otherwise.
This extraction does not resolve those visual-policy questions; #258 remains open
until their disposition is reviewed.

## Verification and measurement

- Existing `HomeScreenTest.homePromptActionsKeepNativeMinimumAfterRecreationAndFontScaling`
  independently inflates a reference button using the activity content viewport,
  checks both minima and clickability, and exercises recreation and Hebrew scaling.
- `SettingsChoiceTest.nativeChoiceFontAndCancelSurviveRecreation` additionally
  checks the negative-only action's two minima against an independently inflated
  button, and the title's locale/fallback spacing flags.
- Retain `DayNightSettingsTest`, `SoundSettingsTest`, `ContractionRecoveryTest`
  and `DictionaryScreenTest` geometry, bilingual, callback and restoration checks.
- Hosted verification is pending. Original accepted parity fixtures remain intact.
- For #86: reduced duplicated source is not a measured APK-size or runtime gain.
- For #265: field/caption/font-loading and pre-measure width-aware fallback helpers
  are not equivalent to this post-layout title/action helper; audit separately.
