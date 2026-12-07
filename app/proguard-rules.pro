# R8 rules for the release build. Libraries that ship their own rules (AndroidX, Firebase,
# Gson, Retrofit, OkHttp, kotlinx.serialization, Kodein, Nordic, Glance, WorkManager) are not
# repeated here.

# Keep line numbers so Crashlytics and Play Console can deobfuscate stack traces with the
# uploaded mapping file, without shipping the real source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keep public class * extends java.lang.Exception

# Gson reads and writes these classes by their field names: API requests and responses,
# requests queued in the database, JSON saved in preferences and widget storage, Firebase push
# payloads, firmware metadata and the data-forwarding payload sent to the user's own server.
# Renaming a field would change the JSON and break data saved by earlier app versions.
-keepclassmembers class com.ruuvi.station.network.data.** {
    <fields>;
    <init>(...);
}
-keepclassmembers class com.ruuvi.station.dfu.data.** {
    <fields>;
    <init>(...);
}
-keepclassmembers class com.ruuvi.station.firebase.data.** {
    <fields>;
    <init>(...);
}
-keepclassmembers class com.ruuvi.station.widgets.data.** {
    <fields>;
    <init>(...);
}
-keepclassmembers class com.ruuvi.station.dataforwarding.data.** {
    <fields>;
    <init>(...);
}

# Guava's TypeToken reads the generic type of its anonymous subclasses.
-keepattributes Signature
-keep,allowobfuscation,allowoptimization class com.google.common.reflect.TypeToken
-keep,allowobfuscation,allowoptimization class * extends com.google.common.reflect.TypeToken

# DBFlow finds its generated database holder by class name.
-keep class * extends com.raizlabs.android.dbflow.config.DatabaseHolder { *; }

# Glance creates widget click callbacks (open sensor, refresh) by reflection through their no-arg
# constructor. Glance's own rule keeps only the class, and R8 full mode then removes the unused
# constructor, so widget taps fail with NoSuchMethodException in release builds.
-keep public class * extends androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}

# Ion and AndroidAsync (data forwarding) ship no rules and load parts of themselves by reflection.
-keep class com.koushikdutta.** { *; }
-dontwarn com.koushikdutta.**
