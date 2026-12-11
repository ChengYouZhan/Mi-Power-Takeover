package com.rd.mipowertakeover

import android.app.Application
import com.rd.mipowertakeover.shell.ShizukuShell

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ShizukuShell.init()
    }
}
