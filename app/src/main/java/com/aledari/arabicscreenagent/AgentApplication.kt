package com.aledari.arabicscreenagent

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

/**
 * Configures the application's default dark appearance while keeping full DayNight resource
 * support for light mode configurations.
 */
class AgentApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
    }
}
