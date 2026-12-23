# Third-party notices

The proprietary notice in `LICENSE` applies to original MyMada material, not
third-party components. Dependencies retain their respective licenses.

## Android distributions

Open **Open-source licenses** in MyMada's About page or below the Admin home
tiles. Both readers work offline. `gradle/licenses.gradle` uses each app's
release runtime artifacts for both debug and release builds. It extracts
third-party notices from Google SDK archives and includes only the applicable
entries from `gradle/licenses/android.tsv`. When upgrading a dependency, review
its POM, parent POM and published notices before adding the exact coordinate,
terms and optional notice filename (without `.txt`) as tab-separated fields.
SDK terms apply separately from the licenses of bundled open-source components.

For a new Syncular pin, run `ruby gradle/licenses/syncular.rb /path/to/syncular`
with the pinned upstream checkout, Rust toolchain and crates.io cache. Review
the generated `Syncular.txt` alongside the pin. It covers normal dependencies
of `syncular-ffi` with `native-transport` across all four Android targets;
review any changes to build features, targets, vendored code and toolchain
notices separately. The generator applies MyMada's patch in a temporary export:
it splits FFI synchronization into prepare, exchange and apply steps and makes
local authority optional (disabled on Android). Syncular is distributed under Apache-2.0.

The OkHttp Public Suffix List notice links to the [source data for 4.12.0](https://github.com/square/okhttp/blob/parent-4.12.0/okhttp/src/test/resources/okhttp3/internal/publicsuffix/public_suffix_list.dat).
Recheck that link against the packaged list when upgrading OkHttp.

## Open Sans Hebrew

Bundled copies:

- `apps/mymada/src/main/assets/fonts/opensanshebrew.ttf`
- `packages/ui-android/src/main/res/font/opensans_hebrew.ttf`

Both files contain the following copyright and license metadata:

> Digitized data copyright (c) 2011, Google Corporation. Copyright (c) 2012,
> 2013 Yanek Iontef (yanek@netvision.net.il)
>
> Licensed under the Apache License, Version 2.0

The license is included in `packages/ui-android/src/main/assets/licenses/Apache-2.0.txt`,
which is packaged in both applications.

Upstream: <https://github.com/google/fonts/tree/main/apache/opensanshebrew>.
The bundled files are identical to each other, but are not byte-identical to
the current upstream Regular font; attribution above comes from the bundled
files themselves.

## MaterialDateTimePicker hour clock

The hour-clock implementation under
`apps/mymada/src/main/java/atlow/chemi/mymada/settings/` adapts the VERSION_2
24-hour dial geometry, ring selection and layout from
[MaterialDateTimePicker v4.2.3](https://github.com/wdullaer/MaterialDateTimePicker/tree/v4.2.3).
Upstream sources: `RadialSelectorView.java`, `RadialPickerLayout.java`,
`RadialTextsView.java`, `CircleView.java`, `TimePickerDialog.java` and the
`mdtp_time_picker_dialog_v2` layouts/dimensions.

Copyright (C) 2013 The Android Open Source Project.
Copyright (C) 2016 Wouter Dullaert.
Licensed under Apache-2.0; the complete license is packaged at
`packages/ui-android/src/main/assets/licenses/Apache-2.0.txt`.

Changes: Kotlin/Compose, hour-only selection, Open Sans Hebrew text, accessible
24-hour controls and caller-owned Settings persistence. Unused date, minute,
second and AM/PM functionality is not copied.
