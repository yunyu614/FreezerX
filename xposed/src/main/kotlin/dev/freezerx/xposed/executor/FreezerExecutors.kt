package dev.freezerx.xposed.executor

import dev.freezerx.common.config.FreezeMode
import dev.freezerx.common.log.ModuleLogger
import dev.freezerx.engine.CgroupV2Executor
import dev.freezerx.engine.ExecutorChain
import dev.freezerx.engine.FreezerExecutor
import dev.freezerx.engine.ThawReason
import dev.freezerx.xposed.compat.CompatResolver
import dev.freezerx.xposed.compat.HookCatalog
import dev.freezerx.xposed.compat.Resolution
import dev.freezerx.xposed.hook.Reflect
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Freezes through the framework's own CachedAppOptimizer.
 *
 * Verified against real API 34, 36 and 37 system jars:
 *  - On Android 17 (API 37), ProcessRecord extends com.android.server.am.psc.ProcessRecordInternal,
 *    and CachedAppOptimizer.freezeAppAsyncLSP / unfreezeAppLSP still accept ProcessRecord.
 *  - On Android 14–16, mCachedAppOptimizer lives on ActivityManagerService.mOomAdjuster;
 *    on Android 17 it moved directly onto ActivityManagerService.mCachedAppOptimizer.
 */
class CachedAppOptimizerExecutor(
    private val resolver: CompatResolver,
    private val recordOf: (Int) -> Any?,
    private val capturedOptimizer: () -> Any?,
    private val log: ModuleLogger,
) : FreezerExecutor {
    override val name = "CachedAppOptimizer"

    private val freezeMethod: Method? = resolver.method("cachedAppOptimizer.freezeAppAsyncLSP")
    private val thawMethod: Method? = resolver.method("cachedAppOptimizer.unfreezeAppLSP")
    private val thawVariant = (resolver.resolve(
        HookCatalog.byId("cachedAppOptimizer.unfreezeAppLSP")!!,
    ) as? Resolution.Found)?.variant
    private val loader: ClassLoader = resolver.classLoader()

    @Volatile
    private var cachedOptimizer: Any? = null

    override val isAvailable: Boolean
        get() = freezeMethod != null && thawMethod != null

    override fun freeze(pid: Int, uid: Int): String? {
        val target = resolveOptimizer() ?: return "CachedAppOptimizer instance not found"
        val record = recordOf(pid) ?: return "no ProcessRecord for pid $pid"
        return try {
            freezeMethod!!.invoke(target, record)
            null
        } catch (t: Throwable) {
            "freezeAppAsyncLSP failed: ${t.cause ?: t}"
        }
    }

    override fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean {
        val target = resolveOptimizer() ?: return false
        val record = recordOf(pid) ?: return false
        return try {
            when (thawVariant) {
                1 -> thawMethod!!.invoke(target, record, "FreezerX:$reason") // Android 14
                2 -> thawMethod!!.invoke(target, record, 0) // Android 15–17
                3 -> thawMethod!!.invoke(target, record, 0, true)
                else -> thawMethod!!.invoke(target, record) // Android 12–13
            }
            true
        } catch (t: Throwable) {
            log.warn(TAG, "unfreezeAppLSP failed for pid $pid", t)
            false
        }
    }

    private fun resolveOptimizer(): Any? {
        cachedOptimizer?.let { return it }
        capturedOptimizer()?.let {
            cachedOptimizer = it
            return it
        }
        val ams = runCatching {
            val sm = Class.forName("android.os.ServiceManager", false, loader)
            sm.getMethod("getService", String::class.java).invoke(null, "activity")
        }.getOrNull() ?: return null
        // Android 17 keeps mCachedAppOptimizer directly on AMS; Android 12–16 keep it on mOomAdjuster.
        val found = Reflect.field(ams, "mCachedAppOptimizer")
            ?: Reflect.field(Reflect.field(ams, "mOomAdjuster"), "mCachedAppOptimizer")
        if (found != null) cachedOptimizer = found
        return found
    }

    private companion object {
        const val TAG = "executor"
    }
}

/** Freezes with the process freeze API on which the framework's own freezer is built. */
class ProcessApiExecutor(private val loader: ClassLoader) : FreezerExecutor {
    override val name = "ProcessApi"

