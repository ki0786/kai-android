package com.kai.assistant.standalone.personal

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        EvoSkillEntity::class,
        EvoPreferenceEntity::class,
        EvoApprovalEntity::class,
        EvoAuditLogEntity::class,
        ArenaJobEntity::class,
    ],
    version = KaiPersonalSchema.VERSION,
    exportSchema = false,
)
abstract class KaiPersonalDatabase : RoomDatabase() {
    abstract fun skills(): EvoSkillDao
    abstract fun preferences(): EvoPreferenceDao
    abstract fun approvals(): EvoApprovalDao
    abstract fun auditLog(): EvoAuditLogDao
    abstract fun arenaJobs(): ArenaJobDao

    companion object {
        @Volatile
        private var instance: KaiPersonalDatabase? = null

        fun get(context: Context): KaiPersonalDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    KaiPersonalDatabase::class.java,
                    KaiPersonalSchema.DATABASE_NAME,
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
        }
    }
}
