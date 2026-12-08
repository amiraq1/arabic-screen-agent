package com.aledari.arabicscreenagent

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.aledari.arabicscreenagent.storage.SessionConsentStore

/**
 * Configures the application's default dark appearance while keeping full DayNight resource
 * support for light mode configurations.
 */
class AgentApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SessionConsentStore.resetForProcessStart()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
    }
}
