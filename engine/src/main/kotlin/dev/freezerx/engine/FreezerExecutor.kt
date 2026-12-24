package dev.freezerx.engine

/**
 * Freezes and thaws a single process. Implementations must not throw into the engine;
 * they report failure through their return values instead.
 *
 * The engine only knows this interface. Concrete executors that need Android APIs live in the
 * hook layer; [CgroupV2Executor] is pure JVM and lives here.
 */
interface FreezerExecutor {
    /** Short name shown in the UI, e.g. "CachedAppOptimizer". */
    val name: String

    /** False when the executor cannot work on this device; the chain skips it. */
    val isAvailable: Boolean

    /** Returns null on success, otherwise a short description of the failure. */
    fun freeze(pid: Int, uid: Int): String?

    /** Returns true when the process is running again. */
    fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean
}

/** Outcome of a freeze attempt through an executor chain. */
data class FreezeOutcome(val executor: FreezerExecutor?, val error: String?) {
    val isSuccess: Boolean get() = executor != null && error == null

    companion object {
        fun success(executor: FreezerExecutor) = FreezeOutcome(executor, null)
    }
}

/**
 * Tries executors in order and skips ones that are unavailable or resting after failures.
 *
 * A resting executor is retried once [cooldownMs] has passed, so a transient failure does not
 * disable a good executor forever, and a permanently broken one stops costing time.
 */
class ExecutorChain(
    private val executors: List<FreezerExecutor>,
    private val cooldownMs: Long = 60_000,
    private val clock: () -> Long = System::currentTimeMillis,
) : FreezerExecutor {

    private class Health {
        var consecutiveFailures = 0
        var restUntil = 0L
    }

    private val health = HashMap<FreezerExecutor, Health>()
    private var lastUsed: FreezerExecutor? = null

    init {
        require(executors.isNotEmpty()) { "at least one executor is required" }
    }

    /** The executor that answered the last successful freeze; what the UI reports. */
    override val name: String
        get() = (lastUsed ?: executors.first { it.isAvailable }).name

    override val isAvailable: Boolean get() = executors.any { it.isAvailable }

    override fun freeze(pid: Int, uid: Int): String? {
        var lastError: String? = "no executor available"
        for (executor in executors) {
            if (!executor.isAvailable) continue
            val state = health.getOrPut(executor) { Health() }
            if (state.restUntil > clock()) continue
            val error = try {
                executor.freeze(pid, uid)
            } catch (t: Throwable) {
                "threw ${t.javaClass.simpleName}: ${t.message}"
            }
            if (error == null) {
                state.consecutiveFailures = 0
                state.restUntil = 0
                lastUsed = executor
                return null
            }
            lastError = "${executor.name}: $error"
            state.consecutiveFailures++
            if (state.consecutiveFailures >= FAILURES_BEFORE_REST) state.restUntil = clock() + cooldownMs
        }
        return lastError
    }

    override fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean {
        // Thawing must succeed if at all possible, so resting executors are still consulted.
        for (executor in executors) {
            if (!executor.isAvailable) continue
            val thawed = try {
                executor.thaw(pid, uid, reason)
            } catch (t: Throwable) {
                false
            }
            if (thawed) return true
        }
        return false
    }

    /** Names of executors currently resting, for diagnostics. */
    fun resting(): List<String> =
        health.filterValues { it.restUntil > clock() }.keys.map { it.name }

    private companion object {
        const val FAILURES_BEFORE_REST = 3
    }
}

/**
 * Freezes by writing the cgroup v2 freezer file of the process, the same file the system
 * freezer uses. Works on any device with cgroup v2 and a writable freezer controller.
 */
class CgroupV2Executor(
    private val cgroupRoot: String = "/sys/fs/cgroup",
    private val write: (String, String) -> Unit = { path, value -> java.io.File(path).writeText(value) },
) : FreezerExecutor {

    override val name = "CgroupV2"
    override val isAvailable: Boolean =
        java.io.File("$cgroupRoot/apps").isDirectory ||
            java.io.File("$cgroupRoot/uid_0").isDirectory ||
            java.io.File("$cgroupRoot/cgroup.controllers").isFile

    fun freezeFile(pid: Int, uid: Int): String {
        val appsPath = "$cgroupRoot/apps/uid_$uid/pid_$pid/cgroup.freeze"
        val directPath = "$cgroupRoot/uid_$uid/pid_$pid/cgroup.freeze"
        return when {
            java.io.File(appsPath).exists() -> appsPath
            java.io.File(directPath).exists() -> directPath
            else -> appsPath
        }
    }

    override fun freeze(pid: Int, uid: Int): String? = runCatching {
        write(freezeFile(pid, uid), "1")
        null
    }.getOrElse { "cannot write cgroup.freeze: ${it.message}" }

    override fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean = runCatching {
        write(freezeFile(pid, uid), "0")
        true
    }.getOrDefault(false)
}
