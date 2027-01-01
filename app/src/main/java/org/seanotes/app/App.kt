package org.seanotes.app

import android.app.Application

class App : Application() {
    override fun onCreate() { super.onCreate(); SyncEngine.schedule(this); Shortcuts.publish(this) }
}
