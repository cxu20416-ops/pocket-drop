package com.pocketdrop.app

import androidx.room.*

@Entity(tableName = "entries", indices = [Index("digest")])
data class Entry(
    @PrimaryKey val id: String,
    val payload: String,
    val digest: String,
    val created: Long,
    val pinned: Boolean = false,
    val deleted: Long = 0
) {
    fun item() = StashItem.fromJson(org.json.JSONObject(payload)).copy(pinned = pinned)
}

@Dao
interface StashDao {
    @Query("SELECT * FROM entries ORDER BY pinned DESC, created DESC, rowid DESC")
    fun all(): List<Entry>

    @Query("SELECT * FROM entries WHERE digest=:hash ORDER BY deleted ASC LIMIT 1")
    fun duplicate(hash: String): Entry?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(entry: Entry)

    @Query("UPDATE entries SET pinned = NOT pinned WHERE id=:id AND deleted=0")
    fun pin(id: String)

    @Query("UPDATE entries SET deleted=:now WHERE id=:id AND deleted=0")
    fun trash(id: String, now: Long)

    @Query("UPDATE entries SET deleted=0 WHERE deleted>=:since")
    fun undo(since: Long): Int

    @Query("UPDATE entries SET deleted=:now WHERE deleted=0 AND pinned=0 AND created<:before")
    fun expire(now: Long, before: Long)

    @Delete fun erase(entry: Entry)
}

@Database(entities = [Entry::class], version = 1, exportSchema = false)
abstract class StashDatabase : RoomDatabase() {
    abstract fun entries(): StashDao
}
