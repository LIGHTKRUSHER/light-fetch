package com.lightkrusher.fetch

import android.app.Application

class FetchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Thread {
            runCatching { Engine.ensureInit(applicationContext) }
        }.apply {
            name = "fetch-engine-warmup"
            isDaemon = true
        }.start()
    }
}
