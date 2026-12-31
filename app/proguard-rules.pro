# WorkManager, used by Glance, creates these by reflection. Its own rules predate R8's strict mode,
# which removes a constructor that a rule does not name. Without them the app dies at start.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class * extends androidx.work.InputMerger { <init>(); }
