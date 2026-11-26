package com.aledari.arabicscreenagent.ui

import android.content.Context

/**
 * Shared local storage for runtime permission prompt history so both
 * [PermissionsActivity] and on-demand mic requests in [MainActivity] share denial state accurately.
 */
object PermissionPromptPrefs {
    private const val PREFS_NAME = "permission_prompt_prefs"

    const val KEY_NOTIFICATIONS = "notifications"
    const val KEY_MICROPHONE = "microphone"
    const val KEY_CAMERA = "camera"
    const val KEY_LOCATION = "location"

    fun load(context: Context, key: String): RuntimePermissionRecord {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return RuntimePermissionRecord(
            hasRequestedBefore = prefs.getBoolean("${key}_req", false),
            sawRationale = prefs.getBoolean("${key}_rat", false),
            deniedWithoutRationaleCount = prefs.getInt("${key}_cnt", 0)
        )
    }

    fun saveOutcome(
        context: Context,
        key: String,
        granted: Boolean,
        shouldShowRationale: Boolean
    ) {
        val updated = PermissionStatusResolver.recordPromptOutcome(
            granted = granted,
            shouldShowRationale = shouldShowRationale,
            previous = load(context, key)
        )
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("${key}_req", updated.hasRequestedBefore)
            .putBoolean("${key}_rat", updated.sawRationale)
            .putInt("${key}_cnt", updated.deniedWithoutRationaleCount)
            .apply()
    }
}
