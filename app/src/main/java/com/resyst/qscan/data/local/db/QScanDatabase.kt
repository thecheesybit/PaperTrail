package com.resyst.qscan.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Room database persisting projects, question pages, and generated PDF records. */
@Database(
    entities = [ProjectEntity::class, QuestionPageEntity::class, GeneratedPdfEntity::class],
    version = 5,
    exportSchema = false
)
abstract class QScanDatabase : RoomDatabase() {

    /** Returns the [ProjectDao]. */
    abstract fun projectDao(): ProjectDao

    /** Returns the [QuestionPageDao]. */
    abstract fun questionPageDao(): QuestionPageDao

    /** Returns the [GeneratedPdfDao]. */
    abstract fun generatedPdfDao(): GeneratedPdfDao

    companion object {
        @Volatile
        private var instance: QScanDatabase? = null

        /** Migrates v1 schema to v2 by adding Moodle question type, dropdown choices, blur metrics, and dHash. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE question_pages ADD COLUMN questionType TEXT NOT NULL DEFAULT 'SINGLE_CHOICE'"
                )
                db.execSQL(
                    "ALTER TABLE question_pages ADD COLUMN dropdownOptionsSerialized TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE question_pages ADD COLUMN isBlurry INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE question_pages ADD COLUMN blurScore REAL NOT NULL DEFAULT 0.0"
                )
                db.execSQL(
                    "ALTER TABLE question_pages ADD COLUMN perceptualHash INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        /** Migrates v2 to v3 by adding the split-block index and the user-edited flag. */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.MIGRATION_2_3.forEach { db.execSQL(it) }
            }
        }

        /** Migrates v3 to v4 by adding post-OCR word corrections. */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.MIGRATION_3_4.forEach { db.execSQL(it) }
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.MIGRATION_4_5.forEach { db.execSQL(it) }
            }
        }

        /** Returns the singleton [QScanDatabase] instance for the application context. */
        fun getInstance(context: Context): QScanDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    QScanDatabase::class.java,
                    "qscan.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { instance = it }
            }
    }
}
