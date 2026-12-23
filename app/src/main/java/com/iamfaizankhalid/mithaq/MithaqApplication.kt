package com.iamfaizankhalid.mithaq

import android.app.Application

class MithaqApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { UpdateManager.initialize(this) }
    }
}
