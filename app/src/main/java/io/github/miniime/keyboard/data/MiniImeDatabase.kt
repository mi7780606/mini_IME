package io.github.miniime.keyboard.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = "clipboard_items",
    indices = [
        Index(value = ["pinned", "timestamp"], name = "idx_clipboard_pinned_ts"),
        Index(value = ["text"], name = "idx_clipboard_text")
    ]
)
data class ClipboardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val pinned: Boolean = false
)

@Serializable
@Entity(tableName = "snippets")
data class SnippetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val body: String,
    val category: String = "一般",
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "user_dictionary",
    indices = [Index(value = ["reading"])]
)
data class UserDictionaryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val reading: String,
    val word: String,
    val pos: String = "名詞",
    val comment: String = "",
    val applyToLiveConversion: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "emoji_usage")
data class EmojiUsageEntity(
    @PrimaryKey val symbol: String,
    val isKaomoji: Boolean = false,
    val useCount: Int = 1,
    val lastUsedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "learned_conversions",
    indices = [
        Index(
            value = ["reading", "value", "language", "prevContext"],
            unique = true,
            name = "idx_learned_unique"
        ),
        Index(
            value = ["language", "reading"],
            name = "idx_learned_lang_reading"
        ),
        Index(
            value = ["lastUsedAt"],
            name = "idx_learned_last_used"
        )
    ]
)
data class LearnedConversionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val reading: String,
    val value: String,
    val language: String = "ja",
    val prevContext: String = "",
    val useCount: Int = 1,
    val correctionCount: Int = 0,
    val lastUsedAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "suppressed_candidates",
    primaryKeys = ["reading", "value"]
)
data class SuppressedCandidateEntity(
    val reading: String,
    val value: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface ClipboardDao {
    @Query("SELECT * FROM clipboard_items ORDER BY pinned DESC, timestamp DESC")
    fun observeAll(): Flow<List<ClipboardEntity>>

    @Query("SELECT * FROM clipboard_items ORDER BY pinned DESC, timestamp DESC")
    suspend fun getAll(): List<ClipboardEntity>

    @Query("SELECT * FROM clipboard_items WHERE pinned = 1 ORDER BY timestamp DESC")
    suspend fun getPinned(): List<ClipboardEntity>

    @Query("SELECT * FROM clipboard_items WHERE text = :text LIMIT 1")
    suspend fun findByText(text: String): ClipboardEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: ClipboardEntity): Long

    @Update
    suspend fun update(item: ClipboardEntity)

    @Query("UPDATE clipboard_items SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("DELETE FROM clipboard_items WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM clipboard_items WHERE pinned = 0")
    suspend fun clearUnpinned()

    @Query("DELETE FROM clipboard_items WHERE pinned = 0 AND timestamp < :cutoffMs")
    suspend fun deleteExpiredUnpinned(cutoffMs: Long)

    @Query(
        """
        DELETE FROM clipboard_items
        WHERE pinned = 0 AND id NOT IN (
            SELECT id FROM clipboard_items WHERE pinned = 0 ORDER BY timestamp DESC LIMIT :keepCount
        )
        """
    )
    suspend fun trimUnpinnedToLimit(keepCount: Int)
}

@Dao
interface SnippetDao {
    @Query("SELECT * FROM snippets ORDER BY sortOrder ASC, createdAt DESC")
    fun observeAll(): Flow<List<SnippetEntity>>

    @Query("SELECT * FROM snippets ORDER BY sortOrder ASC, createdAt DESC")
    suspend fun getAll(): List<SnippetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(snippet: SnippetEntity): Long

    @Update
    suspend fun update(snippet: SnippetEntity)

    @Delete
    suspend fun delete(snippet: SnippetEntity)

    @Query("DELETE FROM snippets WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM snippets")
    suspend fun deleteAll()
}

@Dao
interface UserDictionaryDao {
    @Query("SELECT * FROM user_dictionary ORDER BY reading ASC, word ASC")
    fun observeAll(): Flow<List<UserDictionaryEntity>>

    @Query("SELECT * FROM user_dictionary ORDER BY reading ASC, word ASC")
    suspend fun getAll(): List<UserDictionaryEntity>

    @Query("SELECT * FROM user_dictionary WHERE reading = :reading AND word = :word LIMIT 1")
    suspend fun findExact(reading: String, word: String): UserDictionaryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: UserDictionaryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<UserDictionaryEntity>)

    @Update
    suspend fun update(entry: UserDictionaryEntity)

    @Query("UPDATE user_dictionary SET applyToLiveConversion = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setApplyToLiveConversion(
        id: Long,
        enabled: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM user_dictionary WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM user_dictionary")
    suspend fun deleteAll()
}

@Dao
interface EmojiUsageDao {
    @Query("SELECT symbol FROM emoji_usage WHERE isKaomoji = :isKaomoji ORDER BY lastUsedAt DESC, useCount DESC LIMIT :limit")
    suspend fun getRecent(isKaomoji: Boolean, limit: Int = 36): List<String>

    @Query("SELECT * FROM emoji_usage WHERE symbol = :symbol LIMIT 1")
    suspend fun get(symbol: String): EmojiUsageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: EmojiUsageEntity)
}

