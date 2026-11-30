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

# Framework/XML entry points, SDK reflection and Gson adapters are covered by
# proguard-android-optimize.txt, AAPT-generated rules and dependency consumer rules.

# Diagnostic-only audit branch: print retention paths, without changing keep rules.
-whyareyoukeeping class com.google.re2j.UnicodeTables
-whyareyoukeeping class com.google.android.gms.measurement.internal.zzof
-whyareyoukeeping class com.google.android.gms.internal.ads.zzbjr
-whyareyoukeeping class com.google.android.gms.internal.ads.zziil
-whyareyoukeeping class com.google.android.gms.internal.ads.zzmc
-whyareyoukeeping class com.google.protobuf.MessageSchema
-whyareyoukeeping class androidx.datastore.preferences.protobuf.MessageSchema
-whyareyoukeeping class androidx.compose.ui.platform.AndroidComposeView
-whyareyoukeeping class com.google.android.material.textfield.TextInputLayout
-whyareyoukeeping class com.google.firebase.crashlytics.internal.common.CommonUtils
-whyareyoukeeping class com.google.internal.firebase.inappmessaging.v1.sdkserving.InAppMessagingSdkServingGrpc
-whyareyoukeeping class androidx.work.impl.constraints.trackers.Trackers
