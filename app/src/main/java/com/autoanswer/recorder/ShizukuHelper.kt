package com.autoanswer.recorder

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.autoanswer.recorder.shizuku.CallAudioService
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

object ShizukuHelper {
    private const val REQ = 4242
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

    @Volatile var service: ICallAudioService? = null
        private set

    var running by mutableStateOf(false)
    var granted by mutableStateOf(false)
    var bound by mutableStateOf(false)
    var probe by mutableStateOf("Not checked yet")
    var testing by mutableStateOf(false)
    var testResult by mutableStateOf("")

    /** One-tap device preparation (WhatsApp/Telegram answering on Poco/Xiaomi etc.). */
    var preparing by mutableStateOf(false)
    var prepareResult by mutableStateOf("")
    var prepareVersion by mutableIntStateOf(0)      // bumps when it finishes so the UI re-checks its status rows

    private lateinit var appCtx: Context
    private var inited = false

    private val onBinder = Shizuku.OnBinderReceivedListener { refresh(); bind() }
    private val onDead = Shizuku.OnBinderDeadListener {
        running = false; granted = false; bound = false; service = null
    }
    private val onPerm = Shizuku.OnRequestPermissionResultListener { _, result ->
        granted = result == PackageManager.PERMISSION_GRANTED
        if (granted) bind()
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = ICallAudioService.Stub.asInterface(binder)
            bound = true
            SessionLog.add("Shizuku user service connected")
            probeNow()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null; bound = false
            SessionLog.add("Shizuku user service disconnected")
        }
    }

    fun init(ctx: Context) {
        if (inited) return
        inited = true
        appCtx = ctx.applicationContext
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        Shizuku.addBinderDeadListener(onDead)
        Shizuku.addRequestPermissionResultListener(onPerm)
    }

    fun installed(): Boolean = try {
        appCtx.packageManager.getPackageInfo(SHIZUKU_PKG, 0); true
    } catch (_: Throwable) { false }

    fun openShizukuApp(): Intent? = appCtx.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)

    fun refresh() {
        running = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
        granted = running && try {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) { false }
    }

    fun requestPermission() {
        try { if (Shizuku.pingBinder()) Shizuku.requestPermission(REQ) } catch (_: Throwable) {}
    }

    // version(2): the AIDL interface changed, so Shizuku must start a fresh user-service process.
    private fun args() = Shizuku.UserServiceArgs(
        ComponentName(appCtx.packageName, CallAudioService::class.java.name)
    ).daemon(false).processNameSuffix("callaudio").debuggable(BuildConfig.DEBUG).version(2)

    fun bind() {
        refresh()
        if (!running || !granted || service != null) return
        try { Shizuku.bindUserService(args(), conn) }
        catch (t: Throwable) { SessionLog.add("bindUserService failed: ${t.message}") }
    }

    fun unbind() {
        try { Shizuku.unbindUserService(args(), conn, true) } catch (_: Throwable) {}
        service = null; bound = false
    }

    fun probeNow() {
        val s = service ?: run { probe = "Service not connected"; return }
        thread {
            probe = try { s.probe() } catch (t: Throwable) { "probe error: ${t.message}" }
            SessionLog.add("Probe: $probe")
        }
    }

    @Suppress("DEPRECATION")
    fun runSelfTest(ctx: Context) {
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager
        val state = try { tm.callState } catch (_: Throwable) { -1 }
        if (state == android.telephony.TelephonyManager.CALL_STATE_IDLE) {
            testResult = "No active call. Start any call (outgoing is fine), wait until it connects, then press the button."
            return
        }
        val s = service ?: run { testResult = "Shizuku service is not connected"; return }
        testing = true
        testResult = "Running (about 12 seconds)..."
        thread {
            val a = try { s.selfTest(true, Prefs.audioMode, Prefs.outputType) } catch (t: Throwable) { "error: ${t.message}" }
            val b = try { s.selfTest(false, Prefs.audioMode, Prefs.outputType) } catch (t: Throwable) { "error: ${t.message}" }
            testResult = "=== Mic muted ===\n$a\n\n=== Mic NOT muted ===\n$b"
            SessionLog.add("Self-test:\n$testResult")
            testing = false
        }
    }

    /**
     * Uses Shizuku (shell privileges) to remove the usual blockers on Poco/Xiaomi/HyperOS and Android 13+:
     * battery limits, background-start and lock-screen permissions, "restricted settings",
     * notification-listener access and the accessibility fallback.
     */
    fun prepareDevice() {
        if (preparing) return
        val s = service ?: run {
            prepareResult = "Shizuku is not connected. Start Shizuku and allow this app first."
            return
        }
        preparing = true
        prepareResult = "Working..."
        thread {
            val pkg = appCtx.packageName
            val res = try {
                s.prepareDevice(
                    pkg,
                    "$pkg/${VoipAnswerService::class.java.name}",
                    "$pkg/${AnswerAccessibilityService::class.java.name}"
                )
            } catch (t: Throwable) { "error: ${t.message}" }
            SessionLog.add("Device setup:\n$res")
            prepareResult = res
            preparing = false
            prepareVersion++
        }
    }

    /** Blocks (call from a worker thread). */
    fun awaitService(timeoutMs: Long): ICallAudioService? {
        val end = System.currentTimeMillis() + timeoutMs
        while (service == null && System.currentTimeMillis() < end) {
            bind()
            Thread.sleep(150)
        }
        return service
    }
}
