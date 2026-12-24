package dev.freezerx.xposed.hook

/**
 * Small reflection helpers used by hook callbacks. Every helper returns null instead of
 * throwing, because a renamed field must only cost one signal, never crash system_server.
 */
object Reflect {
    fun field(obj: Any?, vararg names: String): Any? {
        if (obj == null) return null
        var type: Class<*>? = obj.javaClass
        while (type != null) {
            for (name in names) {
                val field = type!!.declaredFields.firstOrNull { it.name == name } ?: continue
                return try {
                    field.isAccessible = true
                    field.get(obj)
                } catch (_: Throwable) {
                    null
                }
            }
            type = type.superclass
        }
        return null
    }

    fun int(obj: Any?, vararg names: String): Int? = field(obj, *names) as? Int

    fun string(obj: Any?, vararg names: String): String? = field(obj, *names) as? String

    /** Reads a field holding a primitive int that may be boxed or unboxed. */
    fun call(obj: Any?, name: String): Any? {
        if (obj == null) return null
        return try {
            obj.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.isEmpty() }?.invoke(obj)
        } catch (_: Throwable) {
            null
        }
    }

    /** The enclosing instance of an inner class, reachable through the synthetic "this$0" field. */
    fun outer(obj: Any?): Any? = field(obj, "this\$0")

    fun staticMethod(className: String, name: String, loader: ClassLoader): java.lang.reflect.Method? = try {
        Class.forName(className, false, loader).methods.firstOrNull { it.name == name }?.apply { isAccessible = true }
    } catch (_: Throwable) {
        null
    }
}
