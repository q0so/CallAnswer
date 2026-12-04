package com.autoanswer.recorder

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        SessionLog.init(this)
        ShizukuHelper.init(this)
    }
}
