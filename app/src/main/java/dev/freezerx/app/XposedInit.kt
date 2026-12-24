package dev.freezerx.app

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.freezerx.xposed.hook.XposedHookInstaller
import dev.freezerx.xposed.runtime.SystemServerModule
import java.lang.reflect.Method

/**
 * LSPosed entry point. It only starts [SystemServerModule]; all logic lives in the libraries so
 * that it can be compiled and reviewed without the Xposed API.
 */
class XposedInit : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        // The module works exclusively inside system_server, where the activity manager lives.
        if (lpparam.packageName != SYSTEM_SERVER_PACKAGE) return
        val installer = XposedHookInstaller { method: Method, error: Throwable ->
            XposedBridge.log("[FreezerX] callback on ${method.declaringClass.name}.${method.name} failed")
            XposedBridge.log(error)
        }
        if (SystemServerModule.boot(lpparam.classLoader, installer, XposedBridge::log) == null) {
            XposedBridge.log("[FreezerX] the module did not start; see the log above")
        }
    }

    private companion object {
        const val SYSTEM_SERVER_PACKAGE = "android"
    }
}