    private val setProcessFrozen: Method? = runCatching {
        Class.forName("android.os.Process", false, loader).getDeclaredMethod(
            "setProcessFrozen",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
    }.getOrNull()

    override val isAvailable: Boolean get() = setProcessFrozen != null

    override fun freeze(pid: Int, uid: Int): String? = try {
        setProcessFrozen!!.invoke(null, pid, uid, true)
        null
    } catch (t: Throwable) {
        "setProcessFrozen(freeze) failed: ${t.cause ?: t}"
    }

    override fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean = try {
        setProcessFrozen!!.invoke(null, pid, uid, false)
        true
    } catch (t: Throwable) {
        false
    }
}

/**
 * Optionally freezes and unfreezes a process's binder interface alongside the cgroup freeze.
 *
 * Uses `Freezer.nativeFreezeBinder` on Android 16–17 and `CachedAppOptimizer.freezeBinder` on
 * Android 12–15. Refuses to freeze binder when no kernel wake-up channel is connected, because
 * without kernel-assisted thaw a synchronous binder call into a binder-frozen process stalls
 * the caller until timeout.
 */
class BinderFreezeDecorator(
    private val delegate: FreezerExecutor,
    resolver: CompatResolver,
    private val kernelReady: () -> Boolean,
    private val log: ModuleLogger,
) : FreezerExecutor {
    private val freezeBinderMethod: Method? =
        resolver.method("freezer.nativeFreezeBinder") ?: resolver.method("cachedAppOptimizer.freezeBinder")
    private val paramCount: Int = freezeBinderMethod?.parameterTypes?.size ?: 0
    private var warnedNoKernel = false

    override val name: String
        get() = if (freezeBinderMethod != null && kernelReady()) "${delegate.name}+Binder" else delegate.name

    override val isAvailable: Boolean get() = delegate.isAvailable

    override fun freeze(pid: Int, uid: Int): String? {
        val error = delegate.freeze(pid, uid)
        if (error != null) return error
        if (freezeBinderMethod == null) return null
        if (!kernelReady()) {
            if (!warnedNoKernel) {
                warnedNoKernel = true
                log.warn(TAG, "binderFreeze skipped: no kernel wake-up channel connected")
            }
            return null
        }
        invokeBinderFreeze(pid, freeze = true)
        return null
    }

    override fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean {
        if (freezeBinderMethod != null) invokeBinderFreeze(pid, freeze = false)
        return delegate.thaw(pid, uid, reason)
    }

    private fun invokeBinderFreeze(pid: Int, freeze: Boolean) {
        val method = freezeBinderMethod ?: return
        if (!Modifier.isStatic(method.modifiers)) return
        try {
            when (paramCount) {
                3 -> method.invoke(null, pid, freeze, BINDER_TIMEOUT_MS)
                2 -> method.invoke(null, pid, freeze)
            }
        } catch (t: Throwable) {
            log.debug(TAG, "freezeBinder(pid=$pid, freeze=$freeze) failed: ${t.cause ?: t}")
        }
    }

    private companion object {
        const val TAG = "binder-freeze"
        const val BINDER_TIMEOUT_MS = 100
    }
}

/** Builds the executor chain that matches the configured freeze mode and binder freeze option. */
object FreezerExecutors {
    fun create(
        mode: FreezeMode,
        binderFreeze: Boolean,
        resolver: CompatResolver,
        recordOf: (Int) -> Any?,
        capturedOptimizer: () -> Any?,
        kernelReady: () -> Boolean,
        log: ModuleLogger,
    ): FreezerExecutor {
        val framework = CachedAppOptimizerExecutor(resolver, recordOf, capturedOptimizer, log)
        val processApi = ProcessApiExecutor(resolver.classLoader())
        val cgroup = CgroupV2Executor()
        val chain = when (mode) {
            FreezeMode.AUTO -> listOf(framework, processApi, cgroup)
            FreezeMode.CACHED_APP_OPTIMIZER -> listOf(framework, processApi)
            FreezeMode.PROCESS_API -> listOf(processApi, cgroup)
            FreezeMode.CGROUP_V2 -> listOf(cgroup, processApi)
        }
        val base = ExecutorChain(chain.filter { it.isAvailable }.ifEmpty { listOf(cgroup) })
        return if (binderFreeze) BinderFreezeDecorator(base, resolver, kernelReady, log) else base
    }
}
