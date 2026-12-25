package com.autoanswer.recorder

import android.app.Application

class App : Application() {
    companion object {
        @Volatile var instance: App? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.init(this)
        SessionLog.init(this)
        ShizukuHelper.init(this)
    }
}
