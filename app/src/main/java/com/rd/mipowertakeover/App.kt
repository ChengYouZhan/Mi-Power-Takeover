package com.rd.mipowertakeover

import android.app.Application
import com.rd.mipowertakeover.shell.Shell

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Shell.init(this)
    }
}
