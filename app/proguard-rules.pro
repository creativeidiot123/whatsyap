# Keep Rust JNI entry points and native-to-Kotlin callbacks in libwhatsyap_web.so
-keep class com.ankit.whatsyap.WebNative { *; }
-keep class com.ankit.whatsyap.WebCallbacks {
    void update(int, long, java.lang.String);
    boolean commit(byte[]);
}
-keep class com.ankit.whatsyap.MediaClaim {
    boolean active();
    boolean progress(long);
    boolean claim();
}

# Keep Room database, migrations, and entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keepclassmembers class * {
    @androidx.room.Query <methods>;
    @androidx.room.Insert <methods>;
    @androidx.room.Update <methods>;
    @androidx.room.Delete <methods>;
}
