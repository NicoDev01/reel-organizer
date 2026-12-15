# Serialisierbare Datenklassen für Supabase (kotlinx.serialization) behalten
-keep @kotlinx.serialization.Serializable class de.reelorganizer.capture.data.** { *; }
-keepclassmembers class de.reelorganizer.capture.data.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