@Dao
interface LearnedConversionDao {
    @Query("SELECT * FROM learned_conversions WHERE prevContext = '' ORDER BY lastUsedAt DESC, useCount DESC")
    fun observeUnigrams(): Flow<List<LearnedConversionEntity>>

    @Query("SELECT * FROM learned_conversions ORDER BY lastUsedAt DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 5000): List<LearnedConversionEntity>

    @Query("SELECT * FROM learned_conversions ORDER BY lastUsedAt DESC")
    suspend fun getAll(): List<LearnedConversionEntity>

    @Query("SELECT * FROM learned_conversions WHERE reading = :reading AND value = :value AND language = :language AND prevContext = :prevContext LIMIT 1")
    suspend fun findExact(
        reading: String,
        value: String,
        language: String,
        prevContext: String
    ): LearnedConversionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LearnedConversionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<LearnedConversionEntity>)

    @Transaction
    suspend fun mergeAndUpsertBatch(entities: List<LearnedConversionEntity>) {
        for (entity in entities) {
            val existing = findExact(entity.reading, entity.value, entity.language, entity.prevContext)
            if (existing != null) {
                upsert(
                    existing.copy(
                        useCount = maxOf(existing.useCount, entity.useCount),
                        correctionCount = maxOf(existing.correctionCount, entity.correctionCount),
                        lastUsedAt = maxOf(existing.lastUsedAt, entity.lastUsedAt)
                    )
                )
            } else {
                upsert(entity.copy(id = 0L))
            }
        }
    }

    @Query("DELETE FROM learned_conversions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query(
        """
        UPDATE learned_conversions
        SET useCount = MIN(useCount, :maxUseCount),
            correctionCount = MIN(correctionCount, :maxCorrectionCount)
        WHERE reading = :reading AND value = :value AND language = :language
        """
    )
    suspend fun demoteCounts(
        reading: String,
        value: String,
        language: String,
        maxUseCount: Int,
        maxCorrectionCount: Int
    )

    @Query("DELETE FROM learned_conversions WHERE reading = :reading AND value = :value AND language = :language")
    suspend fun deleteByReadingAndValue(reading: String, value: String, language: String)

    @Query("DELETE FROM learned_conversions WHERE value = :value AND language = :language")
    suspend fun deleteByValueAndLanguage(value: String, language: String)

    @Query("DELETE FROM learned_conversions WHERE lastUsedAt >= :sinceEpochMs")
    suspend fun deleteSince(sinceEpochMs: Long)

    @Query("DELETE FROM learned_conversions")
    suspend fun deleteAll()

    @Query(
        """
        DELETE FROM learned_conversions
        WHERE id NOT IN (
            SELECT id FROM learned_conversions ORDER BY lastUsedAt DESC LIMIT :keepCount
        )
        """
    )
    suspend fun trimToLimit(keepCount: Int = 5000)

    @Query("SELECT * FROM suppressed_candidates")
    suspend fun getAllSuppressed(): List<SuppressedCandidateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSuppressed(entity: SuppressedCandidateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllSuppressed(entities: List<SuppressedCandidateEntity>)

    @Query("DELETE FROM suppressed_candidates WHERE reading = :reading AND value = :value")
    suspend fun deleteSuppressed(reading: String, value: String)

    @Query("DELETE FROM suppressed_candidates")
    suspend fun deleteAllSuppressed()
}

@Database(
    entities = [
        ClipboardEntity::class,
        SnippetEntity::class,
        UserDictionaryEntity::class,
        EmojiUsageEntity::class,
        LearnedConversionEntity::class,
        SuppressedCandidateEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class MiniImeDatabase : RoomDatabase() {
    abstract fun clipboardDao(): ClipboardDao
    abstract fun snippetDao(): SnippetDao
    abstract fun userDictionaryDao(): UserDictionaryDao
    abstract fun emojiUsageDao(): EmojiUsageDao
    abstract fun learnedConversionDao(): LearnedConversionDao

    companion object {
        @Volatile
        private var instance: MiniImeDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `learned_conversions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `reading` TEXT NOT NULL,
                        `value` TEXT NOT NULL,
                        `language` TEXT NOT NULL,
                        `prevContext` TEXT NOT NULL,
                        `useCount` INTEGER NOT NULL,
                        `correctionCount` INTEGER NOT NULL,
                        `lastUsedAt` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `idx_learned_unique` ON `learned_conversions` (`reading`, `value`, `language`, `prevContext`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_learned_lang_reading` ON `learned_conversions` (`language`, `reading`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_learned_last_used` ON `learned_conversions` (`lastUsedAt`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `suppressed_candidates` (
                        `reading` TEXT NOT NULL,
                        `value` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`reading`, `value`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_clipboard_items_timestamp`")
                db.execSQL("DROP INDEX IF EXISTS `index_clipboard_items_pinned`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_clipboard_pinned_ts` ON `clipboard_items` (`pinned`, `timestamp`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_clipboard_text` ON `clipboard_items` (`text`)"
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `user_dictionary` ADD COLUMN `applyToLiveConversion` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        fun getInstance(context: Context): MiniImeDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MiniImeDatabase::class.java,
                    "mini_ime.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build()
                    .also { instance = it }
            }
        }
    }
}
