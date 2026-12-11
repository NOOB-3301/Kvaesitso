package de.mm20.launcher2.files.index

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.mm20.launcher2.crashreporter.CrashReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class IndexedFile(
    val id: Long,
    val path: String,
    val mime: String?,
    val size: Long,
    val mtime: Long,
)

/** Own SQLite index (files + FTS4) over MediaStore.Files. Process-wide singleton. */
internal class FileIndex private constructor(private val context: Context) :
    SQLiteOpenHelper(context, "file_index.db", null, 1) {

    private val prefs = context.getSharedPreferences("file_index", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val isReady get() = prefs.getBoolean("ready", false)

    /** Editable later via UI; default list is written on first read. */
    var skipPatterns: Set<String>
        get() = prefs.getStringSet("skip", null) ?: DEFAULT_SKIP.split(',').toSet()
        set(v) = prefs.edit().putStringSet("skip", v).apply()

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE files(id INTEGER PRIMARY KEY, path TEXT NOT NULL, name TEXT NOT NULL, name_lower TEXT NOT NULL, ext TEXT, size INTEGER, mtime INTEGER, mime TEXT, generation INTEGER)")
        db.execSQL("CREATE INDEX files_name_lower ON files(name_lower)")
        db.execSQL("CREATE VIRTUAL TABLE files_fts USING fts4(name, tokenize=unicode61)")
    }

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}

    // ---- Query ----

    fun search(query: String, limit: Int = 20): List<IndexedFile> {
        val q = query.trim().lowercase()
        val db = readableDatabase
        val found = LinkedHashMap<Long, Pair<IndexedFile, Int>>()
        fun collect(sql: String, args: Array<String>) {
            db.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (id in found) continue
                    val path = c.getString(1)
                    val name = c.getString(2)
                    val score = rankScore(name, path.lowercase(), q)
                    if (score == 0) continue
                    found[id] = IndexedFile(id, path, c.getString(4), c.getLong(5), c.getLong(3)) to score
                }
            }
        }

        val cols = "id, path, name_lower, mtime, mime, size"
        collect("SELECT $cols FROM files WHERE name_lower = ? LIMIT 20", arrayOf(q))
        collect(
            "SELECT $cols FROM files WHERE name_lower >= ? AND name_lower < ? ORDER BY mtime DESC LIMIT 100",
            arrayOf(q, q + "￿")
        )
        val ftsQuery = tokens(q).joinToString(" ") { "$it*" }
        if (ftsQuery.isNotEmpty()) {
            collect(
                "SELECT f.id, f.path, f.name_lower, f.mtime, f.mime, f.size FROM files_fts JOIN files f ON f.id = files_fts.docid WHERE files_fts MATCH ? LIMIT 200",
                arrayOf(ftsQuery)
            )
        }
        // shortcut: substring/path scans are full-table scans; only run when cheaper tiers underfill.
        if (found.size < limit) {
            collect("SELECT $cols FROM files WHERE instr(name_lower, ?) > 0 LIMIT 200", arrayOf(q))
        }
        if (found.size < limit) {
            collect("SELECT $cols FROM files WHERE instr(lower(path), ?) > 0 LIMIT 100", arrayOf(q))
        }
        return found.values
            .sortedWith(compareByDescending<Pair<IndexedFile, Int>> { it.second }.thenByDescending { it.first.mtime })
            .map { it.first }.take(limit)
    }

    // ---- Sync ----

    /** Called when a search starts. Cheap; never blocks. */
    fun onSearchStarted() {
        val wm = WorkManager.getInstance(context)
        if (!isReady) {
            wm.enqueueUniqueWork("file_index_full", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<FileIndexWorker>().build())
        }
        wm.enqueueUniquePeriodicWork(
            "file_index_periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<FileIndexWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
        )
        if (isReady && System.currentTimeMillis() - prefs.getLong("last_sync", 0) > 2 * 60_000 &&
            running.compareAndSet(false, true)
        ) {
            scope.launch {
                try { sync(deep = false) } catch (e: Exception) { CrashReporter.logException(e) } finally { running.set(false) }
            }
        }
    }

    /** deep = also detect deletions via full id diff. */
    suspend fun sync(deep: Boolean) = mutex.withLock {
        val version = MediaStore.getVersion(context)
        val full = !isReady || prefs.getString("ms_version", null) != version ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R // shortcut: no GENERATION_MODIFIED below API 30, rebuild instead
        val gen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL) else 0L
        if (full) {
            fullSync()
        } else {
            incremental(prefs.getLong("last_gen", 0))
            if (deep) removeDeleted()
        }
        prefs.edit().putString("ms_version", version).putLong("last_gen", gen)
            .putLong("last_sync", System.currentTimeMillis()).putBoolean("ready", true).apply()
    }

    private fun fullSync() {
        val db = writableDatabase
        val skip = skipPatterns
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM files"); db.execSQL("DELETE FROM files_fts")
            forEachBatch("") { rows -> rows.forEach { insert(db, it, skip, false) } }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun incremental(lastGen: Long) {
        val db = writableDatabase
        val skip = skipPatterns
        db.beginTransaction()
        try {
            forEachBatch("${MediaStore.Files.FileColumns.GENERATION_MODIFIED} > $lastGen") { rows ->
                rows.forEach { insert(db, it, skip, true) }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun removeDeleted() {
        val live = ArrayList<Long>()
        queryStore(arrayOf(MediaStore.Files.FileColumns._ID), null, Long.MIN_VALUE, Int.MAX_VALUE) { c ->
            while (c.moveToNext()) live.add(c.getLong(0))
        }
        live.sort()
        val db = writableDatabase
        val gone = ArrayList<Long>()
        db.rawQuery("SELECT id FROM files ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (java.util.Collections.binarySearch(live, id) < 0) gone.add(id)
            }
        }
        if (gone.isEmpty()) return
        db.beginTransaction()
        try {
            gone.forEach { db.delete("files", "id=?", arrayOf("$it")); db.delete("files_fts", "docid=?", arrayOf("$it")) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun insert(db: SQLiteDatabase, f: IndexedFile, skip: Set<String>, replace: Boolean) {
        if (replace) { db.delete("files", "id=?", arrayOf("${f.id}")); db.delete("files_fts", "docid=?", arrayOf("${f.id}")) }
        if (shouldSkip(f.path, skip)) return
        val name = f.path.substringAfterLast('/')
        db.insert("files", null, ContentValues().apply {
            put("id", f.id); put("path", f.path); put("name", name); put("name_lower", name.lowercase())
            put("ext", name.substringAfterLast('.', "")); put("size", f.size); put("mtime", f.mtime)
            put("mime", f.mime); put("generation", 0)
        })
        db.insert("files_fts", null, ContentValues().apply { put("docid", f.id); put("name", name) })
    }

    /** Keyset-pages MediaStore by _id in batches of 2000. */
    private fun forEachBatch(where: String, block: (List<IndexedFile>) -> Unit) {
        var last = -1L
        val proj = arrayOf(
            MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.MIME_TYPE, MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )
        while (true) {
            val rows = ArrayList<IndexedFile>(BATCH)
            queryStore(proj, where.ifEmpty { null }, last, BATCH) { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    rows.add(IndexedFile(c.getLong(0), path, c.getString(2), c.getLong(3), c.getLong(4)))
                    last = c.getLong(0)
                }
            }
            if (rows.isEmpty()) break
            block(rows)
            if (rows.size < BATCH) break
        }
    }

    private fun queryStore(proj: Array<String>, where: String?, afterId: Long, limit: Int, block: (android.database.Cursor) -> Unit) {
        val sel = listOfNotNull(where, "${MediaStore.Files.FileColumns._ID} > $afterId").joinToString(" AND ")
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Files.FileColumns._ID} ASC")
            if (limit != Int.MAX_VALUE) putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        context.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), proj, args, null)?.use(block)
    }

    companion object {
        private const val BATCH = 2000
        @Volatile private var instance: FileIndex? = null
        fun get(context: Context): FileIndex = instance ?: synchronized(this) {
            instance ?: FileIndex(context.applicationContext).also { instance = it }
        }
    }
}

internal class FileIndexWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = try {
        FileIndex.get(applicationContext).sync(deep = true)
        Result.success()
    } catch (e: Exception) {
        CrashReporter.logException(e)
        Result.retry()
    }
}
