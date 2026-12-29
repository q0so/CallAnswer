package com.autoanswer.recorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private var tick by mutableIntStateOf(0)
    private var importing by mutableStateOf(false)
    private var enableAfterPerms = false
    private var contactCallback: ((NumEntry) -> Unit)? = null

    private val phonePerms = arrayOf(
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.ANSWER_PHONE_CALLS,
        Manifest.permission.POST_NOTIFICATIONS,
    )

    private val contactPerms = arrayOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.READ_CALL_LOG,
    )

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            tick++
            if (enableAfterPerms && hasPhonePerms()) enableService()
            enableAfterPerms = false
        }

    private val contactPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    private val pickAudio =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importGreeting(it) } }

    private val pickTone =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importTone(it) } }

    private val pickBgLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importBackground(it) } }

    private val pickFontLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importFont(it) } }

    private val pickContactLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == RESULT_OK) res.data?.data?.let { readContact(it) }
        }

    private val pickTree =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { onFolderPicked(it) } }

    private fun hasPhonePerms() = phonePerms.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasContactPerms() = contactPerms.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun enableService() {
        Prefs.serviceEnabled = true; Prefs.save()
        CallService.start(this)
    }

    private fun importGreeting(uri: Uri) {
        importing = true
        thread {
            try {
                val id = "g" + System.currentTimeMillis()
                val r = GreetingImporter.import(this, uri, Prefs.greetingFile(this, id))
                runOnUiThread {
                    Prefs.addGreeting(GreetingItem(id, r.name, r.seconds))
                    SessionLog.add("Greeting imported: ${r.name} (${r.seconds}s)")
                }
            } catch (t: Throwable) {
                runOnUiThread { Toast.makeText(this, "Import failed: ${t.message}", Toast.LENGTH_LONG).show() }
            } finally {
                runOnUiThread { importing = false }
            }
        }
    }

    private fun importTone(uri: Uri) {
        importing = true
        thread {
            try {
                val id = "t" + System.currentTimeMillis()
                val r = GreetingImporter.import(this, uri, Prefs.toneFile(this, id))
                runOnUiThread {
                    Prefs.addTone(GreetingItem(id, r.name, r.seconds))
                    SessionLog.add("Ring tone imported: ${r.name} (${r.seconds}s)")
                }
            } catch (t: Throwable) {
                runOnUiThread { Toast.makeText(this, "Import failed: ${t.message}", Toast.LENGTH_LONG).show() }
            } finally {
                runOnUiThread { importing = false }
            }
        }
    }

    private fun displayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: (uri.lastPathSegment ?: "font")
        } catch (_: Throwable) {
            "font"
        }
    }

    private fun importBackground(uri: Uri) {
        thread {
            val path = RingAssets.importBackground(this, uri)
            runOnUiThread {
                if (path == null) {
                    Toast.makeText(this, "That file is not a readable image", Toast.LENGTH_LONG).show()
                } else {
                    Prefs.ringUi = Prefs.ringUi.copy(bgImage = path, bgMode = BgMode.IMAGE)
                    Prefs.save()
                }
            }
        }
    }

    private fun importFont(uri: Uri) {
        val name = displayName(uri)
        thread {
            val path = RingAssets.importFont(this, uri)
            runOnUiThread {
                if (path == null) {
                    Toast.makeText(this, "That file is not a usable font (use a .ttf or .otf file)", Toast.LENGTH_LONG).show()
                } else {
                    Prefs.ringUi = Prefs.ringUi.copy(fontPath = path, fontName = name)
                    Prefs.save()
                }
            }
        }
    }

    private fun readContact(uri: Uri) {
        try {
            val proj = arrayOf(
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            )
            contentResolver.query(uri, proj, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    contactCallback?.invoke(NumEntry(Callers.normalize(c.getString(0) ?: ""), c.getString(1) ?: ""))
                }
            }
        } catch (t: Throwable) {
            Toast.makeText(this, "Could not read the contact: ${t.message}", Toast.LENGTH_LONG).show()
        }
        contactCallback = null
    }

    private fun onFolderPicked(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (t: Throwable) {
            SessionLog.add("Could not keep folder permission: ${t.message}")
        }
        Prefs.treeUri = uri.toString()
        Prefs.storageMode = "tree"
        Prefs.save()
        Recordings.bump()
    }

    private fun accessibilityOn(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val full = "$packageName/${AnswerAccessibilityService::class.java.name}"
        val short = "$packageName/.AnswerAccessibilityService"
        return s.split(':').any { it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val actions = Actions(
            hasPhonePerms = { hasPhonePerms() },
            requestPerms = { permLauncher.launch(phonePerms) },
            hasContactPerms = { hasContactPerms() },
            requestContactPerms = { contactPermLauncher.launch(contactPerms) },
            onToggle = { on ->
                if (on) {
                    if (hasPhonePerms()) enableService()
                    else { enableAfterPerms = true; permLauncher.launch(phonePerms) }
                } else {
                    Prefs.serviceEnabled = false; Prefs.save()
                    CallService.stop(this)
                }
            },
            addGreeting = { pickAudio.launch(arrayOf("audio/*")) },
            openShizuku = {
                val i = ShizukuHelper.openShizukuApp()
                if (i != null) startActivity(i)
                else Toast.makeText(this, "Shizuku is not installed", Toast.LENGTH_LONG).show()
            },
            requestShizuku = { ShizukuHelper.requestPermission() },
            batteryOk = {
                getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
            },
            batterySettings = {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            },
            share = { r -> shareRecording(r) },
            listenerEnabled = {
                NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
            },
            openListenerSettings = {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            accessibilityEnabled = { accessibilityOn() },
            openAccessibilitySettings = {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            runSelfTest = { ShizukuHelper.runSelfTest(this) },
            pickContact = { cb ->
                contactCallback = cb
                pickContactLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
            },
            pickFolder = { pickTree.launch(null) },
            fixDevice = { ShizukuHelper.prepareDevice() },
            addTone = { pickTone.launch(arrayOf("audio/*")) },
            pickBackground = { pickBgLauncher.launch(arrayOf("image/*")) },
            pickFont = { pickFontLauncher.launch(arrayOf("*/*")) },
            fullScreenOk = {
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()
                } else true
            },
            notificationsOk = { NotificationManagerCompat.from(this).areNotificationsEnabled() },
            openNotificationSettings = {
                try {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    )
                } catch (_: Throwable) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            },
            openFullScreenSettings = {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 34) {
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
                    } else {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                } catch (_: Throwable) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            },
        )
        setContent {
            AppTheme { MainScreen(actions, tick, importing) }
        }
    }

    override fun onResume() {
        super.onResume()
        tick++
        ShizukuHelper.refresh()
        ShizukuHelper.bind()
    }

    private fun shareRecording(r: Rec) {
        try {
            val f = r.file
            val uri = if (f != null) FileProvider.getUriForFile(this, "$packageName.files", f) else r.uri
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "Share recording"))
        } catch (t: Throwable) {
            Toast.makeText(this, "Share failed: ${t.message}", Toast.LENGTH_LONG).show()
        }
    }
}
