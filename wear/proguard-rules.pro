# Keep rules for the fieldtest build type (ADR 0044). Everything here protects what a run writes or
# reads back: losing a serializer would make the journal or the settings unreadable (R1/R2).

# kotlinx.serialization (journal protobuf, ModelJson settings, workouts, phone sync). The library
# ships its own rules; these are the documented ones for application classes, kept explicit so a
# library change cannot drop them silently.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,InnerClasses,Signature
-if @kotlinx.serialization.Serializable class com.runpro.**
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class com.runpro.** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class com.runpro.** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
# Enums stored by name (settings, journal) need values()/valueOf, which the default
# proguard-android-optimize.txt already keeps.

# Garmin FIT SDK: messages and profile tables are looked up by number at run time.
-keep class com.garmin.fit.** { *; }
-dontwarn com.garmin.fit.**

# Health Services and Play services ship consumer rules with their AARs.
