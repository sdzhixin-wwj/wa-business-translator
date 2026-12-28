package com.wabiz.translator.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.LruCache
import java.security.MessageDigest

class TranslationCache(context: Context) {

    data class CachedEntry(
        val translatedText: String,
        val detectedSourceLang: String,
        val engineUsed: EngineType
    )

    private val memoryCache = LruCache<String, CachedEntry>(600)
    private val dbHelper = CacheDbHelper(context.applicationContext)

    val generation = kotlinx.coroutines.flow.MutableStateFlow(0L)

    fun buildKey(
        sourceText: String,
        targetLang: String,
        engineType: EngineType,
        tone: ReplyTone?,
        isOutgoing: Boolean
    ): String {
        val raw = buildString {
            append(engineType.name)
            append('|')
            append(targetLang.lowercase())
            append('|')
            append(if (isOutgoing) "OUT:${tone?.name ?: ""}" else "IN")
            append('|')
            append(sourceText.trim())
        }
        return sha256(raw)
    }

    @Synchronized
    fun get(key: String): CachedEntry? {
        memoryCache.get(key)?.let { return it }

        val entry = synchronized(dbHelper) {
            val db = dbHelper.readableDatabase
            db.query(
                TABLE_NAME,
                arrayOf(COL_TRANSLATED, COL_SOURCE_LANG, COL_ENGINE),
                "$COL_KEY = ?",
                arrayOf(key),
                null,
                null,
                null,
                "1"
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    val translated = cursor.getString(0)
                    val sourceLang = cursor.getString(1)
                    val engine = runCatching { EngineType.valueOf(cursor.getString(2)) }
                        .getOrDefault(EngineType.ML_KIT)
                    CachedEntry(translated, sourceLang, engine)
                } else {
                    null
                }
            }
        }
        if (entry != null) {
            memoryCache.put(key, entry)
        }
        return entry
    }

    @Synchronized
    fun put(key: String, entry: CachedEntry, expectedGeneration: Long) {
        if (expectedGeneration != generation.value) return
        memoryCache.put(key, entry)
        synchronized(dbHelper) {
            val db = dbHelper.writableDatabase
            val values = ContentValues().apply {
                put(COL_KEY, key)
                put(COL_TRANSLATED, entry.translatedText)
                put(COL_SOURCE_LANG, entry.detectedSourceLang)
                put(COL_ENGINE, entry.engineUsed.name)
                put(COL_UPDATED_AT, System.currentTimeMillis())
            }
            db.insertWithOnConflict(TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_REPLACE)

            // Keep database bounded to latest 3,000 entries
            db.execSQL(
                """
                DELETE FROM $TABLE_NAME WHERE $COL_KEY NOT IN (
                    SELECT $COL_KEY FROM $TABLE_NAME ORDER BY $COL_UPDATED_AT DESC LIMIT 3000
                )
                """.trimIndent()
            )
        }
    }

    fun count(): Int = synchronized(dbHelper) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM $TABLE_NAME", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    @Synchronized
    fun clear() {
        memoryCache.evictAll()
        synchronized(dbHelper) {
            dbHelper.writableDatabase.delete(TABLE_NAME, null, null)
            generation.value++
        }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private class CacheDbHelper(context: Context) :
        SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE_NAME (
                    $COL_KEY TEXT PRIMARY KEY,
                    $COL_TRANSLATED TEXT NOT NULL,
                    $COL_SOURCE_LANG TEXT NOT NULL,
                    $COL_ENGINE TEXT NOT NULL,
                    $COL_UPDATED_AT INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_updated_at ON $TABLE_NAME ($COL_UPDATED_AT)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS $TABLE_NAME")
            onCreate(db)
        }
    }

    companion object {
        private const val DB_NAME = "translation_cache.db"
        private const val DB_VERSION = 1
        private const val TABLE_NAME = "translations"
        private const val COL_KEY = "cache_key"
        private const val COL_TRANSLATED = "translated_text"
        private const val COL_SOURCE_LANG = "source_lang"
        private const val COL_ENGINE = "engine"
        private const val COL_UPDATED_AT = "updated_at"
    }
}
