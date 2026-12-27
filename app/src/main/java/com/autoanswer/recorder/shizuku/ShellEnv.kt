package com.autoanswer.recorder.shizuku

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Builds a Context that behaves like the shell package, inside the Shizuku user service process.
 * Vendors change ActivityThread internals (Samsung One UI in particular), so several strategies are tried in turn;
 * [how] tells which one worked and is shown in the device report.
 */
object ShellEnv {
    @Volatile var how: String = "not created yet"
        private set

    val context: Context by lazy { create() }

    private fun create(): Context {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
        try { Looper.prepareMainLooper() } catch (_: Throwable) { /* already prepared */ }
        val atClass = Class.forName("android.app.ActivityThread")

        val errors = StringBuilder()

        // Strategy 1: hand-made ActivityThread (works on AOSP and Pixel/Xiaomi)
        try {
            val c = fromManualThread(atClass)
            how = "manual ActivityThread"
            fixAttribution(atClass, c)
            return c
        } catch (t: Throwable) {
            errors.append("manual: ${t.javaClass.simpleName}: ${t.message}; ")
        }

        // Strategy 2: let the framework build the system thread itself (what scrcpy does; robust on Samsung)
        try {
            val at = atClass.getMethod("systemMain").invoke(null)
            val sys = atClass.getMethod("getSystemContext").invoke(at) as Context
            how = "ActivityThread.systemMain"
            val c = FakeContext(sys)
            fixAttribution(atClass, c)
            return c
        } catch (t: Throwable) {
            errors.append("systemMain: ${t.javaClass.simpleName}: ${t.cause?.message ?: t.message}; ")
        }

        // Strategy 3: an ActivityThread that already exists in this process
        try {
            val at = atClass.getMethod("currentActivityThread").invoke(null)
                ?: error("no current ActivityThread")
            val sys = atClass.getMethod("getSystemContext").invoke(at) as Context
            how = "currentActivityThread"
            val c = FakeContext(sys)
            fixAttribution(atClass, c)
            return c
        } catch (t: Throwable) {
            errors.append("current: ${t.javaClass.simpleName}: ${t.message}")
        }
        how = "FAILED"
        throw IllegalStateException("could not create a shell Context ($errors)")
    }

    /**
     * Android 16 checks that the package named in an audio client's attribution is really the calling uid's:
     * make the thread's "initial application" use the shell context, so tracks and audio policies are accepted.
     */
    private fun fixAttribution(atClass: Class<*>, ctx: Context) {
        runCatching {
            val at = atClass.getMethod("currentActivityThread").invoke(null) ?: return
            val app = android.app.Application()
            val baseField = android.content.ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }
            baseField.set(app, ctx)
            atClass.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(at, app)
        }
    }

    private fun fromManualThread(atClass: Class<*>): Context {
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
