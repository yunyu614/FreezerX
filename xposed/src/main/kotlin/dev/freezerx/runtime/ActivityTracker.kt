package dev.freezerx.xposed.runtime

import dev.freezerx.engine.FreezerEngine
import java.util.IdentityHashMap

/**
 * Turns per-activity state changes into per-app foreground and background transitions.
 *
 * An app counts as being in the foreground while it has at least one activity that is resumed,
 * pausing or paused. A paused activity is still visible (behind a dialog, or in picture-in-
 * picture), so freezing its process would be visible to the user. The app goes to the
 * background when its last such activity moves on.
 *
 * Activity records are compared by identity: the same record can change state many times.
 * Not thread-safe by itself; it is only used on the module's engine thread.
 */
class ActivityTracker(private val engine: FreezerEngine) {
    private val foregroundActivities = IdentityHashMap<Int, MutableSet<Any>>()

    fun onActivityState(uid: Int, packageName: String, activity: Any, state: String) {
        val activities = foregroundActivities.getOrPut(uid) { newSet() }
        if (state in FOREGROUND_STATES) {
            val becameVisible = activities.add(activity) && activities.size == 1
            if (becameVisible) engine.onForeground(uid, packageName)
            return
        }
        activities.remove(activity)
        if (activities.isEmpty()) {
            foregroundActivities.remove(uid)
            engine.onBackground(uid, packageName)
        }
    }

    /** Drops what is tracked for a uid without emitting events, e.g. when its last process died. */
    fun forget(uid: Int) {
        foregroundActivities.remove(uid)
    }

    private fun newSet() = java.util.Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

    companion object {
        /** Names of the ActivityRecord state constants that mean "visible to the user". */
        val FOREGROUND_STATES = setOf("RESUMED", "PAUSING", "PAUSED")
    }
}
