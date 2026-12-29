package dev.freezerx.xposed.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.TrafficStats
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityManager
import dev.freezerx.common.ipc.Ipc
import dev.freezerx.common.log.ModuleLogger
import dev.freezerx.engine.AppSignals
import dev.freezerx.engine.FreezerEngine

/**
 * Keeps what the module knows about every app beyond its processes and feeds it to the engine.
 *
 * The engine only acts on [AppSignals]. This center is the single place where those signals are
 * produced: static roles (launcher, keyboard, accessibility service, the management app) come
 * from [RoleResolver], and live facts (audio, notifications, network, foreground services,
 * visible windows) arrive from hooks and from periodic [SignalPoll]s.
 *
 * All methods must be called on the module's engine thread.
 */
class SignalCenter(
    private val engine: FreezerEngine,
    private val roles: RoleResolver,
    private val polls: List<SignalPoll>,
) {
    private class Entry(var packageName: String, var signals: AppSignals)

    private val entries = HashMap<Int, Entry>()

    /** Learns about an app. Safe to call again for the same uid; it only refreshes the name. */
    fun track(uid: Int, packageName: String) {
        entries.getOrPut(uid) { Entry(packageName, AppSignals()) }.packageName = packageName
    }

    fun forget(uid: Int) {
        entries.remove(uid)
    }

    /** Replaces one fact for an app and tells the engine. Unknown apps are tracked first. */
    fun set(uid: Int, packageName: String, change: (AppSignals) -> AppSignals) {
        track(uid, packageName)
        val entry = entries.getValue(uid)
        entry.signals = change(entry.signals)
        push(uid)
    }

    /** Re-applies the static roles and every polled fact to all tracked apps. */
    fun refreshAll() {
        roles.refresh()
        for (poll in polls) {
            if (poll.isAvailable) poll.refresh()
        }
        for (uid in entries.keys.toList()) {
            val entry = entries.getValue(uid)
            var signals = roles.applyTo(uid, entry.signals)
            for (poll in polls) {
                if (poll.isAvailable) signals = poll.applyTo(uid, signals)
            }
            entry.signals = signals
            push(uid)
        }
    }

    private fun push(uid: Int) {
        val entry = entries[uid] ?: return
        engine.updateSignals(uid, entry.packageName, entry.signals)
    }
}

/** A fact that is read by polling rather than from a hook. */
interface SignalPoll {
    /** False when the source does not work on this device; the poll is then skipped. */
    val isAvailable: Boolean

    /** Gathers fresh data once per cycle. */
    fun refresh()

    /** Folds this cycle's data into the signals of one app. */
    fun applyTo(uid: Int, signals: AppSignals): AppSignals
}

/**
 * Finds apps that must never be frozen because of the role they play: the default home app,
 * the current keyboard and enabled accessibility services.
 *
 * Roles are re-read at most every [CACHE_MS]; resolving them talks to the package manager, which
 * is too slow to do on every signal update.
 *
 * TODO(handoff): on Android 17 confirm `queryIntentActivitiesAsUser` and the
 * `Settings.Secure.DEFAULT_INPUT_METHOD` key still behave as on earlier releases; both are
 * hidden or semi-hidden APIs. If a lookup fails the corresponding role is simply not protected,
 * which is logged at debug level.
 */
class RoleResolver(private val contextProvider: () -> Context?, private val log: ModuleLogger) {
    private class Roles(val launchers: Set<String>, val keyboards: Set<String>, val accessibility: Set<String>) {
        val all: Set<String> get() = launchers + keyboards + accessibility
    }

    private var cached = Roles(emptySet(), emptySet(), emptySet())
    private var cachedAt = 0L

    /** Reads the role holders again if the cache has expired. */
    fun refresh() {
        val app = contextProvider() ?: return
        val now = System.currentTimeMillis()
        if (now - cachedAt < CACHE_MS) return
        val launchers = HashSet<String>()
        val keyboards = HashSet<String>()
        val accessibility = HashSet<String>()
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = resolveHomeApps(app, home)
            resolved.forEach { info -> info.activityInfo?.packageName?.let(launchers::add) }
        } catch (t: Throwable) {
            log.debug(TAG, "cannot resolve home apps: $t")
        }
        try {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')?.takeIf { it.isNotBlank() }?.let(keyboards::add)
        } catch (t: Throwable) {
            log.debug(TAG, "cannot resolve the default keyboard: $t")
        }
        try {
            app.getSystemService(AccessibilityManager::class.java)
                ?.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK)
                ?.forEach { info -> info.resolveInfo.serviceInfo?.packageName?.let(accessibility::add) }
        } catch (t: Throwable) {
            log.debug(TAG, "cannot resolve accessibility services: $t")
        }
        cached = Roles(launchers, keyboards, accessibility)
        cachedAt = now
    }

    fun applyTo(uid: Int, signals: AppSignals): AppSignals {
        val packages = packagesOf(uid)
        val roles = cached
        return signals.copy(
            launcher = packages.any { it in roles.launchers },
            inputMethod = packages.any { it in roles.keyboards },
            accessibility = packages.any { it in roles.accessibility },
            self = Ipc.MANAGEMENT_PACKAGE in packages,
        )
    }

    /**
     * Resolves the home apps of every user. `queryIntentActivitiesAsUser` is hidden, so it is
     * called reflectively; when that fails the public call covers the current user only.
     */
    private fun resolveHomeApps(app: Context, home: Intent): List<ResolveInfo> = runCatching {
        val method = app.packageManager.javaClass.methods.firstOrNull {
            it.name == "queryIntentActivitiesAsUser" && it.parameterTypes.size == 3
        } ?: throw NoSuchMethodException("queryIntentActivitiesAsUser")
        method.invoke(app.packageManager, home, PackageManager.MATCH_DEFAULT_ONLY, USER_ALL) as? List<ResolveInfo> ?: emptyList()
    }.getOrElse {
        log.debug(TAG, "listing home apps of all users failed; using the current user")
        app.packageManager.queryIntentActivities(home, 0)
    }

    private fun packagesOf(uid: Int): List<String> {
        val app = contextProvider() ?: return emptyList()
        return runCatching { app.packageManager.getPackagesForUid(uid)?.toList().orEmpty() }.getOrDefault(emptyList())
    }

    private companion object {
        const val TAG = "roles"
        const val CACHE_MS = 10_000L

        /** UserHandle.USER_ALL: a hidden constant meaning "every user". */
        const val USER_ALL = -1

        /** AccessibilityManager.FEEDBACK_ALL_MASK: every kind of accessibility feedback. */
        const val FEEDBACK_ALL_MASK = -1
    }
}

