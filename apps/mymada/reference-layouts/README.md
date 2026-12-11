# Retained native layouts

These XML files are byte-identical references from `83c8d1cd`, moved out of
`src/main/res/layout` after the #260 caller audit. They are not Android resources
and are not packaged in either APK. Keep them as historical visual/source evidence.

| Layout | Disposition |
| --- | --- |
| `settings_advanced` | `SettingsAdvanced` creates `fragmentContent` / Compose rows. |
| `settings_ampm` | `SettingsAmpm` creates Compose rows and the shared hour/mode dialogs. |
| `settings_notifications` | `SettingsNotifications` creates Compose rows. |
| `settings_notifications_sounds` | `SettingsNotificationsSounds` creates Compose sound controls. |
| `chat_layout` | `contactChatActivity` hosts `ChatScreen`; unused `ChatAdapter` was removed in #289. |
| `add_human` | Team entry uses `TeamMemberScreen` and its programmatic native spinner. |
| `volunteer_layout` | No remaining adapter, screen or test inflates this legacy card. |

No source, manifest, XML include, or instrumentation test references these layout
names. Their declared IDs have no consumers outside these reference files.
The sole application-tree `getIdentifier` call is in `HomeMemoryTest`; it probes
legacy Home/dictionary IDs, not these layouts or their IDs. View binding is off.

Other legacy layouts are deliberately still packaged:

- `activity_utillities_and_tools`, `volume_dialog`, and `m_code_row` are inflated
  by independent regression checks.
- `activity_metro` (both orientations), `activity_sms_res`, `activity_main`,
  `activity_main2`, `activity_main3`, `list_medical`, `shabat_t`,
  `m_code_seperater`, and `settings_toolbar` declare IDs referenced elsewhere.
  Moving these requires a separate ID-declaration/consumer review.
- The remaining activity hosts, widget/overlay layouts, `new_word_dialog`,
  `oxygen_tank_selector`, and `tools_fragment_host` have live production callers.

Shared strings, styles, drawables and font assets remain in their original resource
sets. This audit does not infer that a layout's supporting resources are unused.
No release-size or runtime gain is claimed; matching release measurements belong
to #86.
