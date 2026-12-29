package com.pocketdrop.app

import android.content.Context
import androidx.core.content.edit

object AppPrefs {
    private const val PREF_NAME = "pocketdrop_prefs"
    private const val KEY_CONFIRM_REMOVE = "confirm_remove_after_drag"
    private const val KEY_AUTO_CAPTURE_PHOTOS = "auto_capture_new_photos"

    fun isConfirmRemoveEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CONFIRM_REMOVE, true)

    fun setConfirmRemoveEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_CONFIRM_REMOVE, enabled) }
    }

    fun isAutoCapturePhotosEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CAPTURE_PHOTOS, false)

    fun setAutoCapturePhotosEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTO_CAPTURE_PHOTOS, enabled) }
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    fun edge(c: Context) = prefs(c).getBoolean("edge", true)
    fun ttl(c: Context) = prefs(c).getLong("ttl", 0)
    fun hidden(c: Context) = prefs(c).getStringSet("hidden", emptySet()).orEmpty()
    fun update(c: Context, edge: Boolean, ttl: Long, hidden: Set<String>) {
        prefs(c).edit {
            putBoolean("edge", edge)
            putLong("ttl", ttl)
            putStringSet("hidden", hidden)
        }
        StashRepository.schedule(c)
    }
}
