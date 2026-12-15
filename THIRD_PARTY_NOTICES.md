# Third-party notices

The proprietary notice in `LICENSE` applies to original MyMada material, not
third-party components. Dependencies retain their respective licenses.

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
