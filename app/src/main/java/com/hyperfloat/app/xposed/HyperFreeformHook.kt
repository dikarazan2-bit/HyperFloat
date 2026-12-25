package com.hyperfloat.app.xposed

import android.app.AndroidAppHelper
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.annotation.Keep
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Embedded LSPosed hook for Lunaris OS / AxionOS / Evolution-X (com.libremobileos.freeform).
 *
 * Intercepts system Freeform launches from:
 * - Recents ("Freeform" button in com.android.launcher3)
 * - LMOFreeform's StartFreeformReceiver & LMOFreeformServiceManager.createWindow()
 * - SystemUI notification freeform broadcasts
 *
 * Cancels the stock LMOFreeform window (0ms, zero flicker) and forwards packageName + activityName
 * directly to HyperFloat's HyperOS 2.0 Floating Window engine!
 */
@Keep
class HyperFreeformHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            HYPERFLOAT_PKG -> hookSelfStatus(lpparam)
            LMO_FREEFORM_PKG -> hookLmoFreeform(lpparam)
            LAUNCHER3_PKG, SYSTEMUI_PKG -> hookFreeformBroadcastSenders(lpparam)
        }
    }

    private fun hookSelfStatus(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                "com.hyperfloat.app.xposed.HyperXposedStatus",
                lpparam.classLoader,
                "isModuleActive",
                XC_MethodReplacement.returnConstant(true)
            )
        }
    }

    private fun hookLmoFreeform(lpparam: XC_LoadPackage.LoadPackageParam) {
        // Hook 1: StartFreeformReceiver.onReceive(Context, Intent)
        runCatching {
            XposedHelpers.findAndHookMethod(
                "com.libremobileos.freeform.receiver.StartFreeformReceiver",
                lpparam.classLoader,
                "onReceive",
                Context::class.java,
                Intent::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val ctx = param.args[0] as? Context ?: return
                        val intent = param.args[1] as? Intent ?: return
                        if (intent.action != LMO_START_ACTION) return

                        val pkg = intent.getStringExtra("packageName") ?: return
                        val act = intent.getStringExtra("activityName")
                        val taskId = intent.getIntExtra("taskId", -1)
                        XposedBridge.log("$TAG: Intercepted StartFreeformReceiver -> $pkg/$act (taskId=$taskId)")
                        dispatchToHyperFloat(ctx, pkg, act, taskId)
                        // Cancel stock LMOFreeform completely!
                        param.result = null
                    }
                }
            )
        }.onFailure {
            XposedBridge.log("$TAG: StartFreeformReceiver hook skipped: ${it.message}")
        }

        // Hook 2: LMOFreeformServiceManager.createWindow(String, String, int, int, int, int, int)
        runCatching {
            XposedHelpers.findAndHookMethod(
                "com.libremobileos.freeform.LMOFreeformServiceManager",
                lpparam.classLoader,
                "createWindow",
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pkg = param.args[0] as? String ?: return
                        val act = param.args[1] as? String
                        val taskId = (param.args[3] as? Int) ?: -1
                        val ctx = AndroidAppHelper.currentApplication() ?: return
                        XposedBridge.log("$TAG: Intercepted LMOFreeformServiceManager.createWindow -> $pkg/$act (taskId=$taskId)")
                        dispatchToHyperFloat(ctx, pkg, act, taskId)
                        param.result = null
                    }
                }
            )
        }.onFailure {
            XposedBridge.log("$TAG: createWindow(7-arg) hook skipped: ${it.message}")
        }

        // Hook 3: LMOFreeformServiceManager.createWindow(PendingIntent, int, int, int)
        runCatching {
            XposedHelpers.findAndHookMethod(
                "com.libremobileos.freeform.LMOFreeformServiceManager",
                lpparam.classLoader,
                "createWindow",
                PendingIntent::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pi = param.args[0] as? PendingIntent ?: return
                        val pkg = pi.creatorPackage ?: return
                        val ctx = AndroidAppHelper.currentApplication() ?: return
                        XposedBridge.log("$TAG: Intercepted LMOFreeformServiceManager.createWindow(PendingIntent) -> $pkg")
                        dispatchToHyperFloat(ctx, pkg, null, -1)
                        param.result = null
                    }
                }
            )
        }.onFailure {
            XposedBridge.log("$TAG: createWindow(PendingIntent) hook skipped: ${it.message}")
        }
    }

    private fun hookFreeformBroadcastSenders(lpparam: XC_LoadPackage.LoadPackageParam) {
        val interceptor = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val intent = param.args.firstOrNull { it is Intent } as? Intent ?: return
                if (intent.action != LMO_START_ACTION) return
                val pkg = intent.getStringExtra("packageName") ?: return
                val act = intent.getStringExtra("activityName")
                val taskId = intent.getIntExtra("taskId", -1)
                val ctx = (param.thisObject as? Context) ?: AndroidAppHelper.currentApplication() ?: return

                XposedBridge.log("$TAG: Intercepted ${lpparam.packageName} START_FREEFORM -> $pkg/$act (taskId=$taskId)")
                dispatchToHyperFloat(ctx, pkg, act, taskId)
                // Prevent sending broadcast to stock com.libremobileos.freeform
                param.result = null
            }
        }

        runCatching {
            XposedBridge.hookAllMethods(ContextWrapper::class.java, "sendBroadcast", interceptor)
            XposedBridge.hookAllMethods(ContextWrapper::class.java, "sendBroadcastAsUser", interceptor)
        }.onFailure {
            XposedBridge.log("$TAG: ContextWrapper broadcast hook failed in ${lpparam.packageName}: ${it.message}")
        }
        runCatching {
            val ctxImpl = XposedHelpers.findClass("android.app.ContextImpl", lpparam.classLoader)
            XposedBridge.hookAllMethods(ctxImpl, "sendBroadcast", interceptor)
            XposedBridge.hookAllMethods(ctxImpl, "sendBroadcastAsUser", interceptor)
        }.onFailure {
            XposedBridge.log("$TAG: ContextImpl broadcast hook skipped in ${lpparam.packageName}: ${it.message}")
        }
    }

    private fun dispatchToHyperFloat(context: Context, packageName: String, activityName: String?, taskId: Int) {
        if (packageName == HYPERFLOAT_PKG) return
        runCatching {
            val redirect = Intent(ACTION_EXTERNAL_LAUNCH).apply {
                setPackage(HYPERFLOAT_PKG)
                putExtra("packageName", packageName)
                if (!activityName.isNullOrBlank()) putExtra("activityName", activityName)
                if (taskId > 0) putExtra("taskId", taskId)
                // 0x01000000 = Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND (ensures delivery even if frozen/cached)
                addFlags(
                    Intent.FLAG_INCLUDE_STOPPED_PACKAGES or
                        Intent.FLAG_RECEIVER_FOREGROUND or
                        0x01000000
                )
            }
            context.sendBroadcast(redirect)
        }.onFailure {
            XposedBridge.log("$TAG: Failed dispatching to HyperFloat: ${it.message}")
        }
    }

    companion object {
        private const val TAG = "HyperFloatXposed"
        private const val HYPERFLOAT_PKG = "com.hyperfloat.app"
        private const val LMO_FREEFORM_PKG = "com.libremobileos.freeform"
        private const val LAUNCHER3_PKG = "com.android.launcher3"
        private const val SYSTEMUI_PKG = "com.android.systemui"
        private const val LMO_START_ACTION = "com.libremobileos.freeform.START_FREEFORM"
        const val ACTION_EXTERNAL_LAUNCH = "com.hyperfloat.action.EXTERNAL_LAUNCH_FLOATING"
    }
}
