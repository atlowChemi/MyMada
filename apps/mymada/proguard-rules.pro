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

# Room 2.2.5's consumer rule retains database classes but not the constructor
# invoked by Room.getGeneratedImplementation. WorkManager initializes it at boot.
-keep class androidx.work.impl.WorkDatabase_Impl { public <init>(); }

# WorkManager creates the Glance widget's input merger by name via Class.newInstance().
-keep class androidx.work.OverwritingInputMerger { public <init>(); }

# Crashlytics labels sanitized nonfatals by this type. Without a rule, R8 merges it
# into com.google.firebase.FirebaseException, which has the same shape.
-keep class atlow.chemi.mymada.integrations.SanitizedFailure

# Framework/XML entry points, SDK reflection and Gson adapters are covered by
# proguard-android-optimize.txt, AAPT-generated rules and dependency consumer rules.
