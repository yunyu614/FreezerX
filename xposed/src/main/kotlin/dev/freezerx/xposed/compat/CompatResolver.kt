package dev.freezerx.xposed.compat

import dev.freezerx.common.log.ModuleLogger
import java.lang.reflect.Method

/** Why a hook exists. A missing critical hook means the module cannot work; others only reduce features. */
enum class HookRole(val critical: Boolean) {
    /** Keeps the process table in step with the system. */
    REGISTRY(critical = true),

    /** Tells foreground from background. */
    FOREGROUND(critical = true),

    /** Freezes and thaws processes. */
    BACKEND(critical = true),

    /** Thaws a frozen app when the system is about to call into it. */
    THAW(false),

    /** Supplies the facts behind exemptions (audio, notifications, network, services). */
    EXEMPT(false),

    /** Protects frozen apps from ANR reports and timeouts. */
    SAFETY(false),
}

/** A method's name and parameter types, independent of where the information came from. */
data class MethodView(val name: String, val returnType: String, val paramTypes: List<String>)

/** Lists the methods a class declares. Implemented over live classes or over DEX files. */
interface TypeLookup {
    /** Null when the class does not exist on this system. */
    fun methodsOf(className: String): List<MethodView>?
}

/** [TypeLookup] over the classes loaded in system_server. */
class ReflectionTypeLookup(val loader: ClassLoader) : TypeLookup {
    override fun methodsOf(className: String): List<MethodView>? {
        val clazz = runCatching { Class.forName(className, false, loader) }.getOrNull() ?: return null
        // ACC_SYNTHETIC (0x1000) and ACC_BRIDGE (0x40) have no public accessor in Modifier on every JDK.
        return clazz.declaredMethods.filterNot { it.modifiers and (0x1000 or 0x40) != 0 }
            .map { MethodView(it.name, it.returnType.name, it.parameterTypes.map(Class<*>::getName)) }
    }

    /** The live [Method] matching [view] exactly, made accessible, or null. */
    fun findMethod(className: String, view: MethodView): Method? = runCatching {
        Class.forName(className, false, loader).declaredMethods.firstOrNull {
            it.name == view.name && it.returnType.name == view.returnType &&
                it.parameterTypes.map(Class<*>::getName) == view.paramTypes
        }?.apply { isAccessible = true }
    }.getOrNull()
}

/**
 * One method to hook, described by what it looks like rather than by an Android version.
 *
 * Parameter names are Java names as returned by [Class.getName] ("int", "java.lang.String").
 * Several candidate parameter lists may be given; the first one that matches a declared method
 * wins. "*" matches any single parameter, and a trailing "*" also accepts any number of extra
 * trailing parameters, which is how newer Android versions that append an argument still match.
 */
data class HookSpec(
    val id: String,
    val role: HookRole,
    val className: String,
    val method: String,
    val candidates: List<List<String>>,
    val minApi: Int = 31,
    val maxApi: Int = Int.MAX_VALUE,
    /** False for hooks that have an alternative, so a ROM without them is still usable. */
    val critical: Boolean = role.critical,
    val note: String = "",
)

sealed interface Resolution {
    /** The index of the candidate that matched, so callers can adapt to the variant found. */
    data class Found(val spec: HookSpec, val method: MethodView, val variant: Int) : Resolution {
        val signature: String get() = "${spec.className}.${method.name}(${method.methodParams})"
    }

    data class NotFound(val spec: HookSpec, val why: String) : Resolution
}

private val MethodView.methodParams: String get() = paramTypes.joinToString()

/**
 * Resolves every [HookSpec] against a class loader and remembers the outcome.
 *
 * Resolution happens once, at module start. A hook is installed only when its spec resolves;
 * a miss is logged and, for non-critical hooks, simply disables that feature. Nothing here can
 * throw into the caller.
 */
class CompatResolver(private val lookup: TypeLookup, private val log: ModuleLogger, private val api: Int) {
    private val cache = HashMap<String, Resolution>()

    /** All specs of [HookCatalog] valid for this API level, resolved. */
    fun resolveAll(): Map<String, Resolution> = HookCatalog.forApi(api).associate { it.id to resolve(it) }

    fun resolve(spec: HookSpec): Resolution = cache.getOrPut(spec.id) {
        val methods = runCatching { lookup.methodsOf(spec.className) }.getOrNull()
        if (methods == null) {
            log.log(
                if (spec.critical) dev.freezerx.common.log.LogLevel.ERROR else dev.freezerx.common.log.LogLevel.WARN,
                TAG, "hook target unavailable on API $api: ${spec.id} (class not found)${if (spec.note.isNotEmpty()) " — ${spec.note}" else ""}",
            )
            return@getOrPut Resolution.NotFound(spec, "class not found")
        }
        val named = methods.filter { it.name == spec.method }
        for ((index, candidate) in spec.candidates.withIndex()) {
            named.firstOrNull { matches(it.paramTypes, candidate) }?.let {
                log.debug(TAG, "resolved ${spec.id} variant $index: ${spec.className}.${it.name}(${it.paramTypes.joinToString()})")
                return@getOrPut Resolution.Found(spec, it, index)
            }
        }
        val declared = named.joinToString(" | ") { "(${it.paramTypes.joinToString()})" }
        log.log(
            if (spec.critical) dev.freezerx.common.log.LogLevel.ERROR else dev.freezerx.common.log.LogLevel.WARN,
            TAG, "hook target unavailable on API $api: ${spec.id} (no candidate matches; declared: $declared)",
        )
        Resolution.NotFound(spec, "no candidate matches; declared: $declared")
    }

    /** The live method for a spec, or null when it does not resolve on this ROM. */
    fun method(id: String): Method? {
        val spec = HookCatalog.byId(id) ?: return null
        if (api !in spec.minApi..spec.maxApi) return null
        val found = resolve(spec) as? Resolution.Found ?: return null
        return (lookup as? ReflectionTypeLookup)?.findMethod(spec.className, found.method) ?: run {
            log.warn(TAG, "${spec.id} resolved from ${lookup.javaClass.simpleName}, which cannot supply a live Method")
            null
        }
    }

    /** The class loader the framework is resolved against. */
    fun classLoader(): ClassLoader = (lookup as? ReflectionTypeLookup)?.loader ?: CompatResolver::class.java.classLoader

    /** Lines of text for the status report, one per spec. */
    fun report(): List<String> = HookCatalog.forApi(api).map { spec ->
        when (val r = resolve(spec)) {
            is Resolution.Found -> "OK   ${spec.id} [${spec.role}, variant ${r.variant}] ${r.signature}"
            is Resolution.NotFound -> "MISS ${spec.id} [${spec.role}${if (spec.critical) ", critical" else ""}] ${r.why}"
        }
    }

    companion object {
        private const val TAG = "compat"

        fun matches(actual: List<String>, candidate: List<String>): Boolean {
            val openTail = candidate.isNotEmpty() && candidate.last() == "*"
            val required = if (openTail) candidate.size - 1 else candidate.size
            if (actual.size < required) return false
            if (!openTail && actual.size != required) return false
            return candidate.indices.all { i -> candidate[i] == "*" || candidate[i] == actual[i] }
        }
    }
}
