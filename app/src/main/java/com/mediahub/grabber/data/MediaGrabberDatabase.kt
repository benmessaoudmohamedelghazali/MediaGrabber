package com.mediahub.grabber.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.mediahub.grabber.data.dao.JobDao
import com.mediahub.grabber.data.entity.JobEntity

@Database(entities = [JobEntity::class], version = 1, exportSchema = false)
abstract class MediaGrabberDatabase : RoomDatabase() {

    abstract fun jobDao(): JobDao

    companion object {
        @Volatile
        private var INSTANCE: MediaGrabberDatabase? = null

        fun getInstance(context: Context): MediaGrabberDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MediaGrabberDatabase::class.java,
                    "mediagrabber.db"
                )
                .fallbackToDestructiveMigration()
                .build()
                .also { INSTANCE = it }
            }
    }
}
