package dev.freezerx.xposed.hook

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Method

/**
 * What a hook callback may read and change about one framework call.
 *
 * Setting [result] before the original method runs both replaces its return value and prevents
 * it from running at all; [skipOriginal] does the same with a null result.
 */
class HookCall internal constructor(
    val thisObject: Any?,
    val args: Array<Any?>,
    initialResult: Any?,
    private val replaceResult: (Any?) -> Unit,
) {
    @Volatile
    var result: Any? = initialResult
        set(value) {
            field = value
            replaceResult(value)
        }

    fun skipOriginal() {
        result = null
    }

    /** The first argument of the given type, or null. */
    inline fun <reified T> arg(): T? = args.filterIsInstance<T>().firstOrNull()

    /** The first argument of the given type that is not [thisObject]. */
    inline fun <reified T> argument(): T? = args.firstOrNull { it is T && it !== thisObject } as? T
}

/** Installs callbacks on framework methods. Abstracted so the module logic can be tested without Xposed. */
interface HookInstaller {
    /**
     * Hooks [method]. [before] runs before the original, [after] once it has returned.
     * Callbacks must never throw into the framework; installers guard them.
     */
    fun hook(method: Method, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null)
}

/** [HookInstaller] on top of the Xposed API. */
class XposedHookInstaller(private val onError: (Method, Throwable) -> Unit) : HookInstaller {
    override fun hook(method: Method, before: ((HookCall) -> Unit)?, after: ((HookCall) -> Unit)?) {
        XposedBridge.hookMethod(
            method,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    before?.let { run(param, it) }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    after?.let { run(param, it) }
                }

                private fun run(param: MethodHookParam, callback: (HookCall) -> Unit) {
                    try {
                        callback(HookCall(param.thisObject, param.args, param.result) { param.result = it })
                    } catch (t: Throwable) {
                        onError(method, t)
                    }
                }
            },
        )
    }
}

/**
 * Installs hooks by spec id through a [dev.freezerx.xposed.compat.CompatResolver] and records
 * which ones are active. A spec that does not resolve on this ROM is skipped; that is normal
 * for version-specific hooks and is already logged by the resolver.
 */
class HookRegistrar(
    private val resolver: dev.freezerx.xposed.compat.CompatResolver,
    private val installer: HookInstaller,
    private val log: dev.freezerx.common.log.ModuleLogger,
) {
    private val installed = LinkedHashMap<String, String>()

    /** The hooks that are active, as "id → signature" lines for the status report. */
    val installedHooks: Map<String, String> = installed

    /**
     * Installs a hook. Returns false, without throwing, when the target is missing on this ROM
     * or cannot be hooked (the compiler inlines some methods, which Xposed rejects).
     */
    fun hook(id: String, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null): Boolean {
        val method = try {
            resolver.method(id)
        } catch (t: Throwable) {
            log.warn(TAG, "cannot resolve $id", t)
            null
        } ?: return false
        return try {
            installer.hook(method, before, after)
            installed[id] = "${method.declaringClass.name}.${method.name}(${method.parameterTypes.joinToString { it.name }})"
            true
        } catch (t: Throwable) {
            log.warn(TAG, "cannot hook $id", t)
            false
        }
    }

    /** Hooks the first of [ids] that is available on this ROM. */
    fun hookAny(ids: List<String>, before: ((HookCall) -> Unit)? = null, after: ((HookCall) -> Unit)? = null): Boolean =
        ids.firstOrNull { hook(it, before, after) } != null

    private companion object {
        const val TAG = "hooks"
    }
}