/**
 * Reports apps that show an ongoing notification, by asking the notification service for the
 * active notifications. Polling is used instead of a hook because notification internals differ
 * heavily between versions, while the `getActiveNotifications(String)` binder call has kept the
 * same shape from Android 12 through 17 (confirmed in the system jars of 14, 16 and 17).
 */
class OngoingNotificationPoll(private val log: ModuleLogger) : SignalPoll {
    private var ongoing = emptySet<Int>()
    private var unavailable = false

    override val isAvailable: Boolean get() = !unavailable

    override fun refresh() {
        try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "notification") as? android.os.IBinder ?: throw IllegalStateException("no notification service")
            val stub = Class.forName("android.app.INotificationManager\$Stub")
            val manager = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
            val method = manager.javaClass.methods.firstOrNull {
                it.name == "getActiveNotifications" && it.parameterTypes.size == 1 && it.parameterTypes[0] == String::class.java
            } ?: throw NoSuchMethodException("INotificationManager.getActiveNotifications(String)")
            val active = method.invoke(manager, null as String?) as? Array<*> ?: emptyArray<Any>()
            ongoing = active.filterIsInstance<StatusBarNotification>().filter { it.isOngoing }.map { it.uid }.toSet()
        } catch (t: Throwable) {
            // One failure is not conclusive; repeated failures stop the poll and free the thread.
            failures++
            if (failures >= MAX_FAILURES) {
                unavailable = true
                log.warn(TAG, "ongoing notifications cannot be read; exemption disabled", t)
            }
        }
    }

    override fun applyTo(uid: Int, signals: AppSignals) = signals.copy(ongoingNotification = uid in ongoing)

    private var failures = 0

    private companion object {
        const val TAG = "notifications"
        const val MAX_FAILURES = 5
    }
}

/**
 * Reports apps that transferred more than a threshold of data since the previous poll, using the
 * per-uid byte counters of the platform. Counters are only read for apps whose rule asks for the
 * network exemption, so the usual app costs nothing here.
 *
 * TODO(handoff): `TrafficStats.getUidRxBytes` returns UNSUPPORTED on some devices, whereupon
 * this poll disables itself; confirm on the target devices. An eBPF or netlink-based source in
 * the kernel module would be the replacement.
 */
class NetworkActivityPoll(private val engine: FreezerEngine, private val log: ModuleLogger) : SignalPoll {
    private var last = HashMap<Int, Long>()
    private var active = emptySet<Int>()
    private var unavailable = false

    override val isAvailable: Boolean get() = !unavailable

    override fun refresh() {
        val now = HashMap<Int, Long>()
        val busy = HashSet<Int>()
        for (uid in engine.trackedUids()) {
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
                unavailable = true
                log.warn(TAG, "per-uid traffic counters are unsupported; network exemption disabled")
                return
            }
            val total = rx + tx
            val previous = last[uid]
            if (previous != null && total - previous >= THRESHOLD_BYTES) busy += uid
            now[uid] = total
        }
        last = now
        active = busy
    }

    override fun applyTo(uid: Int, signals: AppSignals): AppSignals {
        val wanted = engine.currentConfig.ruleFor(engine.packageNameOf(uid) ?: "").networkActiveExempt
        return signals.copy(networkActive = wanted && uid in active)
    }

    private companion object {
        const val TAG = "network"

        /** Bytes within one poll interval that count as "active". */
        const val THRESHOLD_BYTES = 64L * 1024
    }
}

/** The system context of system_server, used for package and service lookups. */
object SystemContext {
    fun get(): Context? {
        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val current = at.getMethod("currentActivityThread").invoke(null)
            val ctx = current?.let { at.getMethod("getSystemContext").invoke(it) as? Context }
            if (ctx != null) return ctx
        }
        return runCatching {
            val globals = Class.forName("android.app.AppGlobals")
            globals.getMethod("getInitialApplication").invoke(null) as? Context
        }.getOrNull()
    }
}
