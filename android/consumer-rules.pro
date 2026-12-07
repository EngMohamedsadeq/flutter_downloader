# Keep no-arg constructors on RoomDatabase implementations (such as WorkManager's
# WorkDatabase_Impl), which Room instantiates via reflection under R8 full mode.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
