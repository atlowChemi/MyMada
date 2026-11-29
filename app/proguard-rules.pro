# ContractionStore reads/writes session.v1 with reflective Gson. These unannotated
# field names and the List<ContractionEntry> signature are an installed-data ABI.
# Retain the classes too: Gson constructs the Kotlin models through Unsafe.
-keepattributes Signature
-keep class atlow.chemi.mymada.contractions.ContractionStore$Saved { <fields>; }
-keep class atlow.chemi.mymada.contractions.ContractionEntry { <fields>; }
-keep class atlow.chemi.mymada.contractions.ContractionAway { <fields>; }

# ContractionHistory.save writes the historical native contractList JSON via Gson.
# Its reader uses explicit JSON keys; obfuscating writer fields would break it.
-keep class atlow.chemi.mymada.classes.Contraction { <fields>; }

# Framework/XML entry points, SDK reflection and Gson adapters are covered by
# proguard-android-optimize.txt, AAPT-generated rules and dependency consumer rules.
