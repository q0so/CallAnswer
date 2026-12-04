package com.autoanswer.recorder.shizuku

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** Builds a Context that behaves like the shell package, inside the Shizuku user service process. */
object ShellEnv {
    val context: Context by lazy { create() }

    private fun create(): Context {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
        try { Looper.prepareMainLooper() } catch (_: Throwable) { /* already prepared */ }

        val atClass = Class.forName("android.app.ActivityThread")
        val ctor = atClass.getDeclaredConstructor().apply { isAccessible = true }
        val at = ctor.newInstance()

        atClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, at)
        atClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(at, true)

        // Android 14+: a hand-made ActivityThread has no ConfigurationController -> NPE in getSystemContext().
        runCatching {
            val ccClass = Class.forName("android.app.ConfigurationController")
            val internal = Class.forName("android.app.ActivityThreadInternal")
            val cc = ccClass.getDeclaredConstructor(internal).apply { isAccessible = true }.newInstance(at)
            atClass.getDeclaredField("mConfigurationController").apply { isAccessible = true }.set(at, cc)
        }

        // Make ActivityThread.currentOpPackageName() return "com.android.shell".
        runCatching {
            val bindClass = Class.forName("android.app.ActivityThread\$AppBindData")
            val bc = bindClass.getDeclaredConstructor().apply { isAccessible = true }
            val data = bc.newInstance()
            val info = ApplicationInfo().apply { packageName = FakeContext.PACKAGE_NAME }
            bindClass.getDeclaredField("appInfo").apply { isAccessible = true }.set(data, info)
            atClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(at, data)
        }

        val sys = atClass.getDeclaredMethod("getSystemContext").invoke(at) as Context
        return FakeContext(sys)
    }
}
