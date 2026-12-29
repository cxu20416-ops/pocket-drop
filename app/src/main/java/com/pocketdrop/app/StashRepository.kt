package com.pocketdrop.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.work.*
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** All database mutations are serialized. UI reads immutable snapshots only. */
object StashRepository {
    private const val UNDO_MS = 15_000L
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private lateinit var db: StashDatabase
    private val dao get() = db.entries()
    @Volatile private var snapshot = emptyList<StashItem>()
    @Volatile private var lastDelete = 0L
    private var ready = false

    fun dir(context: Context) = File(context.filesDir, "stash").apply { mkdirs() }
    fun list() = snapshot
    fun canUndo() = lastDelete > System.currentTimeMillis() - UNDO_MS
    fun addListener(listener: () -> Unit) { listeners.addIfAbsent(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    fun fileFor(context: Context, item: StashItem): File? {
        val name = item.storedFileName ?: return null
        if (File(name).name != name || name == "." || name == "..") return null
        return File(File(context.filesDir, "stash"), name)
    }

    fun contentUriFor(context: Context, item: StashItem): Uri? =
        fileFor(context, item)?.let { FileProvider.getUriForFile(context, context.packageName + ".fileprovider", it, item.displayName) }

    private fun initialize(c: Context) {
        if (ready) return
        if (!::db.isInitialized) db = Room.databaseBuilder(c, StashDatabase::class.java, "stash.db").build()
        val folder = dir(c)
        val index = File(folder, "index.json")
        val state = c.getSharedPreferences("storage", Context.MODE_PRIVATE)
        if (!state.getBoolean("imported", false)) {
            val old = mutableListOf<StashItem>()
            if (index.exists()) {
                runCatching {
                    val array = JSONArray(index.readText())
                    for (i in 0 until array.length()) old += StashItem.fromJson(array.getJSONObject(i))
                }.onFailure { c.tip("旧索引损坏，保留原件并恢复可读文件") }
            }
            val names = old.mapNotNull { it.storedFileName }.toSet()
            folder.listFiles()?.filter { it.isFile && it.name !in names && it.name.matches(Regex("[a-f0-9-]{36}_.+")) }
                ?.forEach {
                    old += StashItem(it.name.take(36), StashItem.KIND_FILE, it.name.drop(37),
                        java.net.URLConnection.guessContentTypeFromName(it.name) ?: "application/octet-stream",
                        it.name, sizeBytes = it.length(), createdAt = it.lastModified())
                }
            db.runInTransaction {
                for (item in old) {
                    val file = fileFor(c, item)
                    if (!item.isText && file?.isFile != true) continue
                    val hash = if (item.isText) digest(item.textContent.orEmpty()) else file!!.inputStream().use { input ->
                        val md = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            md.update(buffer, 0, n)
                        }
                        hex(md.digest())
                    }
                    dao.put(Entry(item.id, item.toJson().toString(), hash, item.createdAt))
                }
            }
            // KTX edit returns Unit. Verify the synchronous write before marking migration ready.
            val migration = state.edit()
            migration.putBoolean("imported", true)
            check(migration.commit()) { "Could not persist the stash migration marker" }
        }
        ready = true
    }

    fun hex(bytes: ByteArray) = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    private fun digest(text: String) = "text:" + hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    private fun refresh() {
        val rows = dao.all()
        snapshot = rows.filter { it.deleted == 0L }.map { it.item() }
        lastDelete = rows.maxOfOrNull { it.deleted } ?: 0L
        main.post { listeners.forEach { it() } }
    }

    fun execute(context: Context, done: (Boolean) -> Unit = {}, block: (Context) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val ok = runCatching {
                initialize(app)
                block(app)
                refresh()
            }.onFailure {
                android.util.Log.e("PocketDrop", "Storage operation failed", it)
                app.tip("暂存操作失败，请检查剩余空间和文件权限")
            }.isSuccess
            main.post { done(ok) }
        }
    }

    // Only called by the storage queue. A duplicate restores a recently removed entry.
    fun insert(item: StashItem, hash: String = digest(item.textContent.orEmpty())): Boolean {
        val existing = dao.duplicate(hash)
        if (existing != null) {
            dao.put(existing.copy(deleted = 0, created = System.currentTimeMillis()))
            return false
        }
        dao.put(Entry(item.id, item.toJson().toString(), hash, item.createdAt))
        return true
    }

    fun pin(c: Context, id: String) = execute(c) { dao.pin(id) }
    fun remove(c: Context, id: String) = removeMany(c, listOf(id))
    fun removeMany(c: Context, ids: List<String>) = execute(c) { app ->
        val now = System.currentTimeMillis()
        db.runInTransaction { ids.forEach { dao.trash(it, now) } }
        queuePurge(app)
    }

    fun undo(c: Context) {
        val since = System.currentTimeMillis() - UNDO_MS
        execute(c) { app ->
            val count = dao.undo(since)
            app.tip("已恢复 $count 项")
        }
    }

    private fun queuePurge(c: Context) {
        main.postDelayed({ cleanup(c) }, UNDO_MS + 100)
        WorkManager.getInstance(c).enqueueUniqueWork("purge", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<CleanupWorker>().setInitialDelay(UNDO_MS + 1, TimeUnit.MILLISECONDS).build())
    }

    fun cleanup(c: Context, done: (Boolean) -> Unit = {}): Unit = execute(c, done) { app ->
        val now = System.currentTimeMillis()
        val ttl = AppPrefs.ttl(app)
        if (ttl > 0) dao.expire(now, now - ttl)
        val rows = dao.all()
        for (row in rows) {
            if (row.deleted == 0L || row.deleted > now - UNDO_MS) continue
            val file = fileFor(app, row.item())
            if (file == null || !file.exists() || file.delete()) dao.erase(row)
        }
        if (rows.any { it.deleted > now - UNDO_MS }) {
            main.postDelayed({ cleanup(app) }, UNDO_MS + 100)
        }
        dir(app).listFiles()?.filter { it.name.matches(Regex("[a-f0-9-]{36}[.]partial")) }?.forEach { it.delete() }
    }

    fun schedule(c: Context) {
        val work = WorkManager.getInstance(c)
        if (AppPrefs.ttl(c) == 0L) work.cancelUniqueWork("expiry")
        else work.enqueueUniquePeriodicWork("expiry", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CleanupWorker>(15, TimeUnit.MINUTES).build())
        cleanup(c)
    }
}

class CleanupWorker(c: Context, params: WorkerParameters) : Worker(c, params) {
    override fun doWork(): Result {
        val latch = java.util.concurrent.CountDownLatch(1)
        var success = false
        StashRepository.cleanup(applicationContext) { success = it; latch.countDown() }
        return if (latch.await(60, TimeUnit.SECONDS) && success) Result.success() else Result.retry()
    }
}

class PocketApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        StashRepository.cleanup(this)
    }
}
