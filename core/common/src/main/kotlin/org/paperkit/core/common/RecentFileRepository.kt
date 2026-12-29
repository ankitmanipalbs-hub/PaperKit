package org.paperkit.core.common

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

interface RecentFileRepository {
    val recentFiles: Flow<List<RecentFile>>
    suspend fun refresh()
    suspend fun add(file: RecentFile): Long
    suspend fun remove(id: Long)
    suspend fun clear()
    suspend fun getById(id: Long): RecentFile?
}

/**
 * Local SQLite-backed repository for recent outputs across all PaperKit tools.
 * Uses Android's built-in SQLiteOpenHelper to keep builds fast and annotation-free.
 */
class SqliteRecentFileRepository(
    context: Context,
    private val dispatchers: AppDispatchers = DefaultAppDispatchers(),
    private val maxItems: Int = 50,
) : RecentFileRepository, Closeable {

    private val mutex = Mutex()
    private val initScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val dbHelper = RecentFilesDbHelper(context.applicationContext)
    private val _recentFiles = MutableStateFlow<List<RecentFile>>(emptyList())
    override val recentFiles: Flow<List<RecentFile>> = _recentFiles.asStateFlow()

    init {
        require(maxItems > 0) { "maxItems must be positive, got $maxItems" }
        initScope.launch {
            runCatching { refresh() }
        }
    }

    override suspend fun refresh() {
        mutex.withLock {
            val items = withContext(dispatchers.io) {
                pruneMissingFilesAndQuery()
            }
            _recentFiles.value = items
        }
    }

    override suspend fun add(file: RecentFile): Long = mutex.withLock {
        withContext(dispatchers.io) {
            val db = dbHelper.writableDatabase
            val id: Long
            val refreshed: List<RecentFile>
            db.beginTransaction()
            try {
                val values = ContentValues().apply {
                    put(COL_TITLE, file.title)
                    put(COL_PATH, file.path)
                    put(COL_MIME_TYPE, file.mimeType)
                    put(COL_SIZE_BYTES, file.sizeBytes)
                    if (file.originalSizeBytes != null) {
                        put(COL_ORIGINAL_SIZE_BYTES, file.originalSizeBytes)
                    } else {
                        putNull(COL_ORIGINAL_SIZE_BYTES)
                    }
                    put(COL_TOOL_ORIGIN, file.toolOrigin.name)
                    put(COL_CREATED_AT, file.createdAtMillis)
                    put(COL_PAGE_COUNT, file.pageCount)
                }
                id = db.insert(TABLE_RECENT, null, values)
                if (id == -1L) {
                    throw IllegalStateException("Failed to insert recent file entry: ${file.title}")
                }
                // Trim oldest entries beyond maxItems with deterministic tie-breaking
                db.execSQL(
                    """
                    DELETE FROM $TABLE_RECENT
                    WHERE $COL_ID NOT IN (
                        SELECT $COL_ID FROM $TABLE_RECENT ORDER BY $COL_CREATED_AT DESC, $COL_ID DESC LIMIT ?
                    )
                    """.trimIndent(),
                    arrayOf(maxItems),
                )
                refreshed = queryAllSync(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            _recentFiles.value = refreshed
            id
        }
    }

    override suspend fun remove(id: Long) {
        mutex.withLock {
            withContext(dispatchers.io) {
                val db = dbHelper.writableDatabase
                val refreshed: List<RecentFile>
                db.beginTransaction()
                try {
                    db.delete(TABLE_RECENT, "$COL_ID = ?", arrayOf(id.toString()))
                    refreshed = queryAllSync(db)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                _recentFiles.value = refreshed
            }
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            withContext(dispatchers.io) {
                dbHelper.writableDatabase.delete(TABLE_RECENT, null, null)
                _recentFiles.value = emptyList()
            }
        }
    }

    override suspend fun getById(id: Long): RecentFile? = mutex.withLock {
        withContext(dispatchers.io) {
            val cursor = dbHelper.readableDatabase.query(
                TABLE_RECENT,
                null,
                "$COL_ID = ?",
                arrayOf(id.toString()),
                null,
                null,
                null,
                "1",
            )
            cursor.use {
                if (it.moveToFirst()) readRowSafely(it) else null
            }
        }
    }

    override fun close() {
        initScope.cancel()
        runCatching { dbHelper.close() }
    }

    private fun pruneMissingFilesAndQuery(): List<RecentFile> {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val allRows = queryAllSync(db, filterMissingFiles = false)
            val missingIds = allRows.filter { it.path.isBlank() || !File(it.path).exists() }.map { it.id }
            for (missingId in missingIds) {
                db.delete(TABLE_RECENT, "$COL_ID = ?", arrayOf(missingId.toString()))
            }
            val validRows = allRows.filter { it.path.isNotBlank() && File(it.path).exists() }
            db.setTransactionSuccessful()
            return validRows
        } finally {
            db.endTransaction()
        }
    }

    private fun queryAllSync(
        db: SQLiteDatabase,
        filterMissingFiles: Boolean = true,
    ): List<RecentFile> {
        val list = mutableListOf<RecentFile>()
        val cursor = db.query(
            TABLE_RECENT,
            null,
            null,
            null,
            null,
            null,
            "$COL_CREATED_AT DESC, $COL_ID DESC",
            maxItems.toString(),
        )
        cursor.use {
            while (it.moveToNext()) {
                val row = readRowSafely(it) ?: continue
                if (!filterMissingFiles || (row.path.isNotBlank() && File(row.path).exists())) {
                    list.add(row)
                }
            }
        }
        return list
    }

    private fun readRowSafely(cursor: android.database.Cursor): RecentFile? = runCatching {
        val origIdx = cursor.getColumnIndexOrThrow(COL_ORIGINAL_SIZE_BYTES)
        val originName = cursor.getString(cursor.getColumnIndexOrThrow(COL_TOOL_ORIGIN)) ?: ""
        val origin = runCatching { ToolOrigin.valueOf(originName) }.getOrDefault(ToolOrigin.SCANNER)
        RecentFile(
            id = cursor.getLong(cursor.getColumnIndexOrThrow(COL_ID)),
            title = cursor.getString(cursor.getColumnIndexOrThrow(COL_TITLE)) ?: "",
            path = cursor.getString(cursor.getColumnIndexOrThrow(COL_PATH)) ?: "",
            mimeType = cursor.getString(cursor.getColumnIndexOrThrow(COL_MIME_TYPE)) ?: "application/octet-stream",
            sizeBytes = cursor.getLong(cursor.getColumnIndexOrThrow(COL_SIZE_BYTES)),
            originalSizeBytes = if (cursor.isNull(origIdx)) null else cursor.getLong(origIdx),
            toolOrigin = origin,
            createdAtMillis = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CREATED_AT)),
            pageCount = cursor.getInt(cursor.getColumnIndexOrThrow(COL_PAGE_COUNT)),
        )
    }.getOrNull()

    private class RecentFilesDbHelper(context: Context) :
        SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE_RECENT (
                    $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                    $COL_TITLE TEXT NOT NULL,
                    $COL_PATH TEXT NOT NULL,
                    $COL_MIME_TYPE TEXT NOT NULL,
                    $COL_SIZE_BYTES INTEGER NOT NULL,
                    $COL_ORIGINAL_SIZE_BYTES INTEGER,
                    $COL_TOOL_ORIGIN TEXT NOT NULL,
                    $COL_CREATED_AT INTEGER NOT NULL,
                    $COL_PAGE_COUNT INTEGER NOT NULL DEFAULT 1
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_recent_created ON $TABLE_RECENT($COL_CREATED_AT DESC, $COL_ID DESC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Schema v1; future migrations go here.
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS $TABLE_RECENT")
            onCreate(db)
        }
    }

    companion object {
        private const val DB_NAME = "paperkit_recent.db"
        private const val DB_VERSION = 1
        private const val TABLE_RECENT = "recent_files"
        private const val COL_ID = "id"
        private const val COL_TITLE = "title"
        private const val COL_PATH = "path"
        private const val COL_MIME_TYPE = "mime_type"
        private const val COL_SIZE_BYTES = "size_bytes"
        private const val COL_ORIGINAL_SIZE_BYTES = "original_size_bytes"
        private const val COL_TOOL_ORIGIN = "tool_origin"
        private const val COL_CREATED_AT = "created_at_millis"
        private const val COL_PAGE_COUNT = "page_count"
    }
}
