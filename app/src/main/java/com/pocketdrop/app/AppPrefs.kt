package com.pocketdrop.app

import android.content.Context

object AppPrefs {
    private const val PREF_NAME = "pocketdrop_prefs"
    private const val KEY_CONFIRM_REMOVE = "confirm_remove_after_drag"

    fun isConfirmRemoveEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CONFIRM_REMOVE, true)

    fun setConfirmRemoveEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONFIRM_REMOVE, enabled)
            .apply()
    }
}
