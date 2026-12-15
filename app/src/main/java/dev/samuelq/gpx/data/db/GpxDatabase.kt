package dev.samuelq.gpx.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [TrackEntity::class],
    version = 3,
    exportSchema = true,
    autoMigrations = [
        // 2: untimed tracks, without a start.
        AutoMigration(from = 1, to = 2),
        // 3: the recording's id, to continue it.
        AutoMigration(from = 2, to = 3),
    ],
)
abstract class GpxDatabase : RoomDatabase() {

    abstract fun trackDao(): TrackDao

    companion object {
        fun create(context: Context): GpxDatabase =
            Room.databaseBuilder(context.applicationContext, GpxDatabase::class.java, "gpx.db").build()
    }
}
